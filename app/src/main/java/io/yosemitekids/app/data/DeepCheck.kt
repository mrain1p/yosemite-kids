package io.yosemitekids.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The deep screening pass shared by its two gates: the player (first press of
 * a video) and the download checker (a save-offline request, before it may
 * reach the parent). Both judge the same evidence — description, tags,
 * English transcript — and cache through the same store entry, so whichever
 * gate reaches a video first pays the one AI call for both.
 */
object DeepCheck {

    /**
     * What an unfinishable check means, as a verdict or as nothing.
     *
     * A plain REVIEW rather than a verdict kind of its own: the parent queue,
     * the per-kid rulings and the LAN verdict-sharing all already know what to
     * do with one, and a new kind would have to be taught to every one of them.
     * Null when the parent has not asked for the hold — the caller then plays
     * this once and caches nothing.
     */
    internal fun incompleteResult(ai: AiConfig, videoId: String, reason: String): AiScreener.Result? =
        if (ai.reviewIncompleteChecks) AiScreener.Result(videoId, AiScreener.Verdict.REVIEW, reason)
        else null

    /** The stored deep verdict still valid under the current rules and channel
     *  note, or null. A title-only entry doesn't count — that's exactly what
     *  the deep pass upgrades — and neither does an ALLOW/REVIEW judged under
     *  a different note. A deep BLOCK never goes stale (blocked stays blocked). */
    fun cached(
        store: ScreeningStore,
        videoId: String,
        rulesVersion: Int,
        noteHash: Int
    ): ScreeningStore.Entry? =
        store.get(videoId)?.takeIf {
            it.deep && it.rulesVersion == rulesVersion &&
                (it.verdict == AiScreener.Verdict.BLOCK || it.noteHash == noteHash)
        }

    /**
     * Runs the deep check and persists the verdict. What an incomplete check
     * means is the parent's to choose ([AiConfig.reviewIncompleteChecks]): by
     * default null on failure, timeout or missing evidence — callers fail open
     * (play this once / pass to the parent) and nothing is cached, so the next
     * attempt tries again — or a stored REVIEW that holds the video for them.
     */
    suspend fun runAndStore(
        ai: AiConfig,
        profiles: List<Profile>,
        store: ScreeningStore,
        videoId: String,
        title: String,
        channel: String,
        pb: YouTubeRepository.Playback,
        timeoutMs: Long,
        channelNote: String? = null
    ): ScreeningStore.Entry? = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        // Whichever way the parent set it, it must never be *silent* — a run of
        // timeouts reads as "screening stopped working" unless the log says
        // exactly what happened to each check.
        val fallback = if (ai.reviewIncompleteChecks) "holding for parent review"
            else "allowing unchecked this once"
        var timedOut = false
        var transcriptChars = -1
        val checked = try {
            withTimeoutOrNull(timeoutMs) {
                // Missing evidence is an incomplete check too, and the cheaper
                // one to notice: judging a video on its title alone is exactly
                // what the deep pass exists to stop. Only worth short-circuiting
                // when the parent asked for the hold — otherwise the screener
                // still gets whatever there is, and can still find a violation.
                if (pb.description.isBlank()) {
                    incompleteResult(ai, videoId, "Description unavailable; parent review required")
                        ?.let { return@withTimeoutOrNull it }
                }
                val transcript = Captions.pickEnglish(pb.subtitles)?.let { Captions.fetchText(it) }
                transcriptChars = transcript?.length ?: -1
                if (transcript.isNullOrBlank()) {
                    incompleteResult(ai, videoId, "English subtitles unavailable; parent review required")
                        ?.let { return@withTimeoutOrNull it }
                }
                AiScreener.deepScreen(
                    ai, videoId, title, channel, pb.description, pb.tags, transcript,
                    profiles, channelNote
                )
            }.also { if (it == null) timedOut = true }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.w("Deep check $videoId failed — $fallback", e)
            null
        }
        if (checked == null && timedOut) {
            Diag.w(
                "Deep check $videoId timed out after ${timeoutMs}ms " +
                    "(transcript ${if (transcriptChars < 0) "not fetched" else "$transcriptChars chars"}) " +
                    "— $fallback"
            )
        }
        val result = checked ?: incompleteResult(
            ai, videoId,
            if (timedOut) "Pre-play check timed out; parent review required"
            else "Pre-play check failed; parent review required"
        ) ?: return@withContext null
        android.util.Log.i("YosemiteKids",
            "Deep check $videoId: ${result.verdict} (\"${result.reason}\") " +
                "in ${System.currentTimeMillis() - started}ms, " +
                "transcript ${if (transcriptChars < 0) "none" else "$transcriptChars chars"}"
        )

        val entry = ScreeningStore.Entry(
            verdict = result.verdict,
            reason = result.reason,
            title = title,
            channel = channel,
            // The caller rarely holds the grid thumbnail; YouTube's canonical
            // thumb URL keeps the parent's blocked-list card recognizable.
            thumb = "https://i.ytimg.com/vi/$videoId/mqdefault.jpg",
            rulesVersion = ai.rulesVersion,
            at = System.currentTimeMillis(),
            perProfile = result.perProfile,
            deep = true,
            noteHash = AiScreener.noteHash(channelNote)
        )
        store.putAll(mapOf(videoId to entry))
        entry
    }

    /**
     * Uploader name → note, as this phone's screener judges by: the hub's
     * rule, KidFilter.familyNotes, so a verdict minted here is current or
     * stale on the hub alike. Verdict-time lookups only have the uploader
     * name a video carries, so each noted channel is keyed by the uploader
     * names on the rows this phone holds for its tile ([uploadersOf]), the
     * tile joined by URL, never id: resolution canonicalizes user/, c/ and
     * @handle ids, so an id join silently drops those entries.
     *
     * Never by the tile's name alone, which is a parent's label when there is
     * one: a channel renamed on YouTube after it was added kept its old name
     * there and its note covered none of its videos. The tile's name is the
     * fallback only while this phone holds no row for it, so a channel added
     * a moment ago has its first page judged under its note rather than paid
     * for twice.
     */
    fun notesByChannelName(
        entries: List<WhitelistEntry>,
        sources: List<Source>,
        uploadersOf: (Source) -> List<String>
    ): Map<String, String> = KidFilter.familyNotes(entries) { e ->
        val tile = sources.firstOrNull { it.url == e.url } ?: return@familyNotes emptyList()
        uploadersOf(tile).filter { it.isNotBlank() }.ifEmpty { listOf(tile.name) }
    }

    /**
     * The uploader names this phone holds for a tile, for [notesByChannelName]:
     * its cached pages', else its search index's rows (pulled from the hub on
     * a hub-mastered family, so both faces read the same ones), the index
     * only for a tile with no cached page. Disk reads: off the main thread.
     */
    fun uploadersOn(videoCache: VideoCache, index: ChannelIndex?): (Source) -> List<String> = { s ->
        videoCache.load(s.id).map { it.channelName }
            .ifEmpty { index?.loadSource(s.id)?.map { it.channelName }.orEmpty() }
            .distinct()
    }
}
