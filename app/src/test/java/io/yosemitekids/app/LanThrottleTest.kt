package io.yosemitekids.app

import io.yosemitekids.app.data.LanServer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The per-address windows in front of the device's two unauthenticated
 * writes, `/sync-now` and `/pair-request`, built by the same factories the
 * routes use. Until they became [io.yosemitekids.app.data.RateWindow]s they
 * were two maps of last-seen times with no test at all.
 *
 * The routes ask `allows` and record only after a 200, so these cases drive
 * the windows the same way.
 */
class LanThrottleTest {

    private val T = 1_780_000_000_000L
    private val gap = LanServer.SYNC_NUDGE_MIN_GAP_MS

    @Test
    fun aCallerIsHeardOncePerTenSeconds() {
        val w = LanServer.syncNudgeWindow()
        w.record("10.0.0.5", T)
        assertFalse(w.allows("10.0.0.5", T + gap - 1))
        assertTrue(w.allows("10.0.0.5", T + gap))
    }

    @Test
    fun anotherAddressIsNotHeldUp() {
        val w = LanServer.syncNudgeWindow()
        w.record("10.0.0.5", T)
        assertTrue(w.allows("10.0.0.6", T + 1))
    }

    @Test
    fun aRefusedNudgeDoesNotRestartTheWait() {
        val w = LanServer.syncNudgeWindow()
        w.record("10.0.0.5", T)
        // Refused at T + 5 s; the route records nothing for a 429.
        assertFalse(w.allows("10.0.0.5", T + 5_000))
        assertTrue(w.allows("10.0.0.5", T + gap))
    }

    @Test
    fun pairRequestsAreOnePerAddressEveryThreeSeconds() {
        val w = LanServer.pairRequestWindow()
        val pairGap = LanServer.PAIR_REQUEST_MIN_GAP_MS
        assertTrue("a first request is never a 429", w.allows("10.0.0.5", T))
        w.record("10.0.0.5", T)
        assertFalse(w.allows("10.0.0.5", T + pairGap - 1))
        assertTrue(w.allows("10.0.0.5", T + pairGap))
    }

    @Test
    fun aFloodOfAddressesCannotGrowTheTable() {
        val w = LanServer.syncNudgeWindow()
        var last = false
        for (i in 0 until 300) {
            val caller = "10.0.${i / 256}.${i % 256}"
            last = w.allows(caller, T)
            if (last) w.record(caller, T)
            assertTrue(w.keyCount() <= LanServer.MAX_CALLERS)
        }
        assertTrue("the 300th caller is admitted", last)
    }
}
