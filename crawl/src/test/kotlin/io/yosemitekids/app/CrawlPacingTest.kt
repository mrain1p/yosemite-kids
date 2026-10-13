package io.yosemitekids.app

import io.yosemitekids.app.data.IndexCrawlRun
import io.yosemitekids.app.data.IndexCrawler
import io.yosemitekids.app.data.PlaylistCrawlRun
import io.yosemitekids.app.data.RefreshRun
import io.yosemitekids.app.data.WarmPace
import io.yosemitekids.app.data.YouTubeRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The anti-ban numbers, pinned.
 *
 * Four seconds between fetches and sixty pages a run ARE the mitigation
 * against YouTube walling the family's address; the comments beside them
 * said so and enforced nothing, and every crawl test passes `delayMs = 0`
 * to run fast, so a real value of zero would have passed the suite. These
 * hold the floor and the ceilings; guard 72 holds the hub and the worker to
 * running with them rather than overriding them.
 *
 * The page-1 warm ([WarmPace]) is the other loop that asks YouTube for
 * pages, and for a season it was the bigger one: every channel, back to
 * back, after every refresh. Its numbers are pinned here beside the crawl's.
 *
 * The hub's refresh ([RefreshRun]) is the newest, and it was only let in on
 * the condition that the hub asks YouTube for no more a day than before:
 * its budget is pinned, and so is a model of one channel's day before and
 * after.
 */
class CrawlPacingTest {

    private val DAY = 24 * 60 * 60_000.0

    @Test
    fun fetchesAreAtLeastFourSecondsApart() {
        assertTrue("CRAWL_DELAY_MS is the pause YouTube sees between pages", IndexCrawler.CRAWL_DELAY_MS >= 4_000L)
    }

    @Test
    fun aRunIsBounded() {
        assertTrue("sixty pages a run: an Android worker's ten minutes, and a footprint that reads as browsing", IndexCrawlRun.PAGES_PER_RUN in 1..60)
        assertTrue("the playlist pass is a small budget on top, not a second crawl", PlaylistCrawlRun.FETCHES_PER_RUN in 1..12)
        assertTrue(PlaylistCrawlRun.PLAYLISTS_PER_SOURCE in 1..30)
    }

    @Test
    fun theWarmIsPacedLikeTheCrawl() {
        assertTrue("the warm pauses at least as long as the crawl between channels", WarmPace.DELAY_MS >= IndexCrawler.CRAWL_DELAY_MS)
        assertTrue("a walk is at most twelve channels", WarmPace.PER_RUN in 1..12)
        // The floor is the anti-ban half; the ceiling is freshness. A window
        // past the worker's six-hour period would let a home that is never
        // closed go staler than one that is.
        assertTrue("a page is asked for again after one to six hours", WarmPace.FRESH_MS in 60 * 60_000L..6 * 60 * 60_000L)
        assertTrue("a pull asks no sooner than the extractor's ten-minute memo", WarmPace.PULL_FRESH_MS >= 10 * 60_000L)
        assertEquals("a pull's window is the memo's own constant, not a copy of it", YouTubeRepository.INFO_TTL_MS, WarmPace.PULL_FRESH_MS)
        assertTrue("a walk stops after a few failures in a row, not twelve", WarmPace.STOP_AFTER_FAILURES in 1..3)
    }

    @Test
    fun theHubsRefreshIsPaidForOutOfThePlaylistBudget() {
        assertTrue("a finished channel's page 1 at most once a day", RefreshRun.REFRESH_MS >= 24 * 60 * 60_000L)
        assertTrue("one with no playlists at most every other day", RefreshRun.QUIET_MS >= 2 * RefreshRun.REFRESH_MS)
        assertTrue("a failed refresh waits hours, not a tick", RefreshRun.RETRY_MS >= 60 * 60_000L)
        assertTrue("the refresh spends part of the playlist pass's twelve", RefreshRun.PER_RUN in 1..PlaylistCrawlRun.FETCHES_PER_RUN)
        assertTrue(
            "and leaves the playlist pass at least half",
            PlaylistCrawlRun.FETCHES_PER_RUN - RefreshRun.PER_RUN >= PlaylistCrawlRun.FETCHES_PER_RUN / 2
        )
        assertTrue("a listing is taken again on a page-1 move or weekly, not daily", PlaylistCrawlRun.RELIST_MS >= 7 * 24 * 60 * 60_000L)
        assertTrue("a playlist whose count holds is read again at most monthly", PlaylistCrawlRun.REFETCH_MS >= 30L * 24 * 60 * 60_000L)
        assertTrue("a move re-takes only a listing big enough to pay for it", PlaylistCrawlRun.MOVED_RELIST_MIN >= 3)
    }

    /**
     * Requests a day one finished channel cost before the refresh: the
     * playlist pass took its listing every day - the channel's info, and its
     * Playlists tab when it had one (YouTube shows none on some channels with
     * no playlists) - and read every playlist on it again.
     */
    private fun before(playlists: Int, tab: Boolean): Double = 1.0 + (if (tab) 1.0 else 0.0) + playlists

    /**
     * And now, as an upper bound, for a channel whose page 1 moves on
     * [uploads] of its days, each upload moving one playlist's count:
     * - the refresh, its info and its Videos tab, every `REFRESH_MS`, or every
     *   `QUIET_MS` for a channel with no playlists;
     * - on a day page 1 moved, for a listing of `MOVED_RELIST_MIN` or more,
     *   the re-take, which happens only in the refresh's own tick while the
     *   info is in the extractor's ten-minute memo: the Playlists tab, and
     *   the one playlist whose count moved;
     * - the floor, counted cold and counted every week even when a move
     *   already re-took the listing: the info and the tab once a `RELIST_MS`;
     * - every playlist read again once a `REFETCH_MS`, whether it moved or not.
     * A channel with no playlists is never re-taken on a move, and its floor
     * waits for a refresh tick, so that is the tab at most. Counts the
     * extractor cannot give (-1, or more than a hundred) are re-read on every
     * re-take and are left out: they are rare on a channel's own playlists.
     */
    private fun after(playlists: Int, tab: Boolean, uploads: Double): Double {
        val tabCost = if (tab) 1.0 else 0.0
        val weeks = PlaylistCrawlRun.RELIST_MS / DAY
        if (playlists == 0) return 2.0 / (RefreshRun.QUIET_MS / DAY) + tabCost / weeks
        val refresh = 2.0 / (RefreshRun.REFRESH_MS / DAY)
        val moved = if (playlists >= PlaylistCrawlRun.MOVED_RELIST_MIN) uploads * (tabCost + 1.0) else 0.0
        val floor = (1.0 + tabCost) / weeks
        val month = playlists / (PlaylistCrawlRun.REFETCH_MS / DAY)
        return refresh + moved + floor + month
    }

    /**
     * The hub's day at YouTube does not grow. A finished channel with any
     * number of playlists up to the twenty kept - none, one, three and ten
     * among them - costs the same or less than before, whether it never
     * uploads, uploads on the three days in ten a kids' family sees, or
     * uploads every day. The one source that costs more is a playlist a parent
     * added directly, refreshed weekly where nothing asked about it before:
     * one request a week, bounded below and said where the work is recorded
     * (ROADMAP §10.5).
     */
    @Test
    fun theHubAsksYouTubeForNoMoreADayThanBefore() {
        val named = listOf(0, 1, 3, 10)
        assertTrue(named.all { it in 0..PlaylistCrawlRun.PLAYLISTS_PER_SOURCE })
        for (n in 0..PlaylistCrawlRun.PLAYLISTS_PER_SOURCE) {
            for (uploads in listOf(0.0, 0.3, 1.0)) {
                val tabs = if (n == 0) listOf(false, true) else listOf(true)
                for (tab in tabs) {
                    val was = before(n, tab)
                    val now = after(n, tab, uploads)
                    assertTrue(
                        "a finished channel with $n playlist(s), tab=$tab, page 1 moving on ${uploads * 100}% of days: $now a day against $was",
                        now <= was + 1e-9
                    )
                }
            }
        }
        // The residual, bounded rather than claimed away.
        assertTrue("a finished playlist source: one request a week", 1.0 / (PlaylistCrawlRun.RELIST_MS / DAY) <= 1.0 / 7 + 1e-9)
    }

    /**
     * The figures ROADMAP §10.5 and HOW-IT-WORKS §6b quote, from the same
     * model: a family's channels, all finished, three in ten uploading a day.
     */
    @Test
    fun theQuotedFamilyFiguresComeFromTheModel() {
        fun day(channels: Int, playlists: Int, model: (Int) -> Double) = Math.round(channels * model(playlists)).toInt()
        val was = { n: Int -> before(n, true) }
        val now = { n: Int -> after(n, true, 0.3) }
        assertEquals(240, day(20, 10, was))
        assertEquals(64, day(20, 10, now))
        assertEquals(600, day(50, 10, was))
        assertEquals(161, day(50, 10, now))
        assertEquals(100, day(20, 3, was))
        assertEquals(60, day(20, 3, now))
        assertEquals(250, day(50, 3, was))
        assertEquals(149, day(50, 3, now))
    }
}
