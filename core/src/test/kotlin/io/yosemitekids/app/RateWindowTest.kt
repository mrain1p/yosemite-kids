package io.yosemitekids.app

import io.yosemitekids.app.data.RateWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one window every door counts attempts with (guard 109): enrolment, the
 * kid's claim, posters per browser, the admin sign-in, and a device's pairing
 * and sync nudge. The first four cases are HubRate's, which this replaced;
 * the rest are the options HubRate never had - escalation, for the sign-in,
 * and keys, for the per-caller doors.
 */
class RateWindowTest {

    private val T = 1_780_000_000_000L

    @Test
    fun aWindowAllowsMaxThenRefuses() {
        val r = RateWindow(max = 3, windowMs = 1000)
        repeat(3) { assertTrue("attempt $it", r.allow(T)) }
        assertFalse(r.allow(T))
    }

    @Test
    fun aSlotFreesWhenTheOldestAgesOut() {
        val r = RateWindow(max = 2, windowMs = 1000)
        assertTrue(r.allow(T))
        assertTrue(r.allow(T + 500))
        assertFalse(r.allow(T + 600))
        // The first attempt has aged out; the second has not.
        assertTrue(r.allow(T + 1000))
        assertFalse(r.allow(T + 1000))
    }

    @Test
    fun aRefusalNamesARealWait() {
        val r = RateWindow(max = 1, windowMs = 60_000)
        assertTrue(r.allow(T))
        assertFalse(r.allow(T + 1000))
        // Never zero while the door is shut: a caller told to come back in
        // no time at all comes back immediately and is refused again.
        assertEquals(59L, r.retryAfterSeconds(T + 1000))
        assertTrue(r.retryAfterSeconds(T + 59_999) >= 1)
        assertEquals("nothing to wait for once it has slid", 0L, r.retryAfterSeconds(T + 60_000))
    }

    @Test
    fun aRefusedAttemptDoesNotLengthenTheWait() {
        // A window with no escalation guards routes a legitimate caller uses,
        // and a caller hammering it must not push a real attempt further away.
        val r = RateWindow(max = 1, windowMs = 10_000)
        assertTrue(r.allow(T))
        repeat(50) { assertFalse(r.allow(T + 1)) }
        assertTrue(r.allow(T + 10_000))
    }

    @Test
    fun escalationDoublesEachFillUpToTheCap() {
        val base = 15 * 60 * 1000L
        val r = RateWindow(10, base, maxWindowMs = 6 * 60 * 60 * 1000L)
        var t = T
        for (expected in listOf(900L, 1800L, 3600L, 7200L, 14400L, 21600L, 21600L)) {
            repeat(10) { r.record(t) }
            assertFalse(r.allows(t))
            assertEquals(expected, r.retryAfterSeconds(t))
            t += expected * 1000
            assertTrue("open again after $expected s", r.allows(t))
        }
    }

    @Test
    fun recordingOnAFullWindowDoesNotDeepenIt() {
        val base = 15 * 60 * 1000L
        val r = RateWindow(10, base, maxWindowMs = 6 * 60 * 60 * 1000L)
        repeat(10) { r.record(T) }
        val wait = r.retryAfterSeconds(T)
        repeat(50) { r.record(T + 1) }
        assertEquals(wait, r.retryAfterSeconds(T))
        // The next fill escalates once, not fifty times.
        val t = T + wait * 1000
        repeat(10) { r.record(t) }
        assertEquals(wait * 2, r.retryAfterSeconds(t))
    }

    @Test
    fun resetForgetsTheHitsAndTheEscalation() {
        val base = 15 * 60 * 1000L
        val r = RateWindow(10, base, maxWindowMs = 6 * 60 * 60 * 1000L)
        repeat(10) { r.record(T) }
        repeat(10) { r.record(T + base) }
        assertEquals(1800L, r.retryAfterSeconds(T + base))
        r.reset()
        assertTrue(r.allows(T + base))
        repeat(10) { r.record(T + base) }
        assertEquals(900L, r.retryAfterSeconds(T + base))
    }

    @Test
    fun allowsOnlyLooksAndNeverCounts() {
        val r = RateWindow(max = 1, windowMs = 60_000)
        repeat(100) { assertTrue(r.allows(T)) }
        assertTrue(r.allow(T))
    }

    @Test
    fun keysAreCountedApart() {
        val r = RateWindow(1, 10_000, maxKeys = 4)
        r.record("a", T)
        assertFalse(r.allows("a", T + 1))
        assertTrue(r.allows("b", T + 1))
    }

    @Test
    fun theKeyTableIsBounded() {
        val r = RateWindow(1, 10_000, maxKeys = 4)
        listOf("a", "b", "c", "d").forEach { r.record(it, T) }
        // Every key is busy: a fifth is still admitted, and the table stays bounded.
        assertTrue(r.allow("e", T + 1))
        assertTrue(r.keyCount() <= 4)

        // When some keys have aged out, only those are dropped.
        val s = RateWindow(1, 10_000, maxKeys = 4)
        s.record("old1", T)
        s.record("old2", T)
        s.record("live1", T + 9_000)
        s.record("live2", T + 9_000)
        assertTrue(s.allow("new", T + 10_000))
        assertEquals(3, s.keyCount())
        assertFalse("a live key keeps its wait", s.allows("live1", T + 10_000))
    }
}
