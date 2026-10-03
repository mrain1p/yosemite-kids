package io.yosemitekids.app

import io.yosemitekids.app.data.KidHome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What autoplays after a video, on its channel: the rule the phone's player
 * and the hub's answer to a finished video both call, so "what plays next"
 * is decided once. Rows here are plain urls; the phone passes its cached
 * Videos and the hub its index rows, each with its own url getter.
 */
class ChannelAfterTest {

    private val a = "https://www.youtube.com/watch?v=aaaaaaaaaaa"
    private val b = "https://www.youtube.com/watch?v=bbbbbbbbbbb"
    private val c = "https://www.youtube.com/watch?v=ccccccccccc"
    private val d = "https://www.youtube.com/watch?v=ddddddddddd"
    private val channel = listOf(a, b, c, d)

    private fun after(rows: List<String>, current: String, keep: (String) -> Boolean = { true }) =
        KidHome.channelAfter(rows, current, { it }, keep)

    @Test
    fun theNextIsTheRowAfterThisOneWrappingToTheTop() {
        // The channel's own order (newest first) from after this one, and
        // round to the top, so the newest are not lost behind the oldest.
        assertEquals(listOf(c, d, a), after(channel, b))
        assertEquals(listOf(a, b, c), after(channel, d))
    }

    @Test
    fun theCurrentAndWhateverTheCallerRefusesNeverComeNext() {
        // The caller says what it will not play next - queued, finished, a
        // row the kid's filter hides - and the order is kept around the gap.
        val next = after(channel, b) { it != c }
        assertEquals(listOf(d, a), next)
        assertFalse("the video that just ended is never next", b in next)
        assertFalse(b in after(channel + b, b))
    }

    @Test
    fun aVideoNoLongerOnTheChannelStartsFromTheTop() {
        val gone = "https://www.youtube.com/watch?v=xxxxxxxxxxx"
        assertEquals(channel, after(channel, gone))
        // The phone passes "" for a player with no page yet: nothing matches,
        // and the whole channel is the candidate list, as it was.
        assertEquals(channel, after(channel, ""))
        assertTrue(after(emptyList(), b).isEmpty())
    }
}
