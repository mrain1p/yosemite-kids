package io.yosemitekids.app

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.ChannelIndex.IndexedVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * One search match for every face. The phone runs it over the index's files
 * (the instance search) and the hub over the rows its catalogue already let
 * through (the companion's) — the hub used to spell the rule itself, which
 * agreed with the phone's only until one of the two was edited.
 */
class IndexSearchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun row(id: String, title: String, channel: String, source: String) =
        IndexedVideo(id, title, channel, null, 600, source)

    private val a = listOf(
        row("mk000000001", "Mario Kart with dinosaurs", "Nintendo", "a"),
        row("ma000000001", "Mario", "Nintendo", "a"),
        row("vo000000001", "How volcanoes work", "SciShow Kids", "a")
    )
    private val b = listOf(
        row("mk000000002", "Kart racing for beginners", "Mario Fans", "b"),
        row("bl000000001", "Bluey: the beach", "Bluey", "b")
    )

    @Test
    fun `the stored search and the row search are one rule`() {
        val index = ChannelIndex(tmp.newFolder())
        index.addVideos("a", a, complete = true)
        index.addVideos("b", b, complete = true)
        for (q in listOf("mario kart", "KART", "bluey beach", "o", "nothing like this")) {
            assertEquals(
                q,
                ChannelIndex.search(q, index.loadSource("a") + index.loadSource("b")).map { it.videoId }.toSet(),
                index.search(q, setOf("a", "b")).map { it.videoId }.toSet()
            )
        }
        // The instance search still only reads the sources it is handed.
        assertTrue(index.search("bluey", setOf("a")).isEmpty())
    }

    @Test
    fun `every term in the title or the channel name, any case`() {
        val rows = a + b
        // One term in the title, one in the channel name, in capitals.
        assertEquals(listOf("mk000000001"), ChannelIndex.search("KART nintendo", rows).map { it.videoId })
        // A title of only "Mario" has no "kart" anywhere, so it is not a hit;
        // "Mario Fans" carries the other term in its channel name, so it is.
        assertEquals(
            listOf("mk000000001", "mk000000002"),
            ChannelIndex.search("mario kart", rows).map { it.videoId }
        )
        assertTrue(ChannelIndex.search("   ", rows).isEmpty())
        assertTrue(ChannelIndex.search("", rows).isEmpty())
    }
}
