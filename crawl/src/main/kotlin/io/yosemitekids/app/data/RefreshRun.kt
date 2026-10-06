package io.yosemitekids.app.data

/**
 * The hub's page 1 of every source its crawl has finished: how a hub-mastered
 * family's catalogue keeps gaining new uploads.
 *
 * A device keeps its index current as a side effect of browsing: a feed
 * refresh hands page 1 to `IndexCrawler.harvestPage1`, a kid scrolling hands
 * older pages to `harvestHistory`. The hub browses nothing, and
 * [IndexCrawlRun] only crawls sources that are not `complete`, so on the
 * common family - a hub preempts a phone as master - the browser's home,
 * search and Surprise froze at the crawl's high-water mark while every
 * phone's page-1 cache stayed fresh. `HubCrawl` runs this after the index
 * pass instead.
 *
 * What it costs: one `uploadsPage` per finished source (a channel's info and
 * its Videos tab, two extractor requests), at most [PER_RUN] a tick,
 * [IndexCrawler.CRAWL_DELAY_MS] apart through [WarmPace.walk], which stops at
 * a bot wall or two failures in a row. A channel with playlists of its own is
 * asked once every [REFRESH_MS]; one whose listing holds none every
 * [QUIET_MS], because all its daily listing used to cost was the channel's
 * info (and the Playlists tab when it has one); a playlist a parent added
 * directly once every [PlaylistCrawlRun.RELIST_MS], where nothing asked about
 * it at all before.
 *
 * It is paid for by the playlist pass, which used to re-take every channel's
 * listing and re-read every playlist on it daily. That pass now re-takes a
 * listing on a page-1 move only in the tick this refresh saw it, and
 * otherwise at its weekly floor; re-reads a playlist only when its count
 * moved or a month passed; and gets what is left of its
 * [PlaylistCrawlRun.FETCHES_PER_RUN] after this has had its four, so a tick's
 * ceiling is what it was. `CrawlPacingTest` models one channel's day before
 * and after and pins the numbers; guard 72 holds `HubCrawl` to running this
 * and the production hub to wiring it.
 *
 * The page is merged on top exactly as `harvestPage1` merges a phone's feed
 * refresh, and `complete` is left as it was: a new upload at the top says
 * nothing about the back catalogue, and clearing the flag would send the
 * index pass back through the whole channel for every upload, because its
 * cursor is dropped at completion. The one exception is a gap: a full page
 * that shares no video with the index means more arrived than a page holds,
 * and only the crawl can fill the hole.
 */
object RefreshRun {

    /** A finished channel with playlists of its own is asked for its newest page again after this long. */
    const val REFRESH_MS = 24 * 60 * 60_000L

    /**
     * A finished channel whose listing holds no playlist a kid would want.
     * Its daily listing was the channel's info alone, and the Playlists tab
     * only when it had one, while a refresh is the info and the Videos tab:
     * every other day is what the listing already spent.
     */
    const val QUIET_MS = 2 * REFRESH_MS

    /**
     * A refresh that failed for any reason but YouTube's own "gone" is tried
     * again after this long, not on the next tick: a channel that always
     * fails would otherwise be asked about ninety times a day.
     */
    const val RETRY_MS = 6 * 60 * 60_000L

    /** Sources a tick refreshes at most, out of the playlist pass's twelve. */
    const val PER_RUN = 4

    /** What one page did to the index: videos it had not seen, and whether they left a hole only the crawl can fill. */
    data class Seen(val fresh: Int, val gap: Boolean)

    data class Outcome(
        val fetches: Int,
        val refreshed: Int,
        val fresh: Int,
        val gaps: Int,
        val failures: Int,
        val gone: Int,
        val stopped: Boolean,
        /**
         * The sources whose page arrived this tick. Their channel info is in
         * the extractor's ten-minute memo, so the playlist pass takes them
         * first and a listing taken for one costs only its Playlists tab.
         */
        val warm: Set<String> = emptySet(),
        /** The walk ended on a bot wall, whatever it got before it. */
        val wall: Boolean = false
    ) {
        /**
         * Ended early on a bot wall, or with nothing to show after the
         * extractor failed twice in a row. The hub backs off and skips the
         * playlist pass. A wall counts whatever came before it: the pages
         * that arrived first say nothing about the next request, and the
         * playlist pass would otherwise walk the rest of its twelve straight
         * into it.
         * Two plain failures after a success are one bad channel's, not an
         * outage, as `IndexCrawlRun.failed` reads them.
         */
        val walled: Boolean get() = stopped && (wall || refreshed == 0)

        val summary: String
            get() = "refresh: $refreshed checked, $fresh new video(s)" +
                (if (gaps > 0) ", $gaps sent back to the crawl" else "") +
                (if (failures > 0) ", $failures failed" else "") +
                (if (gone > 0) ", $gone gone from YouTube" else "") +
                (if (stopped) ", stopped early" else "")
    }

    /**
     * Finished sources whose refresh is due, the never-refreshed first, then
     * the longest overdue. Sources the crawl has not finished are the index
     * pass's; `refresh.json` ([ChannelIndex.refreshDue]) says when each is
     * due next.
     */
    fun due(index: ChannelIndex, sources: List<Source>, now: Long): List<Source> {
        val at = index.refreshDue()
        return sources
            .filter { index.state(it.id)?.complete == true && now >= (at[it.id] ?: 0L) }
            .sortedBy { at[it.id] ?: 0L }
    }

    /**
     * Merge one page 1 into a finished source, as `harvestPage1` merges a
     * phone's. `complete` is passed only to clear it for a gap, or to keep it
     * while a `gone` mark is dropped: a page that arrives is proof the source
     * is back. Otherwise a page that taught the index nothing writes nothing.
     */
    fun absorb(index: ChannelIndex, sourceId: String, videos: List<Video>): Seen {
        val prev = index.state(sourceId)
        val known = index.loadSource(sourceId).mapTo(HashSet()) { it.videoId }
        val rows = videos.map { it.toIndexed(sourceId) }.distinctBy { it.videoId }
        val fresh = rows.count { it.videoId !in known }
        val gap = known.isNotEmpty() && rows.size >= IndexCrawler.FULL_PAGE && fresh == rows.size
        val complete = when {
            gap -> false
            prev?.gone != null -> prev.complete
            else -> null
        }
        index.addVideos(sourceId, rows, complete = complete)
        return Seen(fresh, gap)
    }

    /** How long until [source] is asked again after a page of it arrived. */
    internal fun nextAfter(index: ChannelIndex, source: Source): Long = when {
        source.kind == SourceKind.PLAYLIST -> PlaylistCrawlRun.RELIST_MS
        index.loadPlaylists(source.id)?.let { it.complete && it.playlists.isEmpty() } == true -> QUIET_MS
        else -> REFRESH_MS
    }

    /**
     * One tick's refresh.
     *
     * @param refreshOnce page 1 of one source into the index, two requests
     *   for a channel ([IndexCrawler.refreshOnce]); throws on a failed fetch.
     * @param onFailure sees each failure that is not YouTube's "gone"; the
     *   source is asked again after [RETRY_MS].
     * @param onGone sees each source YouTube refused outright, in YouTube's
     *   words; the index marks it as the crawl does, and it is asked again
     *   after [IndexCrawlRun.GONE_RETRY_MS].
     */
    suspend fun run(
        index: ChannelIndex,
        sources: List<Source>,
        refreshOnce: suspend (Source) -> Seen,
        onFailure: (Source, Throwable) -> Unit = { _, _ -> },
        onGone: (Source, String) -> Unit = { _, _ -> },
        delayMs: Long = IndexCrawler.CRAWL_DELAY_MS,
        perRun: Int = PER_RUN,
        now: () -> Long = System::currentTimeMillis
    ): Outcome {
        val picked = due(index, sources, now()).take(perRun.coerceAtLeast(0))
        var fresh = 0
        var gaps = 0
        var wall = false
        val warm = mutableSetOf<String>()
        // Every attempt gets a next-due time, answered or not: one that
        // failed and kept its old one would lead every tick's walk.
        val walked = WarmPace.walk(
            picked,
            onGone = { s, why ->
                index.markGone(s.id, why, now())
                index.setRefreshDue(s.id, now() + IndexCrawlRun.GONE_RETRY_MS)
                onGone(s, why)
            },
            onFailure = { s, e ->
                index.setRefreshDue(s.id, now() + RETRY_MS)
                // The walk stops on it; the Outcome has to say why, or a wall
                // met after one good page reads as a healthy tick.
                if (WarmPace.walled(e)) wall = true
                onFailure(s, e)
            },
            delayMs = delayMs
        ) { s ->
            val seen = refreshOnce(s)
            index.setRefreshDue(s.id, now() + nextAfter(index, s))
            warm += s.id
            fresh += seen.fresh
            if (seen.gap) gaps++
        }
        return Outcome(
            fetches = walked.done + walked.gone + walked.failed,
            refreshed = walked.done,
            fresh = fresh,
            gaps = gaps,
            failures = walked.failed,
            gone = walked.gone,
            stopped = walked.stopped,
            warm = warm,
            wall = wall
        )
    }
}
