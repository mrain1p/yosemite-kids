package io.yosemitekids.app

import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.VideoCache
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * How a fresh page 1 lands in a channel's cache.
 *
 * Both warms used to write page 1 over the file, so a channel a kid had
 * scrolled four hundred videos into went back to thirty at the next refresh,
 * and every shelf drawn from the caches - Surprise, suggestions, Keep
 * watching - shrank under the child. The merge is now the only way page 1 is
 * written; these pin what it keeps and what it lets go.
 */
class VideoCacheMergeTest {

    private fun video(id: String, title: String = "Video $id", views: Long? = null) = Video(
        url = "https://www.youtube.com/watch?v=$id",
        title = title,
        channelName = "A channel",
        thumbnailUrl = null,
        durationSeconds = 300,
        viewCount = views
    )

    private fun videos(prefix: String, count: Int) = (0 until count).map { video("$prefix$it") }

    private fun ids(list: List<Video>) = list.map { it.url.substringAfter("v=") }

    @Test
    fun `a warm after browsing never shrinks the cache`() {
        val existing = videos("e", 400)
        val merged = VideoCache.mergePage1(existing.take(30), existing)
        assertEquals(ids(existing), ids(merged))
    }

    @Test
    fun `new uploads go on top and the tail is kept`() {
        val existing = videos("e", 100)
        val page = listOf(video("n1"), video("n2")) + existing.take(28)
        val merged = VideoCache.mergePage1(page, existing)
        assertEquals(existing.size + 2, merged.size)
        assertEquals(listOf("n1", "n2") + ids(existing), ids(merged))
    }

    @Test
    fun `the cache never holds more than 500`() {
        val existing = videos("e", 500)
        val page = videos("n", 5) + existing.take(25)
        val merged = VideoCache.mergePage1(page, existing)
        assertEquals(500, merged.size)
        assertEquals(ids(videos("n", 5)) + ids(existing.take(495)), ids(merged))
    }

    @Test
    fun `a video the channel pulled inside page one leaves`() {
        val existing = ('a'..'z').map { video(it.toString()) }
        val page = listOf("a", "c", "d", "e").map { video(it) }
        val merged = VideoCache.mergePage1(page, existing)
        assertEquals(listOf("a", "c", "d", "e") + ('f'..'z').map { it.toString() }, ids(merged))
    }

    @Test
    fun `a reshuffle prunes nothing`() {
        // Page 1's last row sits at index 40 of the cache with far more than
        // five of the rows above it missing from the page: a reorder, not a
        // removal, and nothing a kid browsed may go.
        val existing = videos("e", 60)
        val page = existing.take(10) + existing[40]
        val merged = VideoCache.mergePage1(page, existing)
        assertEquals(existing.size, merged.size)
        assertEquals(ids(existing).toSet(), ids(merged).toSet())
        assertEquals(ids(page), ids(merged.take(page.size)))
    }

    @Test
    fun `no overlap keeps everything below the new page`() {
        val existing = videos("e", 50)
        val page = videos("n", 30)
        assertEquals(ids(page) + ids(existing), ids(VideoCache.mergePage1(page, existing)))
    }

    @Test
    fun `an empty page changes nothing`() {
        val existing = videos("e", 50)
        assertEquals(existing, VideoCache.mergePage1(emptyList(), existing))
    }

    @Test
    fun `the fresh copy of a row wins`() {
        val existing = listOf(video("a", title = "Old title", views = 10), video("b"))
        val page = listOf(video("a", title = "New title", views = 99))
        val merged = VideoCache.mergePage1(page, existing)
        assertEquals("New title", merged.first().title)
        assertEquals(99L, merged.first().viewCount)
        assertEquals(listOf("a", "b"), ids(merged))
    }
}
