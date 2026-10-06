package io.yosemitekids.app

import io.yosemitekids.app.data.ALL_DAYS
import io.yosemitekids.app.data.KidNotices
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.PAUSE_UNTIL_RESUMED
import io.yosemitekids.app.data.SessionGuard
import io.yosemitekids.app.data.TimeWindow
import io.yosemitekids.app.ui.KidWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a pushed config tells the kid. The cost of a false positive is a pill
 * every time a parent adds a channel, so silence is the default and only the
 * rules themselves — never the passes that lapse on their own — speak.
 */
class KidNoticesTest {

    private val now = 1_700_000_000_000L
    private val rules = Limits(sessionMinutes = 30, weekdaySessions = 3, breakMinutes = 30)

    private fun change(before: Limits, after: Limits, remaining: Int? = 45) =
        KidNotices.configChange(before, after, remaining, now)

    @Test
    fun `an unchanged config says nothing`() {
        assertNull(change(rules, rules))
        // The reconcile sweep re-pushes byte-identical configs; a family that
        // adds a channel must not set the TV talking.
        assertNull(change(Limits(), Limits()))
    }

    @Test
    fun `a rules edit names the minutes left, in KidWords`() {
        val after = rules.copy(sessionMinutes = 45)
        assertEquals(KidWords.rulesChanged(KidWords.timeLeft(45 * 60L)), change(rules, after))
        assertEquals("Your watching time changed — 45 min today ⏰", change(rules, after))
    }

    @Test
    fun `no minute budget means no invented number`() {
        val after = rules.copy(weekdaySessions = null)
        assertEquals(KidWords.rulesChanged(KidWords.timeLeft(45 * 60L)), change(rules, after))
        assertEquals(KidWords.rulesChanged(null), change(rules, after, remaining = null))
    }

    @Test
    fun `a bedtime edit counts as a rules change`() {
        val bedtime = TimeWindow("w1", "Bedtime", 19 * 60 + 30, 7 * 60, ALL_DAYS)
        val before = rules.copy(windows = listOf(bedtime))
        val after = rules.copy(windows = listOf(bedtime.copy(startMin = 20 * 60 + 30)))
        assertTrue(change(before, after)!!.startsWith("Your watching time changed"))
        // Removing the last window is a change too, in the other direction.
        assertTrue(change(before, rules)!!.startsWith("Your watching time changed"))
    }

    @Test
    fun `skip passes stay silent`() {
        val bedtime = TimeWindow("w1", "Bedtime", 19 * 60 + 30, 7 * 60, ALL_DAYS)
        val before = rules.copy(windows = listOf(bedtime))
        // "Skip tonight's bedtime" and "skip the next break" are reprieves the
        // kid meets on their own; announcing one invites the argument the
        // parent was avoiding.
        assertNull(change(before, before.copy(windows = listOf(bedtime.copy(passUntilMillis = now + 3_600_000)))))
        assertNull(change(before, before.copy(breakPassUntilMillis = now + 3_600_000)))
    }

    @Test
    fun `pausing and resuming both announce themselves`() {
        val paused = rules.copy(pausedUntilMillis = now + 3_600_000)
        assertEquals(KidWords.refusal("paused"), change(rules, paused))
        assertEquals(KidWords.backOn(KidWords.timeLeft(45 * 60L)), change(paused, rules))
    }

    @Test
    fun `an open-ended pause is announced with no day in it`() {
        // PAUSE_UNTIL_RESUMED ends when a grown-up says so. "For today" in the
        // pill would be the app promising a child something nothing knows.
        val open = rules.copy(pausedUntilMillis = PAUSE_UNTIL_RESUMED)
        val said = change(rules, open)!!
        assertEquals(KidWords.refusal("paused-open"), said)
        assertFalse(said.contains("today"))
        assertFalse(said.contains("tomorrow"))
        assertEquals("Watching is back on — 45 min today 🎉", change(open, rules))
    }

    @Test
    fun `a pause that changes kind is news, one that only moves is not`() {
        val timed = rules.copy(pausedUntilMillis = now + 3_600_000)
        val open = rules.copy(pausedUntilMillis = PAUSE_UNTIL_RESUMED)
        // What the child will be told on the next press changed, so say it.
        assertEquals(KidWords.refusal("paused-open"), change(timed, open))
        assertEquals(KidWords.refusal("paused"), change(open, timed))
        // Still a pause until tonight, ending at a different minute: nothing
        // the child will hear is different.
        assertNull(change(timed, rules.copy(pausedUntilMillis = now + 3 * 3_600_000)))
    }

    @Test
    fun `the pill says what the player will say`() {
        // One sentence per kind of pause, in one place. A third spelling here
        // is how the pill once said "a parent" while the player said "a
        // grown-up", about the same pause, to the same child.
        listOf(now + 3_600_000, PAUSE_UNTIL_RESUMED).forEach { until ->
            val p = rules.copy(pausedUntilMillis = until)
            assertEquals(SessionGuard.pausedMessage(p), change(rules, p))
        }
    }

    @Test
    fun `a pause that lapsed at midnight is not news`() {
        // Still on file until the parent's next edit; rediscovering it the
        // next morning must not read as a fresh timeout.
        val stale = rules.copy(pausedUntilMillis = now - 3_600_000)
        assertNull(change(rules, stale))
        assertNull(change(stale, rules))
    }

    @Test
    fun `a pause pushed alongside a rules edit reports the pause`() {
        val after = rules.copy(sessionMinutes = 45, pausedUntilMillis = now + 3_600_000)
        assertEquals(KidWords.refusal("paused"), change(rules, after))
    }

    @Test
    fun `grants read as a gift, and one minute is singular`() {
        assertEquals("You got 15 more minutes! 🎉", KidNotices.grant(15))
        assertEquals("You got 1 more minute! 🎉", KidNotices.grant(1))
        assertEquals("Your watching time changed — 1 min today ⏰",
            change(rules, rules.copy(sessionMinutes = 45), remaining = 1))
    }
}
