package io.yosemitekids.app

import io.yosemitekids.app.data.LimitKind
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.ScreenTime
import io.yosemitekids.app.data.ScreenTime.Kind
import io.yosemitekids.app.data.ScreenTime.SittingState
import io.yosemitekids.app.data.ScreenTime.Week
import io.yosemitekids.app.data.TimeWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one screen-time engine, driven through the sequences that used to need
 * an emulator.
 *
 * Each of these was a branch inside `SessionGuard`, reachable only by a
 * television playing for half an hour while a parent changed a rule, and so
 * proved by nobody. They are the same branches the hub now runs for a
 * browser — which is the point of having one engine — so a sequence that
 * holds here holds on every face.
 */
class ScreenTimeTest {

    private val min = 60_000L
    private val now = 1_788_771_600_000L

    /** Monday 10:00 — nowhere near any window below. */
    private val morning = Week(2, 10 * 60)

    private val bedtime = TimeWindow(id = "b", label = "Bedtime", startMin = 19 * 60 + 30, endMin = 7 * 60)
    private val homework = TimeWindow(id = "h", label = "Homework", startMin = 19 * 60, endMin = 20 * 60)

    private fun decide(
        l: Limits,
        s: SittingState = SittingState(),
        spent: Long = 0L,
        bonus: Long = 0L,
        pass: Long = 0L,
        at: Long = now,
        week: Week? = morning,
        listening: Boolean = false,
        multiplier: Int = 100
    ) = ScreenTime.decide(l, s, spent, bonus, pass, at, week, listening, multiplier)

    private fun remaining(
        l: Limits,
        s: SittingState = SittingState(),
        spent: Long = 0L,
        pass: Long = 0L,
        week: Week? = morning,
        multiplier: Int = 100
    ) = ScreenTime.remaining(l, s, spent, 0L, pass, now, week, false, multiplier)

    // --- the sequences the task named -------------------------------------

    @Test
    fun `a lock armed then the break rule turned off is lifted at the next attempt`() {
        // The parent switched the break off to end a lockout: that means now,
        // not at midnight, and the sitting goes with it.
        val l = Limits(sessionMinutes = 30, breakMinutes = null)
        val d = decide(l, SittingState(sittingMs = 30 * min, lastWatchAt = now - 5_000, lockUntil = now + 10 * min))
        assertEquals(Kind.OK, d.kind)
        assertEquals(0L, d.state.lockUntil)
        assertEquals(0L, d.state.sittingMs)
        assertTrue(remaining(l, d.state).none { it.kind == LimitKind.SITTING })
    }

    @Test
    fun `the break rule coming back does not spring an instant lock`() {
        val off = Limits(sessionMinutes = 30, breakMinutes = null)
        val settled = decide(off, SittingState(sittingMs = 30 * min, lockUntil = now + 10 * min)).state
        val back = ScreenTime.afterTick(Limits(sessionMinutes = 30, breakMinutes = 15), settled, 5_000, now)
        assertFalse(back.armed)
        assertEquals(5_000L, back.state.sittingMs)

        // And while the rule is off the sitting never accumulates towards one.
        var s = settled
        repeat(10) { i ->
            s = ScreenTime.afterTick(off, s, 5_000, now + i * 5_000L).state
            assertEquals(5_000L, s.sittingMs)
        }
    }

    @Test
    fun `a grant mid-break lifts the lock and starts a fresh sitting`() {
        val l = Limits(sessionMinutes = 30, breakMinutes = 15)
        val lifted = ScreenTime.afterGrant(SittingState(sittingMs = 30 * min, lastWatchAt = now, lockUntil = now + 10 * min))
        assertEquals(0L, lifted.lockUntil)
        assertEquals(0L, lifted.sittingMs)
        assertEquals(Kind.OK, decide(l, lifted).kind)
    }

    @Test
    fun `a window opening mid-sitting stops before the cap, and spends nothing`() {
        val l = Limits(
            sessionMinutes = 30, breakMinutes = 15, windows = listOf(bedtime),
            breakPassUntilMillis = now + 6 * 60 * min
        )
        val s = SittingState(sittingMs = 20 * min, lastWatchAt = now - 5_000)
        assertEquals(Kind.OK, decide(l, s, week = Week(2, 19 * 60 + 29)).kind)
        val d = decide(l, s, week = Week(2, 19 * 60 + 30))
        assertEquals(Kind.WINDOW, d.kind)
        assertEquals("Bedtime", d.window?.label)
        assertEquals("19:30 to 07:00 is the wait", now + 690 * min, d.reopensAt)
        assertEquals("the pass the parent meant for a break is unspent", s, d.state)
    }

    @Test
    fun `a skipped occurrence waives that window only`() {
        val skipped = bedtime.copy(passUntilMillis = now + 60 * min)
        val both = Limits(windows = listOf(skipped, homework))
        val d = decide(both, week = Week(2, 19 * 60 + 45))
        assertEquals(Kind.WINDOW, d.kind)
        assertEquals("Homework", d.window?.label)
        assertEquals(Kind.OK, decide(Limits(windows = listOf(skipped)), week = Week(2, 19 * 60 + 45)).kind)
        val later = decide(Limits(windows = listOf(skipped)), at = now + 60 * min, week = Week(2, 20 * 60 + 45))
        assertEquals(Kind.WINDOW, later.kind)
        assertEquals("Bedtime", later.window?.label)
    }

    @Test
    fun `a grant's pass waives every window for its minutes`() {
        val l = Limits(windows = listOf(bedtime, homework))
        val inBed = Week(2, 20 * 60)
        assertEquals(Kind.OK, decide(l, pass = now + 15 * min, week = inBed).kind)
        val window = remaining(l, pass = now + 15 * min, week = inBed).single { it.kind == LimitKind.WINDOW }
        assertEquals(15 * min, window.ms)
        assertEquals(Kind.WINDOW, decide(l, pass = 0L, week = inBed).kind)
    }

    @Test
    fun `a sitting resets after a gap of the break length, and not a minute sooner`() {
        val l = Limits(sessionMinutes = 30, breakMinutes = 15)
        assertEquals(0L, ScreenTime.settle(l, SittingState(sittingMs = 25 * min, lastWatchAt = now - 15 * min), now).sittingMs)
        assertEquals(25 * min, ScreenTime.settle(l, SittingState(sittingMs = 25 * min, lastWatchAt = now - 14 * min), now).sittingMs)
    }

    @Test
    fun `the cap arms a break of the configured length`() {
        val l = Limits(sessionMinutes = 30, breakMinutes = 15)
        val t = ScreenTime.afterTick(l, SittingState(sittingMs = 29 * min + 55_000, lastWatchAt = now - 5_000), 5_000, now)
        assertTrue(t.armed)
        assertEquals(now + 15 * min, t.state.lockUntil)
        val d = decide(l, t.state, at = now + min)
        assertEquals(Kind.BREAK, d.kind)
        assertEquals(now + 15 * min, d.reopensAt)
    }

    @Test
    fun `an unspent break pass waives the cap once`() {
        val pass = now + 6 * 60 * min
        val l = Limits(sessionMinutes = 30, breakMinutes = 15, breakPassUntilMillis = pass)
        val first = ScreenTime.afterTick(l, SittingState(sittingMs = 29 * min + 55_000, lastWatchAt = now - 5_000), 5_000, now)
        assertFalse(first.armed)
        assertEquals(0L, first.state.sittingMs)
        assertEquals(pass, first.state.breakPassSpentAt)

        val again = ScreenTime.afterTick(
            l, first.state.copy(sittingMs = 29 * min + 55_000, lastWatchAt = now + 30 * min), 5_000, now + 30 * min + 5_000
        )
        assertTrue("one pass, one break", again.armed)
    }

    @Test
    fun `a break pass lifts a break already running`() {
        val pass = now + 6 * 60 * min
        val l = Limits(sessionMinutes = 30, breakMinutes = 15, breakPassUntilMillis = pass)
        val d = decide(l, SittingState(sittingMs = 30 * min, lastWatchAt = now - 5 * min, lockUntil = now + 10 * min))
        assertEquals(Kind.OK, d.kind)
        assertEquals(0L, d.state.lockUntil)
        assertEquals(pass, d.state.breakPassSpentAt)
    }

    @Test
    fun `a pause is first and spends nothing`() {
        val l = Limits(
            sessionMinutes = 30, breakMinutes = 15,
            pausedUntilMillis = now + 60 * min, breakPassUntilMillis = now + 6 * 60 * min
        )
        val s = SittingState(sittingMs = 30 * min, lastWatchAt = now - 5 * min, lockUntil = now + 10 * min)
        val d = decide(l, s)
        assertEquals(Kind.PAUSED, d.kind)
        assertEquals(s, d.state)
        assertEquals(listOf(LimitKind.PAUSED), remaining(l, s).map { it.kind })
    }

    @Test
    fun `a break comes before out-of-time, and out-of-time after the break is served`() {
        val l = Limits(sessionMinutes = 30, weekdaySessions = 2, weekendSessions = 2, breakMinutes = 15)
        val s = SittingState(sittingMs = 30 * min, lastWatchAt = now - 5 * min, lockUntil = now + 10 * min)
        assertEquals(Kind.BREAK, decide(l, s, spent = 60 * min).kind)
        assertEquals(Kind.OUT_OF_TIME, decide(l, s, spent = 60 * min, at = now + 10 * min + 1).kind)
    }

    @Test
    fun `a FREE source is never out of time but still breaks and windows`() {
        val l = Limits(
            sessionMinutes = 30, weekdaySessions = 2, weekendSessions = 2, breakMinutes = 15,
            windows = listOf(bedtime)
        )
        assertEquals(Kind.OK, decide(l, spent = 90 * min, multiplier = 0).kind)
        assertEquals(Kind.WINDOW, decide(l, spent = 0L, week = Week(2, 20 * 60), multiplier = 0).kind)
        val armed = SittingState(sittingMs = 30 * min, lastWatchAt = now - 5_000, lockUntil = now + 10 * min)
        assertEquals(Kind.BREAK, decide(l, armed, multiplier = 0).kind)
        val kinds = remaining(l, multiplier = 0).map { it.kind }
        assertFalse(LimitKind.BUDGET in kinds)
        assertFalse(LimitKind.SITTING in kinds)
    }

    @Test
    fun `no calendar refuses a rule that needs one, and decides a sitting anyway`() {
        assertEquals(Kind.NEEDS_HOME_ZONE, decide(Limits(windows = listOf(bedtime)), week = null).kind)
        val budgetNoDay = decide(Limits(sessionMinutes = 30, weekdaySessions = 2, weekendSessions = 2), week = null)
        assertEquals(Kind.NEEDS_HOME_ZONE, budgetNoDay.kind)
        assertNull("no day, so no day's arithmetic", budgetNoDay.today)

        val armed = SittingState(sittingMs = 30 * min, lastWatchAt = now - 5_000, lockUntil = now + 10 * min)
        assertEquals(Kind.BREAK, decide(Limits(sessionMinutes = 30, breakMinutes = 15), armed, week = null).kind)
        assertEquals(Kind.OK, decide(Limits(), week = null).kind)
    }

    // --- the three lenient corrections ------------------------------------

    @Test
    fun `a break served is a fresh sitting, even when the break was lengthened`() {
        val s = ScreenTime.settle(
            Limits(sessionMinutes = 30, breakMinutes = 20),
            SittingState(sittingMs = 30 * min, lastWatchAt = now - 14 * min, lockUntil = now - 1),
            now
        )
        assertEquals(0L, s.sittingMs)
        assertEquals(0L, s.lockUntil)
    }

    @Test
    fun `a break shortened mid-break ends at the new length`() {
        val s = SittingState(sittingMs = 30 * min, lastWatchAt = now - 10 * min, lockUntil = now + 5 * min)
        assertEquals(Kind.OK, decide(Limits(sessionMinutes = 30, breakMinutes = 10), s).kind)
        assertEquals(Kind.BREAK, decide(Limits(sessionMinutes = 30, breakMinutes = 15), s).kind)
    }

    @Test
    fun `beats during a break are not a sitting`() {
        val l = Limits(sessionMinutes = 30, breakMinutes = 15)
        val s = SittingState(sittingMs = 30 * min, lastWatchAt = now - min, lockUntil = now + 14 * min)
        val t = ScreenTime.afterTick(l, s, 20_000, now)
        assertFalse(t.armed)
        assertEquals(s.sittingMs, t.state.sittingMs)
        assertEquals(s.lastWatchAt, t.state.lastWatchAt)
    }

    // --- what the chrome counts down --------------------------------------

    @Test
    fun `remaining - a pass hides the sitting clock, a gap restores it, a window counts on the wall clock`() {
        val withPass = Limits(sessionMinutes = 30, breakMinutes = 15, breakPassUntilMillis = now + 60 * min)
        assertTrue(remaining(withPass, SittingState(sittingMs = 10 * min, lastWatchAt = now)).none { it.kind == LimitKind.SITTING })

        val plain = Limits(sessionMinutes = 30, breakMinutes = 15)
        val rested = remaining(plain, SittingState(sittingMs = 20 * min, lastWatchAt = now - 15 * min))
        assertEquals(30 * min, rested.single { it.kind == LimitKind.SITTING }.ms)

        val soon = remaining(Limits(windows = listOf(bedtime)), week = Week(2, 19 * 60 + 20))
        assertEquals(10 * min, soon.single { it.kind == LimitKind.WINDOW }.ms)
    }

    @Test
    fun `the window candidate carries its name, before it starts and while a grant holds it open`() {
        // Monday 19:10: bedtime is twenty minutes off, and the pill says whose.
        val soon = remaining(Limits(windows = listOf(bedtime)), week = Week(2, 19 * 60 + 10))
        assertEquals(io.yosemitekids.app.data.Remaining(20 * min, LimitKind.WINDOW, "Bedtime"), soon.single())
        // Inside it with a grant's pass: still bedtime's clock, by name.
        val inBed = remaining(Limits(windows = listOf(bedtime)), pass = now + 15 * min, week = Week(2, 20 * 60))
        assertEquals("Bedtime", inBed.single { it.kind == LimitKind.WINDOW }.label)
        // The other rules carry no name.
        assertTrue(remaining(Limits(sessionMinutes = 30, breakMinutes = 15)).all { it.label == null })
    }

    @Test
    fun `liveWindows - listening lets an allow-listening window through, and a passed window is gone`() {
        val story = bedtime.copy(allowListening = true)
        val l = Limits(windows = listOf(story))
        assertTrue(ScreenTime.liveWindows(l, now, listening = true).isEmpty())
        assertEquals(listOf(story), ScreenTime.liveWindows(l, now, listening = false))
        val skipped = Limits(windows = listOf(bedtime.copy(passUntilMillis = now + 1)))
        assertTrue(ScreenTime.liveWindows(skipped, now, listening = false).isEmpty())
    }

    @Test
    fun `the day's length comes from the week given, never a clock`() {
        val l = Limits(sessionMinutes = 30, weekdaySessions = 2, weekendSessions = 3)
        val weekday = decide(l, bonus = 15 * min, week = Week(2, 600)).today!!
        assertEquals(60 * min, weekday.baseMs)
        assertEquals(15 * min, weekday.bonusMs)
        assertEquals(90 * min, decide(l, week = Week(7, 600)).today!!.baseMs)
    }
}
