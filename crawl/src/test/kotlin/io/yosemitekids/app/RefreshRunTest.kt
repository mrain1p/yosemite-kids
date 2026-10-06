package io.yosemitekids.app

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.IndexCrawlRun
import io.yosemitekids.app.data.PlaylistCrawlRun
import io.yosemitekids.app.data.RefreshRun
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Video
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.File

/**
 * The hub's page 1 of a finished source: merged on top as a phone's feed
 * refresh is merged, `complete` left alone except for a gap, each source
 * asked at its own cadence, a failure and a gone source given a time of their
 * own, and the walk paced and stopped at a wall. `HubCrawlTest` owns how the
 * hub runs it; `CrawlPacingTest` its numbers.
 */
class RefreshRunTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val T = 1_780_000_000_000L
    private fun newIndex() = ChannelIndex(File(tmp.root, "search-index"))
    private fun channel(id: String) = Source(id, "https://www.youtube.com/channel/$id", id, null, SourceKind.CHANNEL)
    private fun playlist(id: String) = Source(id, "https://www.youtube.com/playlist?list=$id", id, null, SourceKind.PLAYLIST)

    /** An eleven-character id, so a [Video] parses it back out of its URL. */
    private fun id(tag: String) = tag.padStart(11, '0')
    private fun video(tag: String) = Video(Video.watchUrl(id(tag)), "Video $tag", "c", null, 120)
    private fun row(tag: String, source: String = "UC1") = ChannelIndex.IndexedVideo(
        videoId = id(tag), title = "Video $tag", channelName = "c",
        thumbnailUrl = null, durationSeconds = 120, sourceId = source
    )

    private fun finished(index: ChannelIndex, source: String, vararg tags: String) =
        index.addVideos(source, tags.map { row(it, source) }, complete = true)

    @Test
    fun `a new upload lands on top of a finished source and leaves it finished`() {
        val index = newIndex()
        finished(index, "UC1", "v2", "v1")
        val seen = RefreshRun.absorb(index, "UC1", listOf(video("v3"), video("v2"), video("v1")))
        assertEquals(RefreshRun.Seen(fresh = 1, gap = false), seen)
        assertEquals(listOf(id("v3"), id("v2"), id("v1")), index.loadSource("UC1").map { it.videoId })
        assertTrue("an upload at the top says nothing about the back catalogue", index.state("UC1")!!.complete)
        assertEquals(id("v3"), index.state("UC1")!!.newestVideoId)
    }

    @Test
    fun `an unchanged page costs one fetch and nothing a device would pull`() = runBlocking {
        val index = newIndex()
        finished(index, "UC1", "v2", "v1")
        val hash = index.state("UC1")!!.contentHash()
        var calls = 0
        val out = RefreshRun.run(
            index, listOf(channel("UC1")),
            refreshOnce = { s -> calls++; RefreshRun.absorb(index, s.id, listOf(video("v2"), video("v1"))) },
            delayMs = 0, now = { T }
        )
        assertEquals(1, calls)
        assertEquals(1, out.fetches)
        assertEquals(0, out.fresh)
        assertEquals("the devices' push comparison sees nothing new", hash, index.state("UC1")!!.contentHash())
        assertEquals("refresh: 1 checked, 0 new video(s)", out.summary)
    }

    @Test
    fun `a source is asked again after a day, a failure after six hours, a gone source after a day`() = runBlocking {
        val index = newIndex()
        finished(index, "UC1", "v1")
        RefreshRun.run(index, listOf(channel("UC1")), refreshOnce = { RefreshRun.Seen(0, false) }, delayMs = 0, now = { T })
        assertTrue(RefreshRun.due(index, listOf(channel("UC1")), T + RefreshRun.REFRESH_MS - 1).isEmpty())
        assertEquals(listOf("UC1"), RefreshRun.due(index, listOf(channel("UC1")), T + RefreshRun.REFRESH_MS).map { it.id })

        // A failure that is not YouTube's "gone": not every tick, and not a day.
        val t1 = T + RefreshRun.REFRESH_MS
        val failed = mutableListOf<String>()
        val out = RefreshRun.run(
            index, listOf(channel("UC1")),
            refreshOnce = { throw java.io.IOException("timed out") },
            onFailure = { s, e -> failed += "${s.id}: ${e.message}" },
            delayMs = 0, now = { t1 }
        )
        assertEquals(listOf("UC1: timed out"), failed)
        assertEquals(1, out.failures)
        assertFalse("one failure is a channel, not a wall", out.walled)
        assertEquals(t1 + RefreshRun.RETRY_MS, index.refreshDue()["UC1"])

        // Gone: marked as the crawl marks it, and left for a day.
        val t2 = t1 + RefreshRun.RETRY_MS
        val gone = mutableListOf<String>()
        RefreshRun.run(
            index, listOf(channel("UC1")),
            refreshOnce = { throw ContentNotAvailableException("Got error: \"This channel was terminated.\"") },
            onGone = { s, why -> gone += "${s.id}: $why" },
            delayMs = 0, now = { t2 }
        )
        assertEquals(listOf("UC1: This channel was terminated."), gone)
        assertEquals("This channel was terminated.", index.state("UC1")!!.gone)
        assertEquals(t2 + IndexCrawlRun.GONE_RETRY_MS, index.refreshDue()["UC1"])
    }

    @Test
    fun `a channel with no playlists is asked every other day, and a playlist once a week`() = runBlocking {
        val index = newIndex()
        finished(index, "UCbare", "v1")
        finished(index, "PLlist", "p1")
        finished(index, "UCrich", "r1")
        index.savePlaylists("UCbare", ChannelIndex.PlaylistListing(at = T, complete = true, playlists = emptyList()))
        index.savePlaylists(
            "UCrich",
            ChannelIndex.PlaylistListing(
                at = T, complete = true,
                playlists = listOf(ChannelIndex.IndexedPlaylist("PL1", "u", "Songs", null, 3, listOf(id("r1"))))
            )
        )
        val sources = listOf(channel("UCbare"), playlist("PLlist"), channel("UCrich"))
        RefreshRun.run(index, sources, refreshOnce = { RefreshRun.Seen(0, false) }, delayMs = 0, now = { T })
        val due = index.refreshDue()
        assertEquals("its listing cost a request a day; a refresh costs two", T + RefreshRun.QUIET_MS, due["UCbare"])
        assertEquals("nothing was asked about a finished playlist before", T + PlaylistCrawlRun.RELIST_MS, due["PLlist"])
        assertEquals(T + RefreshRun.REFRESH_MS, due["UCrich"])
    }

    @Test
    fun `a page that arrives clears a gone mark even when nothing is new`() {
        val index = newIndex()
        finished(index, "UC1", "v1")
        index.markGone("UC1", "This channel does not exist.", T)
        RefreshRun.absorb(index, "UC1", listOf(video("v1")))
        assertNull(index.state("UC1")!!.gone)
        assertTrue("and it is still finished", index.state("UC1")!!.complete)
    }

    @Test
    fun `a full page with nothing the index knows sends the crawl back`() {
        val index = newIndex()
        finished(index, "UC1", "o1", "o2", "o3", "o4", "o5")
        // Five new: an ordinary week. Merged on top, still finished.
        val small = RefreshRun.absorb(index, "UC1", (1..5).map { video("s$it") })
        assertFalse(small.gap)
        assertTrue(index.state("UC1")!!.complete)
        // A whole page of strangers: more arrived than a page holds, and only
        // the crawl can fill the hole between this page and what was known.
        val big = RefreshRun.absorb(index, "UC1", (1..20).map { video("n$it") })
        assertEquals(RefreshRun.Seen(fresh = 20, gap = true), big)
        assertFalse(index.state("UC1")!!.complete)
    }

    @Test
    fun `only finished sources are refreshed, never-refreshed first, at most PER_RUN`() = runBlocking {
        val index = newIndex()
        finished(index, "A", "a1")
        finished(index, "B", "b1")
        index.addVideos("C", listOf(row("c1", "C")), complete = false)
        finished(index, "D", "d1")
        index.setRefreshDue("B", T - 1_000)
        index.setRefreshDue("D", T + 1_000)
        val sources = listOf(channel("D"), channel("C"), channel("B"), channel("A"))
        val asked = mutableListOf<String>()
        val out = RefreshRun.run(index, sources, refreshOnce = { asked += it.id; RefreshRun.Seen(0, false) }, delayMs = 0, now = { T })
        assertEquals("C is the index pass's; D is not due", listOf("A", "B"), asked)
        assertEquals("the playlist pass takes these first, while their info is warm", setOf("A", "B"), out.warm)

        val index2 = ChannelIndex(File(tmp.root, "two"))
        finished(index2, "A", "a1")
        finished(index2, "B", "b1")
        asked.clear()
        RefreshRun.run(index2, listOf(channel("A"), channel("B")), refreshOnce = { asked += it.id; RefreshRun.Seen(0, false) }, delayMs = 0, perRun = 1, now = { T })
        assertEquals(listOf("A"), asked)
        assertTrue(RefreshRun.PER_RUN in 1..PlaylistCrawlRun.FETCHES_PER_RUN)
    }

    @Test
    fun `the walk is paced and stops at a wall`() = runBlocking {
        val index = newIndex()
        listOf("A", "B", "C").forEach { finished(index, it, "${it.lowercase()}1") }
        val sources = listOf(channel("A"), channel("B"), channel("C"))
        val starts = mutableListOf<Long>()
        RefreshRun.run(
            index, sources,
            refreshOnce = { starts += System.nanoTime(); RefreshRun.Seen(0, false) },
            delayMs = 25, now = { T }
        )
        assertEquals(3, starts.size)
        starts.zipWithNext { a, b -> assertTrue("4 s in production; 25 ms here", (b - a) / 1_000_000 >= 25) }

        val walled = ChannelIndex(File(tmp.root, "walled"))
        listOf("A", "B", "C").forEach { finished(walled, it, "${it.lowercase()}1") }
        val asked = mutableListOf<String>()
        val out = RefreshRun.run(
            walled, sources,
            refreshOnce = { asked += it.id; throw ReCaptchaException("x", "u") },
            delayMs = 0, now = { T }
        )
        assertEquals("asking again inside a wall only makes it taller", listOf("A"), asked)
        assertTrue(out.stopped)
        assertTrue("nothing refreshed and stopped: the hub backs off", out.walled)
        assertTrue("a page that never arrived left nothing warm", out.warm.isEmpty())
        assertTrue(out.summary, out.summary.endsWith(", 1 failed, stopped early"))
    }

    @Test
    fun `a wall after a page that arrived is still a wall`() = runBlocking {
        val index = newIndex()
        listOf("A", "B", "C").forEach { finished(index, it, "${it.lowercase()}1") }
        val asked = mutableListOf<String>()
        val out = RefreshRun.run(
            index, listOf(channel("A"), channel("B"), channel("C")),
            refreshOnce = { s ->
                asked += s.id
                if (s.id == "B") throw ReCaptchaException("x", "u")
                RefreshRun.Seen(0, false)
            },
            delayMs = 0, now = { T }
        )
        assertEquals(listOf("A", "B"), asked)
        assertEquals(1, out.refreshed)
        assertTrue(out.stopped)
        assertTrue("one good page says nothing about the next request: the hub backs off", out.walled)
        assertEquals(setOf("A"), out.warm)
    }

    @Test
    fun `two plain failures after a page that arrived are one bad channel, not a wall`() = runBlocking {
        val index = newIndex()
        listOf("A", "B", "C").forEach { finished(index, it, "${it.lowercase()}1") }
        val out = RefreshRun.run(
            index, listOf(channel("A"), channel("B"), channel("C")),
            refreshOnce = { s -> if (s.id == "A") RefreshRun.Seen(0, false) else throw java.io.IOException("parse") },
            delayMs = 0, now = { T }
        )
        assertEquals(1, out.refreshed)
        assertTrue("two in a row ends the walk", out.stopped)
        assertFalse("but with a page to show and no wall, nothing backs off", out.walled)
    }

    @Test
    fun `dropping a source forgets when it was due`() {
        val index = newIndex()
        index.setRefreshDue("UC1", 5)
        index.setRefreshDue("UC2", 7)
        index.dropSource("UC1")
        assertEquals(mapOf("UC2" to 7L), index.refreshDue())
    }
}
