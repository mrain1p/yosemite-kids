package io.yosemitekids.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Feed-side gate. Holds the active config, answers "may the kid see this video?"
 * synchronously from the verdict cache, and screens the unscreened in background
 * batches.
 *
 * The *answer* is not here. [Screening.isVisible] in `:crawl` owns it, so the
 * hub — which already holds the same verdicts, and is about to serve the same
 * catalogue to a browser — decides with the same function rather than a copy
 * that agrees until it doesn't. What is left here is the Android-facing half:
 * the mutable state the UI writes, the coroutine scope, the batching and the
 * retries. Guard 46 keeps the predicate from growing back.
 */
/** [store] is public for the gates that share its verdicts (DownloadChecker). */
class Screener(val store: ScreeningStore) {

    /**
     * The inputs the predicate reads, as one value it can be handed.
     *
     * The four properties below are the API the UI has always written, kept
     * to the letter; they now read and rebuild this record. Every writer is on
     * the main thread (MainActivity's warm and MainViewModel's profile/config
     * reloads), so the read-modify-write is no more racy than the four
     * independent volatiles it replaces — and the reader sees a consistent set
     * rather than three new values and one old one.
     */
    @Volatile var rules: ScreeningRules = ScreeningRules()
        private set

    var config: AiConfig
        get() = rules.config
        set(v) { rules = rules.copy(config = v) }
    /** Parent allow-overrides already resolved for the active kid (global + per-kid). */
    var allowedOverrides: Set<String>
        get() = rules.allowedOverrides
        set(v) { rules = rules.copy(allowedOverrides = v) }
    /** Channel name → the parents' channel-specific instructions (see WhitelistEntry.aiNote). */
    var channelNotes: Map<String, String>
        get() = rules.channelNotes
        set(v) { rules = rules.copy(channelNotes = v) }
    /** The family's kids — screening judges all of them in one call. */
    @Volatile var profiles: List<Profile> = emptyList()
    /** Whose verdicts gate visibility right now; null = pre-profile behavior. */
    var activeProfileId: String?
        get() = rules.activeProfileId
        set(v) { rules = rules.copy(activeProfileId = v) }

    private val inFlight = mutableSetOf<String>()

    companion object {
        /**
         * At most two AI calls in flight across all sources. A whole-catalog warm
         * kicks one screenAsync per source, and an unthrottled burst trips provider
         * rate limits — which used to strand every batch as "unscreened" (= hidden).
         */
        private val aiCalls = Semaphore(2)

        /** A failed batch retries after these delays before giving up until the next feed load. */
        private val RETRY_DELAYS_MS = longArrayOf(30_000, 120_000)
    }

    /**
     * What one catalogue turn produced: every verdict in the wire shape, for
     * the hub, how many the AI judged, what it used, and whether the AI was
     * asked at all (not when this phone already held every answer).
     */
    data class CatalogueBatch(
        val json: String,
        val count: Int,
        val usage: AiScreener.Usage?,
        val called: Boolean = true
    )

    /**
     * Screens rows the hub handed this phone ([CatalogueSweep]), each judged
     * under the note the row came with, through the same two-call semaphore
     * and the same verdict shape as the feed.
     *
     * Every verdict goes back to the hub, where the browser needs it. This
     * phone keeps only what a parent may need to rule on - the held and the
     * blocked - because its review queue is built from its own store, and
     * the allowed are the bulk of a catalogue: keeping them would push the
     * store past what a phone keeps and evict its own feed's verdicts. A
     * deep verdict still current here is not overwritten, as in [screenBatch].
     *
     * A row this phone already holds a current verdict for is answered from
     * the store and never asked about ([CatalogueQueue.heldAnswer]): a fresh
     * title-only ALLOW could otherwise reach the hub for a video this phone
     * holds a deep BLOCK or a REVIEW for.
     *
     * Null when the call failed: nothing is stored, nothing is sent.
     */
    suspend fun screenCatalogue(
        cfg: AiConfig,
        profiles: List<Profile>,
        leased: List<CatalogueQueue.Row>
    ): CatalogueBatch? {
        val held = leased.mapNotNull { row ->
            CatalogueQueue.heldAnswer(store.get(row.video.videoId), row, cfg.rulesVersion)
                ?.let { row.video.videoId to it }
        }.toMap()
        val rows = leased.filterNot { it.video.videoId in held }
        if (rows.isEmpty()) return CatalogueBatch(ScreeningStore.toWire(held), 0, null, called = false)
        val videos = rows.map { it.video.toVideo() }
        val noteById = rows.associate { it.video.videoId to it.note }
        val batch = try {
            aiCalls.withPermit { AiScreener.screenBatch(cfg, videos, profiles) { noteById[it.videoId] } }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.w("AI screening of the hub's catalogue failed for ${rows.size} videos", e)
            return null
        }
        val entries = CatalogueQueue.entries(batch.results, rows, cfg.rulesVersion, System.currentTimeMillis())
        val kept = entries.filter { (id, e) ->
            e.verdict != AiScreener.Verdict.ALLOW && Screening.mayReplace(store.get(id), cfg.rulesVersion, e.noteHash)
        }
        if (kept.isNotEmpty()) store.putAll(kept)
        return CatalogueBatch(ScreeningStore.toWire(held + entries), entries.size, batch.usage)
    }

    /** Whether the kid may see this video right now. See [Screening.isVisible]. */
    fun isVisible(video: Video): Boolean = Screening.isVisible(store, rules, video)

    /** Whether a screening call could still clear it. See [Screening.needsScreening]. */
    fun needsScreening(video: Video): Boolean = Screening.needsScreening(store, rules, video)

    /**
     * Screens whatever in [videos] has no current verdict, in batches, calling
     * [onUpdated] as each batch of verdicts lands so the UI can re-filter. A failed
     * batch retries with backoff ([RETRY_DELAYS_MS]) — transient provider errors
     * must not strand videos in the unscreened (hidden) state until the next feed
     * load, which on an idle device may be days away.
     */
    fun screenAsync(scope: CoroutineScope, videos: List<Video>, onUpdated: () -> Unit) {
        val cfg = config
        if (!cfg.enabled || cfg.model.isBlank()) return

        val todo = synchronized(inFlight) {
            videos
                .filter { v ->
                    val id = v.videoId ?: return@filter false
                    // needsScreening owns the staleness rules (rules version,
                    // channel-note hash, blocked-stays-blocked, overrides).
                    id !in inFlight && needsScreening(v)
                }
                .distinctBy { it.videoId }
                .also { list -> inFlight += list.mapNotNull { it.videoId } }
        }
        if (todo.isEmpty()) return

        scope.launch(Dispatchers.IO) {
            todo.chunked(30).forEach { batch ->
                try {
                    screenBatch(cfg, batch, onUpdated)
                } finally {
                    // Also on cancellation — otherwise the ids stay "in flight"
                    // forever and are never retried while the app lives.
                    synchronized(inFlight) { inFlight -= batch.mapNotNull { it.videoId }.toSet() }
                }
            }
        }
    }

    private suspend fun screenBatch(cfg: AiConfig, batch: List<Video>, onUpdated: () -> Unit) {
        var attempt = 0
        while (true) {
            val results = try {
                aiCalls.withPermit {
                    AiScreener.screen(cfg, batch, profiles) { channelNotes[it.channelName] }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.w(
                    "AI screening batch failed (attempt ${attempt + 1})", e)
                if (attempt >= RETRY_DELAYS_MS.size) return
                delay(RETRY_DELAYS_MS[attempt])
                attempt++
                continue
            }
            val byId = batch.associateBy { it.videoId }
            fun noteOf(r: AiScreener.Result): String? = byId[r.videoId]?.channelName?.let { channelNotes[it] }
            // A play-press deep check can land for one of these ids while the
            // batch was in flight; its verdict judged the actual content and
            // must not be replaced by this title-only one. A deep verdict made
            // under an *outdated* channel note is the exception — overwriting
            // it un-hides the video now, and the play gate re-runs its own
            // deep pass (the entry loses the deep flag) at the next press.
            // Screening.mayReplace is that rule, shared with the catalogue's.
            val fresh = results.filter { r ->
                Screening.mayReplace(store.get(r.videoId), cfg.rulesVersion, AiScreener.noteHash(noteOf(r)))
            }
            val at = System.currentTimeMillis()
            store.putAll(fresh.associate { r ->
                r.videoId to Screening.entryFor(r, byId[r.videoId], cfg.rulesVersion, noteOf(r), at)
            })
            onUpdated()
            return
        }
    }
}
