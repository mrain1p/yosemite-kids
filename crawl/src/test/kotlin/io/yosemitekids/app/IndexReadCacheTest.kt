package io.yosemitekids.app

import io.yosemitekids.app.data.ChannelIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The hub's index is read far more often than it changes.
 *
 * `HubPolicy.catalogueFor` read every file of a kid's catalogue on every
 * request, and `HubPolicy.locate` walked them again on every 2 MB chunk a
 * browser fetched, parsing each in full each time. `ChannelIndex.loadSource`
 * now keeps a parse until its file changes, and these are the properties
 * `HubStoreCacheTest` pins for the config, held here for the index: it must
 * not go stale after a write through any instance, after a second write the
 * stamp cannot see, or after a file replaced underneath - and it must actually
 * be a cache, which only `assertSame` says honestly. Plus the three that are
 * the index's own: a torn file is never remembered, a device does not keep
 * parses, and the memory kept is bounded.
 */
class IndexReadCacheTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun video(id: String, views: Long? = null) = ChannelIndex.IndexedVideo(
        videoId = id, title = "Video $id", channelName = "Test",
        thumbnailUrl = null, durationSeconds = 60, sourceId = "UC1", viewCount = views
    )

    @Test
    fun `reading twice parses once`() {
        val index = ChannelIndex(tmp.newFolder("index"))
        index.addVideos("UC1", listOf(video("v1")), complete = true)
        assertSame("the second read must not parse the file again", index.loadSource("UC1"), index.loadSource("UC1"))
    }

    @Test
    fun `a write through any instance is seen by the next read`() {
        val dir = tmp.newFolder("index")
        val a = ChannelIndex(dir)
        val b = ChannelIndex(dir)
        a.addVideos("UC1", listOf(video("v1")), complete = true)
        val first = a.loadSource("UC1")
        // A LAN request or the crawl builds its own instance; the memo is
        // the process's, so the reader's instance must see it.
        b.addVideos("UC1", listOf(video("v2")))
        val second = a.loadSource("UC1")
        assertNotSame(first, second)
        assertEquals(listOf("v2", "v1"), second.map { it.videoId })
    }

    /**
     * The one thing the (mtime, length) stamp cannot do for itself: two
     * writes of one length inside one mtime tick. A view count moving from 10
     * to 11 is exactly that, and the crawl rewrites a page's counts on every
     * pass. Every write clears its entry, which is what this fails without.
     */
    @Test
    fun `a second write inside one mtime tick is still seen`() {
        val dir = tmp.newFolder("index")
        val index = ChannelIndex(dir)
        val file = File(dir, "UC1.json")
        index.addVideos("UC1", listOf(video("v1", views = 10)), complete = true)
        assertEquals(10L, index.loadSource("UC1").single().viewCount)
        val stamp = file.lastModified()
        val length = file.length()

        index.addVideos("UC1", listOf(video("v1", views = 11)))
        file.setLastModified(stamp)
        assertEquals("the stamp cannot tell these apart", length, file.length())

        assertEquals(11L, index.loadSource("UC1").single().viewCount)
    }

    @Test
    fun `a file replaced underneath is seen by the next read`() {
        val dir = tmp.newFolder("index")
        val index = ChannelIndex(dir)
        index.addVideos("UC1", listOf(video("v1")), complete = true)
        assertEquals(listOf("v1"), index.loadSource("UC1").map { it.videoId })

        // A restore or a volume rolled back: nothing went through a write
        // here, so only the file's own stamp says so.
        val file = File(dir, "UC1.json")
        file.writeText("""[{"id":"v9","t":"A longer title than before","c":"Test","d":60}]""")
        file.setLastModified(file.lastModified() + 5_000L)

        assertEquals(listOf("v9"), index.loadSource("UC1").map { it.videoId })
    }

    @Test
    fun `a torn file reads as empty and is never remembered`() {
        val dir = tmp.newFolder("index")
        val index = ChannelIndex(dir)
        val file = File(dir, "UC1.json")
        index.addVideos("UC1", listOf(video("v1")), complete = true)
        index.loadSource("UC1")

        file.writeText("""[{"id":"v1","t":"Vid""")
        file.setLastModified(file.lastModified() + 5_000L)
        assertTrue("a torn file is an empty channel to a reader", index.loadSource("UC1").isEmpty())

        // Good bytes again, at a new stamp: had the empty answer been kept,
        // this would still read as nothing until the next write.
        file.writeText("""[{"id":"v1","t":"Video v1","c":"Test","d":60}]""")
        file.setLastModified(file.lastModified() + 10_000L)
        assertEquals(listOf("v1"), index.loadSource("UC1").map { it.videoId })
    }

    @Test
    fun `a device index parses every time`() {
        val dir = tmp.newFolder("index")
        val index = ChannelIndex(dir, memoise = false)
        index.addVideos("UC1", listOf(video("v1")), complete = true)
        val first = index.loadSource("UC1")
        val second = index.loadSource("UC1")
        assertNotSame("a device keeps nothing between reads", first, second)
        assertEquals(first, second)
    }

    @Test
    fun `the memory it keeps is bounded`() {
        val dir = tmp.newFolder("index")
        val index = ChannelIndex(dir)
        index.addVideos("UC1", listOf(video("a1"), video("a2")), complete = true)
        index.addVideos("UC2", listOf(video("b1"), video("b2")), complete = true)
        val was = ChannelIndex.memoRows
        ChannelIndex.memoRows = 3
        try {
            val one = index.loadSource("UC1")
            val two = index.loadSource("UC2")
            // Four rows against a cap of three: the least recently read goes.
            assertSame("the newest parse is kept", two, index.loadSource("UC2"))
            assertNotSame("the oldest was let go and is parsed again", one, index.loadSource("UC1"))
        } finally {
            ChannelIndex.memoRows = was
        }
    }

    @Test
    fun `dropping a source forgets its parse`() {
        val index = ChannelIndex(tmp.newFolder("index"))
        index.addVideos("UC1", listOf(video("v1")), complete = true)
        assertEquals(1, index.loadSource("UC1").size)
        index.dropSource("UC1")
        assertTrue(index.loadSource("UC1").isEmpty())
    }
}
