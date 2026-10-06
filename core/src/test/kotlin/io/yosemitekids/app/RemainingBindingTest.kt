package io.yosemitekids.app

import io.yosemitekids.app.data.LimitKind
import io.yosemitekids.app.data.Remaining
import io.yosemitekids.app.data.bindingRemaining
import io.yosemitekids.app.data.interpolateRemaining
import io.yosemitekids.app.data.interpolateRemainingMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Which clock the pill names.
 *
 * The phone's pill, the television's rail card, the player's countdown and
 * the hub's `stop` for the browser all name the rule that will stop watching
 * first, and all of them ask [bindingRemaining]. These pin the choice, the
 * tie-break, and that ageing a read keeps the window's name with it.
 */
class RemainingBindingTest {

    private val minute = 60_000L

    private fun budget(min: Long) = Remaining(min * minute, LimitKind.BUDGET)
    private fun sitting(min: Long) = Remaining(min * minute, LimitKind.SITTING)
    private fun bedtime(min: Long) = Remaining(min * minute, LimitKind.WINDOW, "Bedtime")

    @Test
    fun `the smallest binds`() {
        assertEquals(sitting(15), bindingRemaining(listOf(budget(45), sitting(15))))
        assertNull(bindingRemaining(emptyList()))
    }

    @Test
    fun `a tie names the day`() {
        // A sitting and the day running out in one minute is the day running
        // out: "this sitting" would promise a break that never comes.
        assertEquals(LimitKind.BUDGET, bindingRemaining(listOf(sitting(10), budget(10)))?.kind)
        assertEquals(LimitKind.WINDOW, bindingRemaining(listOf(sitting(10), bedtime(10)))?.kind)
        assertEquals(LimitKind.BUDGET, bindingRemaining(listOf(bedtime(10), budget(10)))?.kind)
    }

    @Test
    fun `interpolation keeps the label and ages each clock on its own`() {
        // Fifteen minutes of browsing: bedtime closes on the wall clock, the
        // budget holds, so bedtime binds - and keeps its name.
        val idle = interpolateRemaining(listOf(bedtime(20), budget(30)), sinceMs = 15 * minute, playedMs = 0)
        assertEquals(bedtime(5), idle)
        // Fifteen minutes of playing with less budget: the budget binds.
        val playing = interpolateRemaining(listOf(bedtime(20), budget(18)), sinceMs = 15 * minute, playedMs = 15 * minute)
        assertEquals(budget(3), playing)
        assertNull(interpolateRemaining(emptyList(), sinceMs = 0))
    }

    /** interpolateRemainingMs as it was before it learned the clock's name. */
    private fun legacy(reads: List<Remaining>, sinceMs: Long, playedMs: Long): Long? {
        if (reads.isEmpty()) return null
        val since = sinceMs.coerceAtLeast(0L)
        val played = playedMs.coerceIn(0L, since)
        return reads.minOf { r -> (r.ms - if (r.kind.onWallClock) since else played).coerceAtLeast(0L) }
    }

    @Test
    fun `the old number is unchanged`() {
        // The fixtures TimeLeftInterpolationTest pins: the number is what it
        // always was, and the binding rule carries that same number.
        val fixtures = listOf(
            Triple(listOf(budget(20)), 10 * minute, 0L),
            Triple(listOf(budget(20)), 10 * minute, 3 * minute),
            Triple(listOf(budget(20)), 30 * minute, 25 * minute),
            Triple(listOf(Remaining(20 * minute, LimitKind.WINDOW)), 10 * minute, 10 * minute),
            Triple(listOf(budget(12), Remaining(13 * minute, LimitKind.WINDOW)), 5 * minute, 0L),
            Triple(listOf(budget(12), sitting(9)), 10 * minute, 10 * minute),
            Triple(listOf(budget(20)), -5 * minute, 0L),
            Triple(listOf(Remaining(0, LimitKind.PAUSED)), 60 * minute, 0L)
        )
        for ((reads, since, played) in fixtures) {
            assertEquals(legacy(reads, since, played), interpolateRemainingMs(reads, since, played))
            assertEquals(legacy(reads, since, played), interpolateRemaining(reads, since, played)?.ms)
        }
    }
}
