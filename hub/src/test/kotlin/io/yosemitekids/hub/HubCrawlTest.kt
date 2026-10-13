package io.yosemitekids.hub

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.HubSelfToken
import io.yosemitekids.app.data.PlaylistCrawlRun
import io.yosemitekids.app.data.PlaylistRef
import io.yosemitekids.app.data.RefreshRun
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.File

/**
 * The scheduler around IndexCrawlRun, which IndexCrawlRunTest owns. What is
 * pinned here is the hub's own: the master gate, the drop pass that runs
 * regardless, and the backoff that keeps a walled NAS address quiet.
 */
class HubCrawlTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val T = 1_780_000_000_000L
    private val ME = HubSelfToken(".hub0123456789abcdef0123456789ab")
    private val PHONE = "0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a"
    private var clock = T
    private lateinit var store: HubStore
    private lateinit var index: ChannelIndex

    @Before
    fun setUp() {
        val dir = tmp.newFolder("hub")
        store = HubStore(dir)
        index = ChannelIndex(File(dir, "search-index"))
    }

    private fun entry(id: String) = WhitelistEntry(
        id = id, url = "https://www.youtube.com/channel/$id", label = null, kind = SourceKind.CHANNEL
    )

    private fun config(master: String?, vararg ids: String) {
        store.edit("test", T) {
            Whitelist(sources = ids.map(::entry), blockedVideoIds = emptySet(), masterDeviceToken = master)
        }
    }

    private fun video(sourceId: String) = ChannelIndex.IndexedVideo(
        videoId = "v-$sourceId", title = "t", channelName = "c",
        thumbnailUrl = null, durationSeconds = 60, sourceId = sourceId
    )

    private fun crawl(
        dropped: MutableList<String> = mutableListOf(),
        crawlOnce: suspend (Source) -> Boolean
    ) = HubCrawl(
        store, index, ME, crawlOnce,
        dropSource = { dropped += it; index.dropSource(it) },
        pacingMs = 0
    ) { clock }

    @Test
    fun `only the master crawls`() {
        config(PHONE, "UCa")
        var calls = 0
        val c = crawl { calls++; false }
        assertNull(c.runOnce())
        assertEquals(0, calls)
        assertTrue(c.last, c.last.contains("not building"))
    }

    @Test
    fun `the master crawls a bounded batch and stamps the run`() {
        config(ME.value, "UCa", "UCb")
        var calls = 0
        val out = crawl { calls++; calls < 5 }.runOnce()!!
        assertEquals(4, out.pages)
        assertFalse(out.failed)
        assertEquals(4, index.lastRunInfo()!!.pages)
    }

    @Test
    fun `a channel the config dropped leaves the index on every pass, master or not`() {
        config(PHONE, "UCa")
        index.addVideos("UCzzz", listOf(video("UCzzz")), complete = true)
        val dropped = mutableListOf<String>()
        crawl(dropped) { false }.runOnce()
        assertEquals(listOf("UCzzz"), dropped)
        assertNull(index.state("UCzzz"))
    }

    @Test
    fun `failed runs back off, doubling to a cap, and one good run resets`() {
        config(ME.value, "UCa")
        var wall = true
        val c = crawl { if (wall) throw IllegalStateException("429") else false }

        assertTrue(c.runOnce()!!.failed)
        assertEquals(HubCrawl.PERIOD_MS, c.backoffMs)
        clock = T + 60_000L
        assertNull("inside the backoff nothing is fetched", c.runOnce())
        assertTrue(c.last, c.last.contains("backing off"))

        clock = T + HubCrawl.PERIOD_MS
        assertTrue(c.runOnce()!!.failed)
        assertEquals(2 * HubCrawl.PERIOD_MS, c.backoffMs)

        repeat(12) { clock += HubCrawl.MAX_BACKOFF_MS; c.runOnce() }
        assertEquals(HubCrawl.MAX_BACKOFF_MS, c.backoffMs)

        wall = false
        clock += HubCrawl.MAX_BACKOFF_MS
        val ok = c.runOnce()!!
        assertFalse(ok.failed)
        assertEquals(0L, c.backoffMs)
    }

    @Test
    fun `the crawl stands aside while a child is watching, and runs at the next tick`() {
        config(ME.value, "UCa")
        var watching = true
        var calls = 0
        val c = HubCrawl(
            store, index, ME, crawlOnce = { calls++; false },
            dropSource = { index.dropSource(it) }, pacingMs = 0, watching = { watching }
        ) { clock }
        assertNull("a child's video comes first", c.runOnce())
        assertEquals(0, calls)
        assertTrue(c.last, c.last.contains("standing aside for a watching child, 1 turn in a row"))
        assertEquals("counted, for the console's Search index card", 1, c.stoodAside)
        assertEquals("not a failure: no backoff", 0L, c.backoffMs)
        watching = false
        assertNotNull(c.runOnce())
        assertEquals(1, calls)
        assertEquals(0, c.stoodAside)
    }

    @Test
    fun `a watching child holds the crawl for eight ticks, then one small pass runs and the count starts again`() {
        config(ME.value, "UCa", "UCb")
        index.addVideos("UCb", listOf(video("UCb")), complete = true)
        var pages = 0
        var refreshes = 0
        var lists = 0
        val c = HubCrawl(
            store, index, ME, crawlOnce = { pages++; true },
            dropSource = { index.dropSource(it) }, pacingMs = 0,
            listPlaylists = { lists++; emptyList() },
            playlistVideos = { emptyList() },
            refreshOnce = { refreshes++; RefreshRun.Seen(0, false) },
            watching = { true }
        ) { clock }
        for (n in 1..HubCrawl.STAND_ASIDE_TICKS) {
            assertNull("tick $n stands aside", c.runOnce())
            assertEquals(n, c.stoodAside)
        }
        assertEquals(0, pages)
        val small = c.runOnce()!!
        assertEquals("index pages only, and few of them", HubCrawl.PAGES_WHILE_WATCHING, small.pages)
        assertEquals(HubCrawl.PAGES_WHILE_WATCHING, pages)
        assertEquals("the refresh waits for the child", 0, refreshes)
        assertEquals("and so do the playlists", 0, lists)
        assertEquals(0, c.stoodAside)
        assertTrue(c.last, c.last.contains("ran a small pass"))
        assertNull("the count starts again", c.runOnce())
        assertEquals(1, c.stoodAside)
    }

    @Test
    fun `a tick that stops for another reason resets the count`() {
        config(ME.value, "UCa")
        val c = HubCrawl(
            store, index, ME, crawlOnce = { false },
            dropSource = { index.dropSource(it) }, pacingMs = 0, watching = { true }
        ) { clock }
        repeat(3) { c.runOnce() }
        assertEquals(3, c.stoodAside)
        c.pause(true)
        assertNull(c.runOnce())
        assertEquals("a pause is not a child watching", 0, c.stoodAside)
    }

    @Test
    fun `a parent's pause holds across restarts and stops the crawl until resumed`() {
        config(ME.value, "UCa")
        var calls = 0
        val c = crawl { calls++; false }
        c.pause(true)
        assertTrue(c.paused)
        assertNull(c.runOnce())
        assertEquals(0, calls)
        assertTrue(c.last, c.last.contains("paused"))
        // A fresh HubCrawl over the same data dir - a restarted container - is still paused.
        assertTrue("the switch is a file on the volume", crawl { false }.paused)
        // Written whole (guard 107), and saying who put it there to whoever
        // finds it on the volume.
        assertEquals("paused by a parent", File(store.dataDir, "crawl-paused").readText())
        assertFalse(File(store.dataDir, "crawl-paused.tmp").exists())
        c.pause(false)
        assertNotNull(c.runOnce())
        assertEquals(1, calls)
    }

    @Test
    fun `after the index pass the hub refreshes finished channels out of the playlist budget`() {
        val ids = listOf("UCa", "UCb", "UCc", "UCd", "UCe", "UCf")
        config(ME.value, *ids.toTypedArray())
        ids.forEach { index.addVideos(it, listOf(video(it)), complete = true) }
        var refreshes = 0
        var lists = 0
        var reads = 0
        val c = HubCrawl(
            store, index, ME, crawlOnce = { false },
            dropSource = { index.dropSource(it) }, pacingMs = 0,
            listPlaylists = { lists++; listOf(PlaylistRef("PL${it.id}", "https://www.youtube.com/playlist?list=PL${it.id}", "Songs", null, 3)) },
            playlistVideos = { reads++; emptyList() },
            refreshOnce = { refreshes++; RefreshRun.Seen(0, false) }
        ) { clock }
        assertNotNull(c.runOnce())
        assertEquals(RefreshRun.PER_RUN, refreshes)
        assertTrue(
            "the refresh and the playlist pass share the twelve: $refreshes + $lists + $reads",
            refreshes + lists + reads <= PlaylistCrawlRun.FETCHES_PER_RUN
        )
        assertTrue(c.last, c.last.contains("refresh: 4 checked"))
    }

    @Test
    fun `a wall in the refresh backs the hub off, marks the run failed and skips the playlist pass`() {
        config(ME.value, "UCa", "UCb")
        index.addVideos("UCa", listOf(video("UCa")), complete = true)
        index.addVideos("UCb", listOf(video("UCb")), complete = true)
        var lists = 0
        val c = HubCrawl(
            store, index, ME, crawlOnce = { false },
            dropSource = { index.dropSource(it) }, pacingMs = 0,
            listPlaylists = { lists++; emptyList() },
            playlistVideos = { emptyList() },
            refreshOnce = { throw ReCaptchaException("x", "u") }
        ) { clock }
        assertNotNull("the index pass ran; it had nothing to do", c.runOnce())
        assertEquals(HubCrawl.PERIOD_MS, c.backoffMs)
        assertEquals("a bot wall is a bot wall", 0, lists)
        assertTrue("the red dot comes up", index.lastRunInfo()!!.failed)
        assertTrue(c.last, c.last.contains("backing off"))
    }

    @Test
    fun `a wall the refresh meets after a page arrived still backs the hub off and skips the playlist pass`() {
        config(ME.value, "UCa", "UCb")
        index.addVideos("UCa", listOf(video("UCa")), complete = true)
        index.addVideos("UCb", listOf(video("UCb")), complete = true)
        var lists = 0
        var reads = 0
        val c = HubCrawl(
            store, index, ME, crawlOnce = { false },
            dropSource = { index.dropSource(it) }, pacingMs = 0,
            listPlaylists = { lists++; listOf(PlaylistRef("PL${it.id}", "https://www.youtube.com/playlist?list=PL${it.id}", "Songs", null, 3)) },
            playlistVideos = { reads++; emptyList() },
            // Both are due and never refreshed, so config order holds: UCa's
            // page arrives and the wall is on UCb.
            refreshOnce = { s -> if (s.id == "UCb") throw ReCaptchaException("x", "u") else RefreshRun.Seen(0, false) }
        ) { clock }
        assertNotNull(c.runOnce())
        assertTrue(c.last, c.last.contains("refresh: 1 checked"))
        assertEquals(HubCrawl.PERIOD_MS, c.backoffMs)
        assertEquals("a bot wall is a bot wall, whatever came before it", 0, lists + reads)
        assertTrue("the red dot comes up", index.lastRunInfo()!!.failed)
    }

    @Test
    fun `the passes are paced from one another`() {
        config(ME.value, "UCa", "UCb")
        index.addVideos("UCb", listOf(video("UCb")), complete = true)
        var lastCrawl = 0L
        var firstRefresh = 0L
        val c = HubCrawl(
            store, index, ME, crawlOnce = { lastCrawl = System.nanoTime(); false },
            dropSource = { index.dropSource(it) }, pacingMs = 20,
            refreshOnce = { if (firstRefresh == 0L) firstRefresh = System.nanoTime(); RefreshRun.Seen(0, false) }
        ) { clock }
        c.runOnce()
        assertTrue("UCa was crawled and UCb refreshed", lastCrawl > 0 && firstRefresh > 0)
        assertTrue("four seconds in production; twenty milliseconds here", (firstRefresh - lastCrawl) / 1_000_000 >= 20)
    }
}
