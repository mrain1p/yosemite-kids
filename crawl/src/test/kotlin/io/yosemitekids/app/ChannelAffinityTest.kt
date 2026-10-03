package io.yosemitekids.app

import io.yosemitekids.app.data.KidHome
import io.yosemitekids.app.data.KidHome.WatchPoint
import io.yosemitekids.app.data.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which channels a kid lives in, from the one thing every face has: their
 * watch history. Search ranks by it and suggestions weigh by it, on the
 * phone and in the browser alike — the phone's search used to weigh by tile
 * opens, which the hub cannot know, so one query ranked two ways.
 */
class ChannelAffinityTest {

    private fun v(id: String, channel: String) = Video(Video.watchUrl(id), "Video $id", channel, null, 600)
    private fun at(t: Long) = WatchPoint(fraction = 0.5f, lastWatchedAt = t, isFinished = false)

    private val u1 = v("u1000000000", "A")
    private val u2 = v("u2000000000", "A")
    private val u3 = v("u3000000000", "B")

    @Test
    fun `affinity counts watched videos per channel, joined by url`() {
        val watched = mapOf(u1.url to at(5), u2.url to at(6), u3.url to at(7))
        assertEquals(mapOf("A" to 2, "B" to 1), KidHome.channelAffinity(watched, listOf(u1, u2, u3)))
    }

    @Test
    fun `a watch the face holds no row for counts for nothing`() {
        val u9 = v("u9000000000", "Z")
        val watched = mapOf(u1.url to at(5), u9.url to at(9))
        assertEquals(mapOf("A" to 1), KidHome.channelAffinity(watched, listOf(u1, u2, u3)))
    }

    @Test
    fun `an entry with no timestamp is not a watch, and a row known twice counts once`() {
        val watched = mapOf(u1.url to at(0), u3.url to at(7))
        // u3 sits on two sources' caches; the first match wins and it is one watch.
        assertEquals(mapOf("B" to 1), KidHome.channelAffinity(watched, listOf(u1, u3, u3.copy(channelName = "B again"))))
        assertTrue(KidHome.channelAffinity(emptyMap(), listOf(u1)).isEmpty())
    }
}
