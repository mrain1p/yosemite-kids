package io.yosemitekids.app.data

import kotlinx.coroutines.delay

/**
 * One bounded batch of the playlist crawl: which of a channel's own playlists
 * exist, and which videos each holds, kept in the index beside the channel's
 * videos so the hub can draw a browser's playlist strip and playlist page
 * without asking YouTube while a child waits.
 *
 * The phone never needed this — it lists a channel's playlists live when the
 * page opens (`ChannelPlaylistsCache`, one listing per channel per day) and
 * opens a playlist as a feed of its own. A browser cannot: the hub carries no
 * live extraction on the kid's path, and the page may not decide anything
 * (guard 61), so what the strip shows has to be in the index first. This is
 * the crawler work roadmap 8C.4 said came before the surface.
 *
 * Paced like [IndexCrawlRun]: one fetch at a time, [IndexCrawler.CRAWL_DELAY_MS]
 * apart, a fixed budget per run, and only ever on the background lane. A
 * channel's listing costs one fetch plus one per playlist read. It used to be
 * taken again every day with every playlist read again, and that is what
 * pays for [RefreshRun] now. A finished listing is taken again at its floor,
 * [RELIST_MS], or when the refresh has just seen the channel's page 1 move
 * and the listing holds at least [MOVED_RELIST_MIN] playlists; a playlist is
 * read again only when its count moved, its count is unknown, or
 * [REFETCH_MS] passed. `HubCrawl` hands this pass what is left of
 * [FETCHES_PER_RUN] after the refresh, so a tick's ceiling is unchanged, and
 * `CrawlPacingTest` models one channel's day before and after. A run that
 * runs out of budget mid-channel saves what it has and carries on next time,
 * so a family with fifty channels is indexed over a few runs rather than one
 * long one. Every playlist keeps every id YouTube listed on its first page;
 * whose videos a kid may see is decided where the page is answered, against
 * the same index rows the channel page is drawn from.
 */
object PlaylistCrawlRun {

    /**
     * A finished listing is taken again after this long even when nothing
     * says it changed. A creator can add, rename or reorder a playlist
     * without uploading, and a rule that waited for an upload would miss
     * that for ever; a week, where it was a day, because a page-1 move
     * catches the common case now.
     */
    const val RELIST_MS = 7 * 24 * 60 * 60_000L

    /**
     * A playlist whose count has not moved is read again after this long
     * anyway: equal counts can hide a swap (one video out, one in), and a
     * month bounds how long that goes unseen.
     */
    const val REFETCH_MS = 30L * 24 * 60 * 60_000L

    /**
     * Wanted playlists a listing must hold before a move of its channel's
     * page 1 re-takes it. A re-take on a move costs the Playlists tab (the
     * refresh that saw the move left the channel's info warm) and the
     * playlist the upload went into, two requests on top of the refresh's
     * two. The daily re-take it replaced cost the info, the tab and every
     * playlist, so with one or two playlists the old day was the cheaper
     * one, and those listings wait for the floor, which re-reads only what
     * moved.
     */
    const val MOVED_RELIST_MIN = 3

    /**
     * Playlists kept per channel, in the order YouTube lists them (the
     * channel's own). The phone's strip shows thirty; a browser's shows the
     * same and every one costs a fetch, so the crawl keeps the first twenty
     * and the page says so with a count.
     */
    const val PLAYLISTS_PER_SOURCE = 20

    /**
     * Fetches per run: a listing or a playlist page each. Twelve at four
     * seconds apart is under a minute. On the hub [RefreshRun] spends up to
     * its four of these first.
     */
    const val FETCHES_PER_RUN = 12

    /** A channel's "Shorts" playlist is the one collection a kid's shelf never wants (the phone drops it too). */
    fun wanted(ref: PlaylistRef): Boolean = !ref.name.contains("shorts", ignoreCase = true)

    data class Outcome(val fetches: Int, val refreshed: Int, val failures: Int) {
        val summary: String get() = "playlists: $fetches fetches, $refreshed channel(s) refreshed" +
            (if (failures > 0) ", $failures failed" else "")
    }

    /**
     * Is a finished listing due to be taken again?
     *
     * At [RELIST_MS] always. On a move of the channel's page 1 only in a tick
     * whose refresh just saw it ([warm]), so the channel's info is still in
     * the extractor's memo, and only for a listing of [MOVED_RELIST_MIN] or
     * more; a move missed for want of budget is still pending at the next
     * refresh, because the listing keeps the page 1 it was taken against. A
     * listing that holds no playlist a kid would want waits for the floor,
     * and for a finished channel also for a warm tick: its old daily listing
     * was the channel's info alone, and with the info warm the re-take costs
     * the Playlists tab or nothing.
     */
    internal fun relistDue(
        listing: ChannelIndex.PlaylistListing,
        state: ChannelIndex.SourceState?,
        t: Long,
        warm: Boolean
    ): Boolean {
        val floor = t - listing.at >= RELIST_MS
        return when {
            listing.playlists.isEmpty() -> floor && (warm || state?.complete != true)
            listing.playlists.size < MOVED_RELIST_MIN -> floor
            else -> floor || (warm && state?.complete == true && listing.newest != state.newestVideoId)
        }
    }

    /**
     * May a re-taken listing keep what it already held for this playlist?
     * Only when YouTube's count is known and has not moved, the copy is under
     * [REFETCH_MS] old, and the copy holds something (or YouTube counts the
     * playlist empty): an empty copy of a playlist with videos is a parked
     * one, which the re-take is when it gets asked again. A negative count is
     * the extractor's "unknown" or "more than a hundred", and cannot be
     * compared.
     */
    internal fun unchanged(held: ChannelIndex.IndexedPlaylist, ref: PlaylistRef, t: Long): Boolean {
        val ids = held.videoIds ?: return false
        return ref.videoCount >= 0 && ref.videoCount == held.videoCount &&
            t - held.fetchedAt < REFETCH_MS &&
            (ids.isNotEmpty() || held.videoCount == 0L)
    }

    /**
     * @param listPlaylists a channel's playlists, one fetch.
     * @param playlistVideos the first page of one playlist, one fetch.
     * @param warm the sources [RefreshRun] had a page of this tick. Their
     *   info is in the extractor's ten-minute memo, so they go first and a
     *   listing taken for one costs only the Playlists tab.
     */
    suspend fun run(
        index: ChannelIndex,
        sources: List<Source>,
        listPlaylists: suspend (Source) -> List<PlaylistRef>,
        playlistVideos: suspend (PlaylistRef) -> List<Video>,
        onFailure: (Throwable) -> Unit = {},
        delayMs: Long = IndexCrawler.CRAWL_DELAY_MS,
        fetchesPerRun: Int = FETCHES_PER_RUN,
        warm: Set<String> = emptySet(),
        now: () -> Long = System::currentTimeMillis
    ): Outcome {
        val t = now()
        // A channel YouTube says is gone is left alone like its videos.
        // Order: the refresh's channels while their info is warm, then a run
        // that ran out mid-channel, then never listed, then the floor; the
        // oldest first within each.
        class Due(val source: Source, val held: ChannelIndex.PlaylistListing?, val state: ChannelIndex.SourceState?) {
            val rank: Int = when {
                source.id in warm -> 0
                held != null && !held.complete -> 1
                held == null -> 2
                else -> 3
            }
        }
        val due = sources
            .filter { it.kind == SourceKind.CHANNEL && index.state(it.id)?.gone == null }
            .map { Due(it, index.loadPlaylists(it.id), index.state(it.id)) }
            .filter { d -> d.held == null || !d.held.complete || relistDue(d.held, d.state, t, d.source.id in warm) }
            .sortedWith(compareBy({ it.rank }, { it.held?.at ?: 0L }))
        var fetches = 0
        var refreshed = 0
        var failures = 0
        /**
         * As [fetch], but the caller is handed the failure so it can tell a
         * playlist YouTube has DELETED from one that timed out. Without that
         * distinction a deleted playlist leaves `videoIds` null for ever, its
         * channel's listing never reaches `complete`, `due` always contains
         * it, and the pass re-fetches it every fifteen minutes until somebody
         * notices - which is exactly the loop `IndexCrawlRun.goneReason` and
         * `GONE_RETRY_MS` were written to stop for a channel's videos.
         */
        suspend fun <T> fetchOr(block: suspend () -> T, onError: (Throwable) -> T?): T? {
            if (fetches > 0) delay(delayMs)
            fetches++
            return runCatching { block() }.getOrElse { onFailure(it); failures++; onError(it) }
        }

        suspend fun <T> fetch(block: suspend () -> T): T? = fetchOr(block) { null }
        for (d in due) {
            val source = d.source
            val held = d.held
            if (fetches >= fetchesPerRun) break
            var listing = held?.takeIf { !it.complete }
            if (listing == null) {
                val refs = fetch { listPlaylists(source) } ?: continue
                // What the last listing held for a playlist is kept while its
                // count says nothing moved: a re-take costs the listing, not
                // the listing plus every playlist again.
                val carried = held?.playlists.orEmpty().associateBy { it.id }
                listing = ChannelIndex.PlaylistListing(
                    at = t,
                    complete = false,
                    newest = d.state?.newestVideoId,
                    playlists = refs.filter(::wanted).distinctBy { it.id }.take(PLAYLISTS_PER_SOURCE).map { ref ->
                        val kept = carried[ref.id]?.takeIf { unchanged(it, ref, t) }
                        ChannelIndex.IndexedPlaylist(
                            ref.id, ref.url, ref.name, ref.thumbnailUrl, ref.videoCount,
                            videoIds = kept?.videoIds, fetchedAt = kept?.fetchedAt ?: 0L
                        )
                    }
                )
                index.savePlaylists(source.id, listing)
            }
            var playlists = listing.playlists
            for (i in playlists.indices) {
                if (playlists[i].videoIds != null) continue
                if (fetches >= fetchesPerRun) break
                val ref = playlists[i].let { PlaylistRef(it.id, it.url, it.name, it.thumbnailUrl, it.videoCount) }
                var gone = false
                val videos = fetchOr({ playlistVideos(ref) }) { e ->
                    // A playlist YouTube says is not there counts as answered
                    // with nothing: the listing can complete, and the next
                    // re-take is when it gets asked again. A timeout or a
                    // refused connection is not that, and is left for the
                    // next run.
                    if (IndexCrawlRun.goneReason(e) == null) null
                    else {
                        gone = true
                        emptyList()
                    }
                } ?: continue
                if (gone) {
                    println("playlist ${ref.name} (${ref.id}) on ${source.name} is gone from YouTube; parking it until the listing is re-taken")
                }
                playlists = playlists.toMutableList().also { list ->
                    list[i] = list[i].copy(videoIds = videos.mapNotNull { it.videoId }.distinct(), fetchedAt = t)
                }
                index.savePlaylists(source.id, listing.copy(playlists = playlists))
            }
            if (playlists.all { it.videoIds != null }) {
                index.savePlaylists(
                    source.id,
                    ChannelIndex.PlaylistListing(at = t, complete = true, playlists = playlists, newest = listing.newest)
                )
                refreshed++
            }
        }
        return Outcome(fetches, refreshed, failures)
    }
}
