package io.yosemitekids.hub

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.CrawlWords
import io.yosemitekids.app.data.Http
import io.yosemitekids.app.data.HubSelfToken
import io.yosemitekids.app.data.IndexCrawlRun
import io.yosemitekids.app.data.IndexCrawler
import io.yosemitekids.app.data.MasterToken
import io.yosemitekids.app.data.PlaylistCrawlRun
import io.yosemitekids.app.data.RefreshRun
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.SyncCadence
import io.yosemitekids.app.data.YouTubeRepository
import io.yosemitekids.app.data.writeAtomically
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The crawl, on the hub: the same IndexCrawlRun the phone's worker runs,
 * same batch, same pacing, on a scheduler thread of its own. Two things a
 * phone does not need, because a NAS has a fixed public IP and runs for
 * years: exponential backoff on consecutive failed runs, so a bot-walled
 * address is not hammered every quarter hour, and a probe HubMaster uses
 * before claiming the slot at all.
 *
 * A tick is three passes, each [pacingMs] after the last so four seconds
 * between two fetches holds across them too: the index pass, then
 * [RefreshRun] (page 1 of up to four finished sources, the hub's only way to
 * learn of a new upload), then the playlist pass with what is left of its
 * twelve. The refresh is paid for out of that twelve, so a tick asks YouTube
 * for no more than it did before the refresh existed. A refresh that meets a
 * wall fails the tick like a failed index pass: the playlist pass is skipped
 * and the hub backs off.
 *
 * Every pass, master or not, drops sources the config no longer lists,
 * exactly as the device worker does: the devices pull this index, and a
 * removed channel must not linger in it.
 */
class HubCrawl(
    private val store: HubStore,
    private val index: ChannelIndex,
    /** This hub's self token, the value the master slot holds when it is ours. */
    private val me: HubSelfToken,
    /** One page of one source, true when there is more. The real one is IndexCrawler; tests swap it. */
    private val crawlOnce: suspend (Source) -> Boolean,
    private val dropSource: (String) -> Unit,
    private val pacingMs: Long = IndexCrawler.CRAWL_DELAY_MS,
    /** A channel's playlists and one playlist's first page, for PlaylistCrawlRun; null runs no playlist pass (tests). */
    private val listPlaylists: (suspend (Source) -> List<io.yosemitekids.app.data.PlaylistRef>)? = null,
    private val playlistVideos: (suspend (io.yosemitekids.app.data.PlaylistRef) -> List<io.yosemitekids.app.data.Video>)? = null,
    /** Page 1 of one finished source into the index, for RefreshRun; null runs no refresh (tests). The real one is IndexCrawler.refreshOnce. */
    private val refreshOnce: (suspend (Source) -> RefreshRun.Seen)? = null,
    /** Is a child watching in a browser right now? The crawl waits (roadmap K.2). Tests leave it false. */
    private val watching: () -> Boolean = { false },
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        /**
         * The device worker's period, read rather than restated: the hub
         * keeps its footprint on YouTube identical to a phone's. Named here
         * as well because the backoff starts from it.
         */
        const val PERIOD_MS = SyncCadence.BACKSTOP_MS

        /** Six hours: a wall that lasts longer than this is a wall for the day, and a parent will see the red dot. */
        const val MAX_BACKOFF_MS = 6 * 60 * 60 * 1000L

        /**
         * Ticks in a row the crawl stands aside for a watching child before
         * it takes one small turn anyway: about two hours. A browser can play
         * all evening, and a channel a parent added meanwhile would stay
         * empty in it until the child stopped.
         */
        const val STAND_ASIDE_TICKS = 8

        /**
         * The small turn's size: index pages only, a fifth of a tick's sixty,
         * under a minute at four seconds apart. It replaces a tick that was
         * skipped and whose budget is not carried over, so it adds nothing to
         * the day; the refresh and the playlists can wait for the child, and
         * a new channel's first pages are what a watching family notices.
         */
        const val PAGES_WHILE_WATCHING = 12

        /**
         * Does YouTube answer from this box at all? A small, cacheable page
         * through the shared, allow-listed client. Any HTTP answer counts:
         * the question is reachability, not whether a crawl would succeed.
         */
        fun probeYouTube(): Boolean = runCatching {
            Http.client.newCall(
                Request.Builder().url("https://www.youtube.com/robots.txt").get().build()
            ).execute().use { it.code in 200..499 }
        }.getOrDefault(false)

        /** The real thing: IndexCrawler over the shared repository. */
        fun real(store: HubStore, index: ChannelIndex, me: HubSelfToken, watching: () -> Boolean = { false }): HubCrawl {
            val yt = YouTubeRepository()
            val crawler = IndexCrawler(yt, index)
            return HubCrawl(
                store, index, me,
                crawlOnce = { crawler.crawlOnce(it) },
                refreshOnce = { crawler.refreshOnce(it) },
                dropSource = crawler::dropSource,
                listPlaylists = { yt.channelPlaylists(it) },
                // The first page of the playlist, on the background lane like the
                // crawl itself; the page a kid opens is drawn from what this kept.
                playlistVideos = { ref ->
                    yt.uploadsPage(
                        Source(ref.id, ref.url, ref.name, ref.thumbnailUrl, SourceKind.PLAYLIST),
                        background = true
                    ).videos
                },
                watching = watching
            )
        }
    }

    /** Current backoff after consecutive failed runs, or 0. Doubles per failure up to [MAX_BACKOFF_MS]. */
    @Volatile
    var backoffMs: Long = 0L
        private set

    @Volatile
    private var notBefore: Long = 0L

    /** The last pass, in words, for the console's Search index card (App, hub & backup) and the log. */
    @Volatile
    var last: String = "not yet run"
        private set

    /**
     * Ticks in a row the crawl has stood aside for a watching child, for the
     * same card. Any tick that runs, or that stops for another reason, starts
     * the count again.
     */
    @Volatile
    var stoodAside: Int = 0
        private set

    /**
     * A parent's switch: the crawl, the refresh, the playlist pass and nothing
     * else. A file rather than a config field because it is about this box,
     * not the family - the phone that takes the index over must not inherit
     * it - and a file survives a restart, which a flag in memory would not.
     * The console's Search index card flips it (POST /api/crawl); "docker
     * compose pull" is the cure for the usual cause and this is the
     * tourniquet while you find out.
     */
    private val pausedFile = java.io.File(store.dataDir, "crawl-paused")

    val paused: Boolean get() = pausedFile.exists()

    fun pause(on: Boolean) {
        if (on) pausedFile.writeAtomically("paused by a parent")
        else pausedFile.delete()
    }

    /** One scheduled pass. Null when nothing was crawled: not master, paused, backing off or standing aside. */
    fun runOnce(): IndexCrawlRun.Outcome? {
        val t = now()
        val config = runCatching { store.load() }.getOrNull() ?: run {
            stoodAside = 0
            last = "idle: no config yet"
            return null
        }
        // Labels and avatars may be absent; the index needs only id, url and kind.
        val sources = config.sources.map { e ->
            Source(e.id, e.url, e.label ?: e.id, null, e.kind, e.timeMultiplierPercent)
        }
        val wanted = sources.map { it.id }.toSet()
        index.allStates().keys.filter { it !in wanted }.forEach { runCatching { dropSource(it) } }

        if (!MasterToken.heldBy(config, me)) {
            stoodAside = 0
            last = "idle: not building the index (another peer holds it, or nobody does)"
            return null
        }
        if (paused) {
            stoodAside = 0
            last = "paused by a parent; resume it on the console's Search index card"
            return null
        }
        if (t < notBefore) {
            stoodAside = 0
            last = "backing off after failed crawls; next try in ${(notBefore - t) / 60_000} min"
            return null
        }
        // A child watching in a browser has this box's attention: their bytes
        // come through the same link and YouTube sees the same address.
        // Finishing the index a quarter of an hour later is worth nothing next
        // to a video that stalls, so the crawl stands aside and tries next tick
        // - but not without end: after STAND_ASIDE_TICKS in a row it takes one
        // small turn, index pages only, and the count starts again.
        var small = false
        if (watching()) {
            if (stoodAside < STAND_ASIDE_TICKS) {
                stoodAside++
                last = CrawlWords.standingAside(stoodAside)
                return null
            }
            small = true
        }
        stoodAside = 0
        val ro = refreshOnce
        val lp = listPlaylists
        val pv = playlistVideos
        var refreshed: RefreshRun.Outcome? = null
        var pl: PlaylistCrawlRun.Outcome? = null
        val outcome = runBlocking {
            val run = IndexCrawlRun.run(
                index, sources, crawlOnce,
                onFailure = { System.err.println("index crawl failed: ${it.message}") },
                delayMs = pacingMs,
                pagesPerRun = if (small) PAGES_WHILE_WATCHING else IndexCrawlRun.PAGES_PER_RUN,
                // Once, when it happens, in the log a parent reads after the fact;
                // the console says it beside the channel for as long as it lasts.
                onGone = { s, why -> println("index crawl: ${s.name} (${s.id}) is gone from YouTube: $why") },
                now = now
            )
            // The refresh and the playlist pass ride after a run that did not
            // fail: the same lane, the same pace, and never while the index
            // crawl is backing off - a bot wall is a bot wall. Neither rides a
            // small turn.
            if (!small && !run.failed && ro != null) {
                delay(pacingMs)
                refreshed = RefreshRun.run(
                    index, sources, ro,
                    onFailure = { s, e -> System.err.println("refresh of ${s.name} (${s.id}) failed: ${e.message}") },
                    onGone = { s, why -> println("refresh: ${s.name} (${s.id}) is gone from YouTube: $why") },
                    delayMs = pacingMs, now = now
                )
            }
            if (!small && !run.failed && refreshed?.walled != true && lp != null && pv != null) {
                delay(pacingMs)
                pl = PlaylistCrawlRun.run(
                    index, sources, lp, pv,
                    onFailure = { System.err.println("playlist crawl failed: ${it.message}") },
                    delayMs = pacingMs,
                    // The refresh's fetches come out of this pass's twelve,
                    // which is what keeps a tick's ceiling where it was.
                    fetchesPerRun = (PlaylistCrawlRun.FETCHES_PER_RUN - (refreshed?.fetches ?: 0)).coerceAtLeast(0),
                    warm = refreshed?.warm.orEmpty(),
                    now = now
                )
            }
            run
        }
        val walled = refreshed?.walled == true
        // A refresh that met a wall with every source finished is the only
        // news the tick has: without this the index pass's empty run reads
        // as healthy, the red dot never comes up and nothing backs off.
        if (walled && !outcome.failed) index.recordRun(outcome.pages, failed = true)
        val said = listOfNotNull(
            if (small) "a child has watched for $STAND_ASIDE_TICKS ticks; ran a small pass: ${outcome.summary}" else outcome.summary,
            refreshed?.takeIf { it.fetches > 0 }?.summary,
            pl?.takeIf { it.fetches > 0 }?.summary
        ).joinToString("; ")
        if (outcome.failed || walled) {
            backoffMs = if (backoffMs == 0L) PERIOD_MS else minOf(backoffMs * 2, MAX_BACKOFF_MS)
            notBefore = t + backoffMs
            last = "$said; failed, backing off ${backoffMs / 60_000} min"
        } else {
            backoffMs = 0L
            notBefore = 0L
            last = said
        }
        println(last)
        return outcome
    }

    // One thread, fixed delay: a batch blocks it for minutes on purpose, and
    // the next must not start until this one has stopped touching YouTube.
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "hub-crawl").apply { isDaemon = true }
    }

    fun start() {
        scheduler.scheduleWithFixedDelay(
            {
                runCatching { runOnce() }.onFailure { System.err.println("crawl pass failed: ${it.message}") }
            },
            // After the first master tick has had its say.
            60_000L, PERIOD_MS, TimeUnit.MILLISECONDS
        )
    }

    fun stop() = scheduler.shutdownNow()
}
