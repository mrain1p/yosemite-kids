package io.yosemitekids.app

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.PlaylistCrawlRun
import io.yosemitekids.app.data.PlaylistRef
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream

/**
 * The playlist crawl's rules: a bounded budget that carries an unfinished
 * channel into the next run, a listing taken again when the channel's page 1
 * moves or a week passes, a playlist read again only when its count moves or
 * a month passes, the Shorts playlist dropped, a channel YouTube says is gone
 * left alone, and a failure counted and stepped over. The hub runs this loop;
 * nothing else does.
 */
class PlaylistCrawlRunTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val DAY = 86_400_000L
    private fun newIndex() = ChannelIndex(File(tmp.root, "search-index"))
    private fun channel(id: String) = Source(id, "https://www.youtube.com/channel/$id", id, null, SourceKind.CHANNEL)
    private fun ref(id: String, name: String = id) = PlaylistRef(id, "https://www.youtube.com/playlist?list=$id", name, null, 3)
    private fun video(id: String) = Video("https://www.youtube.com/watch?v=$id", id, "c", null, 60)
    private fun row(id: String) = ChannelIndex.IndexedVideo(id, id, "c", null, 60, sourceId = "UC1")

    /** A channel the crawl has finished, newest video [newest]: what the refresh moves. */
    private fun finished(index: ChannelIndex, newest: String) = index.addVideos("UC1", listOf(row(newest)), complete = true)

    /** The refresh's tick for UC1: its page arrived, so its channel info is warm. */
    private val WARM = setOf("UC1")

    @Test
    fun `a channel's playlists and their videos land in the index, Shorts dropped`() = runBlocking {
        val index = newIndex()
        val fetched = mutableListOf<String>()
        val out = PlaylistCrawlRun.run(
            index, listOf(channel("UC1")),
            listPlaylists = { fetched += "list:${it.id}"; listOf(ref("PL1", "Songs"), ref("PLS", "Shorts"), ref("PL2", "Stories")) },
            playlistVideos = { fetched += "pl:${it.id}"; listOf(video("aaaaaaaaaaa"), video("bbbbbbbbbbb"), video("aaaaaaaaaaa")) },
            delayMs = 0, now = { 1_000L }
        )
        assertEquals(listOf("list:UC1", "pl:PL1", "pl:PL2"), fetched)
        assertEquals(3, out.fetches)
        assertEquals(1, out.refreshed)
        val listing = index.loadPlaylists("UC1")!!
        assertTrue(listing.complete)
        assertEquals(1_000L, listing.at)
        assertEquals(listOf("Songs", "Stories"), listing.playlists.map { it.name })
        assertEquals("ids once, in playlist order", listOf("aaaaaaaaaaa", "bbbbbbbbbbb"), listing.playlists[0].videoIds)
        assertEquals("playlists: 3 fetches, 1 channel(s) refreshed", out.summary)
    }

    @Test
    fun `the budget ends a run mid-channel and the next run carries on where it stopped`() = runBlocking {
        val index = newIndex()
        val fetched = mutableListOf<String>()
        val refs = (1..5).map { ref("PL$it") }
        val list: suspend (Source) -> List<PlaylistRef> = { fetched += "list:${it.id}"; refs }
        val videos: suspend (PlaylistRef) -> List<Video> = { fetched += "pl:${it.id}"; listOf(video("v${it.id}0000000")) }
        val first = PlaylistCrawlRun.run(index, listOf(channel("UC1"), channel("UC2")), list, videos, delayMs = 0, fetchesPerRun = 3, now = { 1_000L })
        assertEquals(listOf("list:UC1", "pl:PL1", "pl:PL2"), fetched)
        assertEquals(0, first.refreshed)
        val partial = index.loadPlaylists("UC1")!!
        assertFalse(partial.complete)
        assertEquals("what was fetched is kept", 2, partial.playlists.count { it.videoIds != null })
        // Next run: the unfinished channel first, without listing it again.
        fetched.clear()
        PlaylistCrawlRun.run(index, listOf(channel("UC1"), channel("UC2")), list, videos, delayMs = 0, fetchesPerRun = 4, now = { 2_000L })
        assertEquals(listOf("pl:PL3", "pl:PL4", "pl:PL5", "list:UC2"), fetched)
        assertTrue(index.loadPlaylists("UC1")!!.complete)
        assertEquals("finished on this run, stamped with this run's time", 2_000L, index.loadPlaylists("UC1")!!.at)
    }

    @Test
    fun `a finished listing is re-taken when its channel's page 1 moves or after a week, and a gone channel is never asked`() = runBlocking {
        val index = newIndex()
        finished(index, "v1000000001")
        var t = 1_000L
        val fetched = mutableListOf<String>()
        val list: suspend (Source) -> List<PlaylistRef> = { fetched += "list:${it.id}"; listOf(ref("PL1"), ref("PL2"), ref("PL3")) }
        val videos: suspend (PlaylistRef) -> List<Video> = { fetched += "pl:${it.id}"; listOf(video("aaaaaaaaaaa")) }
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        assertEquals(listOf("list:UC1", "pl:PL1", "pl:PL2", "pl:PL3"), fetched)
        assertEquals("the listing remembers the page 1 it was taken against", "v1000000001", index.loadPlaylists("UC1")!!.newest)
        fetched.clear()
        t += 3 * DAY
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, warm = WARM, now = { t })
        assertTrue("page 1 has not moved and it is not a week: nothing asked", fetched.isEmpty())
        // The refresh found an upload, which may have gone into a playlist.
        index.addVideos("UC1", listOf(row("v1000000002")))
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        assertTrue("a tick that did not refresh UC1 would list it cold: the move waits for the next refresh", fetched.isEmpty())
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, warm = WARM, now = { t })
        assertEquals("listed again, and no count moved, so nothing is read", listOf("list:UC1"), fetched)
        assertEquals(listOf("aaaaaaaaaaa"), index.loadPlaylists("UC1")!!.playlists.first().videoIds)
        fetched.clear()
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, warm = WARM, now = { t })
        assertTrue("once re-taken, it is not due again", fetched.isEmpty())
        t += PlaylistCrawlRun.RELIST_MS
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        assertEquals("a week on: listed again with no upload at all, warm or not", listOf("list:UC1"), fetched)
        // Gone from YouTube: its playlists are not worth a fetch either.
        fetched.clear()
        index.markGone("UC2", "The channel was terminated.", t)
        PlaylistCrawlRun.run(index, listOf(channel("UC2")), list, videos, delayMs = 0, now = { t })
        assertTrue(fetched.isEmpty())
        assertNull(index.loadPlaylists("UC2"))
    }

    @Test
    fun `a failed fetch is counted, reported and stepped over`() = runBlocking {
        val index = newIndex()
        val seen = mutableListOf<Throwable>()
        val out = PlaylistCrawlRun.run(
            index, listOf(channel("UC1"), channel("UC2")),
            listPlaylists = { if (it.id == "UC1") throw IllegalStateException("boom") else listOf(ref("PL1")) },
            playlistVideos = { emptyList() },
            onFailure = { seen += it }, delayMs = 0, now = { 1_000L }
        )
        assertEquals(1, out.failures)
        assertEquals("boom", seen.single().message)
        assertNull(index.loadPlaylists("UC1"))
        assertTrue("UC2 was still done", index.loadPlaylists("UC2")!!.complete)
        assertEquals("playlists: 3 fetches, 1 channel(s) refreshed, 1 failed", out.summary)
    }

    @Test
    fun `a playlist YouTube has deleted is parked rather than re-fetched for ever`() = runBlocking {
        val index = newIndex()
        val asked = mutableListOf<String>()
        val gone = org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException(
            "Got error: \"The playlist does not exist.\""
        )
        val out = PlaylistCrawlRun.run(
            index, listOf(channel("UC1")),
            listPlaylists = { listOf(ref("PL1", "Songs"), ref("PLDEAD", "Gone")) },
            playlistVideos = { r ->
                asked += r.id
                if (r.id == "PLDEAD") throw gone else listOf(video("aaaaaaaaaaa"))
            },
            delayMs = 0, now = { 1_000L }
        )

        assertEquals("both were asked once", listOf("PL1", "PLDEAD"), asked)
        assertEquals("and the deleted one is still counted a failure", 1, out.failures)

        // The point: the listing COMPLETES. Before this, videoIds stayed null
        // for the dead playlist, the listing never completed, `due` always
        // held this channel, and the pass asked YouTube for a playlist that
        // does not exist every fifteen minutes until somebody noticed.
        val listing = index.loadPlaylists("UC1")!!
        assertTrue("the channel's listing is finished", listing.complete)
        assertEquals(listOf("aaaaaaaaaaa"), listing.playlists.first { it.id == "PL1" }.videoIds)
        assertEquals(
            "the dead one is answered with nothing, not left unanswered",
            emptyList<String>(), listing.playlists.first { it.id == "PLDEAD" }.videoIds
        )

        // And the next run leaves it alone until the listing is re-taken.
        val again = PlaylistCrawlRun.run(
            index, listOf(channel("UC1")),
            listPlaylists = { throw IllegalStateException("must not re-list") },
            playlistVideos = { throw IllegalStateException("must not re-fetch") },
            delayMs = 0, now = { 2_000L }
        )
        assertEquals(0, again.fetches)
    }

    @Test
    fun `a parked playlist is named in the hub's log, with the channel it belongs to`() = runBlocking {
        // Guard 82 can only see the shape of this line; this sees its values -
        // the playlist's name and id, and the channel by name, as HubCrawl
        // names a gone channel. It shipped once as "playlist  on  is gone".
        val bluey = Source("UC1", "https://www.youtube.com/channel/UC1", "Bluey", null, SourceKind.CHANNEL)
        val gone = org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException(
            "Got error: \"The playlist does not exist.\""
        )
        val said = ByteArrayOutputStream()
        val was = System.out
        System.setOut(PrintStream(said, true, "UTF-8"))
        try {
            PlaylistCrawlRun.run(
                newIndex(), listOf(bluey),
                listPlaylists = { listOf(ref("PLDEAD", "Old songs")) },
                playlistVideos = { throw gone },
                delayMs = 0, now = { 1_000L }
            )
        } finally {
            System.setOut(was)
        }
        val log = said.toString("UTF-8")
        assertTrue(log, "playlist Old songs (PLDEAD) on Bluey is gone from YouTube" in log)
    }

    @Test
    fun `a playlist that merely timed out is tried again on the next run`() = runBlocking {
        val index = newIndex()
        var attempts = 0
        PlaylistCrawlRun.run(
            index, listOf(channel("UC1")),
            listPlaylists = { listOf(ref("PL1", "Songs")) },
            playlistVideos = { attempts++; throw java.io.IOException("timed out") },
            delayMs = 0, now = { 1_000L }
        )
        val listing = index.loadPlaylists("UC1")!!
        assertFalse("a timeout is not an answer, so the listing is unfinished", listing.complete)
        assertNull(listing.playlists.first().videoIds)

        PlaylistCrawlRun.run(
            index, listOf(channel("UC1")),
            listPlaylists = { listOf(ref("PL1", "Songs")) },
            playlistVideos = { attempts++; listOf(video("aaaaaaaaaaa")) },
            delayMs = 0, now = { 2_000L }
        )
        assertEquals("asked again", 2, attempts)
        assertTrue(index.loadPlaylists("UC1")!!.complete)
    }

    @Test
    fun `a listing of one or two playlists waits for the floor, even on a move the refresh just saw`() = runBlocking {
        // A re-take on a move is the tab and the playlist that moved, on top of
        // the refresh: with one or two playlists the old daily re-take was
        // cheaper than that, so these do not pay it (CrawlPacingTest's model).
        val index = newIndex()
        finished(index, "v1000000001")
        var t = 1_000L
        val fetched = mutableListOf<String>()
        val list: suspend (Source) -> List<PlaylistRef> = { fetched += "list:${it.id}"; listOf(ref("PL1"), ref("PL2")) }
        val videos: suspend (PlaylistRef) -> List<Video> = { fetched += "pl:${it.id}"; listOf(video("aaaaaaaaaaa")) }
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        fetched.clear()
        index.addVideos("UC1", listOf(row("v1000000002")))
        t += DAY
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, warm = WARM, now = { t })
        assertTrue(fetched.isEmpty())
        t += PlaylistCrawlRun.RELIST_MS
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        assertEquals(listOf("list:UC1"), fetched)
    }

    @Test
    fun `a playlist is read again only when its count moved or a month passed`() = runBlocking {
        val index = newIndex()
        finished(index, "v1000000001")
        var t = 1_000L
        var counts = mapOf("PL1" to 3L, "PL2" to 3L, "PL3" to 3L)
        val fetched = mutableListOf<String>()
        val list: suspend (Source) -> List<PlaylistRef> = {
            fetched += "list"
            counts.map { (id, n) -> PlaylistRef(id, "https://www.youtube.com/playlist?list=$id", id, null, n) }
        }
        val videos: suspend (PlaylistRef) -> List<Video> = {
            fetched += "pl:${it.id}"
            listOf(video(if (it.id == "PL1") "aaaaaaaaaaa" else "bbbbbbbbbbb"))
        }
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        assertEquals(listOf("list", "pl:PL1", "pl:PL2", "pl:PL3"), fetched)
        val pl2 = index.loadPlaylists("UC1")!!.playlists.first { it.id == "PL2" }
        assertEquals("when it was read is kept beside it", 1_000L, pl2.fetchedAt)

        // A day later an upload moved page 1, and PL1's count with it.
        fetched.clear()
        t += DAY
        counts = mapOf("PL1" to 4L, "PL2" to 3L, "PL3" to 3L)
        index.addVideos("UC1", listOf(row("v1000000002")))
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, warm = WARM, now = { t })
        assertEquals(listOf("list", "pl:PL1"), fetched)
        val kept = index.loadPlaylists("UC1")!!.playlists.first { it.id == "PL2" }
        assertEquals("PL2 is carried as it was", pl2.videoIds, kept.videoIds)
        assertEquals("and so is when it was read", pl2.fetchedAt, kept.fetchedAt)
        assertTrue(index.loadPlaylists("UC1")!!.complete)

        // A month on, an equal count is not trusted: it can hide a swap.
        fetched.clear()
        t += PlaylistCrawlRun.REFETCH_MS
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        assertTrue(fetched.toString(), "pl:PL2" in fetched && "pl:PL3" in fetched)
    }

    @Test
    fun `an unknown count is always read again`() = runBlocking {
        val index = newIndex()
        finished(index, "v1000000001")
        var t = 1_000L
        val fetched = mutableListOf<String>()
        // The extractor's -1: it does not know, so a held copy cannot be compared.
        val list: suspend (Source) -> List<PlaylistRef> = {
            fetched += "list"
            listOf(PlaylistRef("PL1", "https://www.youtube.com/playlist?list=PL1", "Songs", null, -1))
        }
        val videos: suspend (PlaylistRef) -> List<Video> = { fetched += "pl:${it.id}"; listOf(video("aaaaaaaaaaa")) }
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        fetched.clear()
        t += PlaylistCrawlRun.RELIST_MS
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        assertEquals(listOf("list", "pl:PL1"), fetched)
    }

    @Test
    fun `a listing written before this build is re-taken once and keeps its playlists`() = runBlocking {
        val index = newIndex()
        finished(index, "v1000000001")
        // An older hub's file: no page 1 it was taken against, no read times.
        val p = { id: String -> """{"id":"$id","url":"u","name":"$id","n":3,"v":["aaaaaaaaaaa"]}""" }
        File(tmp.root, "search-index/playlists/UC1.json").apply {
            parentFile.mkdirs()
            writeText("""{"at":1000,"complete":true,"playlists":[${p("PL1")},${p("PL2")},${p("PL3")}]}""")
        }
        val fetched = mutableListOf<String>()
        val list: suspend (Source) -> List<PlaylistRef> = { fetched += "list:${it.id}"; listOf(ref("PL1"), ref("PL2"), ref("PL3")) }
        val videos: suspend (PlaylistRef) -> List<Video> = { fetched += "pl:${it.id}"; emptyList() }
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, warm = WARM, now = { 2 * DAY })
        assertEquals("one listing, at the first refresh, and no playlist read again", listOf("list:UC1"), fetched)
        val saved = index.loadPlaylists("UC1")!!
        assertTrue(saved.complete)
        assertEquals("v1000000001", saved.newest)
        assertEquals(listOf("aaaaaaaaaaa"), saved.playlists.first().videoIds)
        assertEquals("the old listing's time stands in for when it was read", 1_000L, saved.playlists.first().fetchedAt)
        fetched.clear()
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, warm = WARM, now = { 2 * DAY + 1 })
        assertTrue("and only once", fetched.isEmpty())
    }

    @Test
    fun `a small listing written before this build waits for its floor rather than re-taking at upgrade`() = runBlocking {
        val index = newIndex()
        finished(index, "v1000000001")
        File(tmp.root, "search-index/playlists/UC1.json").apply {
            parentFile.mkdirs()
            writeText("""{"at":1000,"complete":true,"playlists":[{"id":"PL1","url":"u","name":"Songs","n":3,"v":["aaaaaaaaaaa"]}]}""")
        }
        val fetched = mutableListOf<String>()
        PlaylistCrawlRun.run(
            index, listOf(channel("UC1")),
            listPlaylists = { fetched += "list:${it.id}"; listOf(ref("PL1", "Songs")) },
            playlistVideos = { fetched += "pl:${it.id}"; emptyList() },
            delayMs = 0, warm = WARM, now = { 2 * DAY }
        )
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun `a channel with no playlists is listed again only at the floor, while the refresh has its info warm`() = runBlocking {
        val index = newIndex()
        finished(index, "v1000000001")
        var t = 1_000L
        val fetched = mutableListOf<String>()
        val list: suspend (Source) -> List<PlaylistRef> = { fetched += "list:${it.id}"; emptyList() }
        val videos: suspend (PlaylistRef) -> List<Video> = { fetched += "pl:${it.id}"; emptyList() }
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        assertEquals(listOf("list:UC1"), fetched)
        fetched.clear()
        // An upload: nothing a re-take could find in a channel with no playlists.
        index.addVideos("UC1", listOf(row("v1000000002")))
        t += DAY
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        assertTrue("never on a move", fetched.isEmpty())
        t += PlaylistCrawlRun.RELIST_MS
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, now = { t })
        assertTrue("at the floor, but its info is not in the extractor's memo", fetched.isEmpty())
        PlaylistCrawlRun.run(index, listOf(channel("UC1")), list, videos, delayMs = 0, warm = setOf("UC1"), now = { t })
        assertEquals("in a tick the refresh asked for it", listOf("list:UC1"), fetched)
    }

    @Test
    fun `the channels the refresh just asked for are listed first`() = runBlocking {
        val index = newIndex()
        val fetched = mutableListOf<String>()
        PlaylistCrawlRun.run(
            index, listOf(channel("UC1"), channel("UC2")),
            listPlaylists = { fetched += "list:${it.id}"; emptyList() },
            playlistVideos = { emptyList() },
            delayMs = 0, fetchesPerRun = 1, warm = setOf("UC2"), now = { 1_000L }
        )
        assertEquals("its info is in the extractor's memo for ten minutes", listOf("list:UC2"), fetched)
    }
}
