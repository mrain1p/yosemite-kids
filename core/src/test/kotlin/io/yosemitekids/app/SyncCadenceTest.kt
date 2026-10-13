package io.yosemitekids.app

import io.yosemitekids.app.data.SyncCadence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sync timetable, pinned where every face reads it.
 *
 * The hub's crawl and master tick and the device's two workers all read
 * [SyncCadence.BACKSTOP_MS] (guard 106 holds them to it, `HubCadenceTest`
 * checks the hub's aliases), so this is the one place the number itself is
 * asserted.
 */
class SyncCadenceTest {

    @Test
    fun theBackstopIsWorkManagersFloor() {
        // PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS, written as a
        // literal because :core cannot see androidx. A smaller number would be
        // clamped up on a device and honoured by the hub, which would then
        // crawl faster than any phone; a larger one is staleness nobody chose.
        assertEquals(900_000L, SyncCadence.BACKSTOP_MS)
    }

    @Test
    fun theInAppSweepIsTighterThanTheBackstop() {
        assertEquals(5 * 60_000L, SyncCadence.IN_APP_MS)
        assertTrue(
            "a screen that is up must hear an edit sooner than a sleeping device does",
            SyncCadence.IN_APP_MS < SyncCadence.BACKSTOP_MS
        )
    }
}
