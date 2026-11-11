package io.yosemitekids.app

import io.yosemitekids.app.data.LanServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `POST /sync-now` is the only unauthenticated endpoint on a device that makes
 * it *do* something, so what it refuses is worth stating.
 *
 * It is unauthenticated by necessity: a hub holds no credential on a device and
 * deliberately never gets one, because the hub is the box meant to face the
 * internet one day and must not be able to command the TVs. It may only ask
 * them to check in — which is safe precisely because the nudge carries no data
 * and the device then authenticates its own sync as usual.
 */
class SyncNudgeGateTest {

    private fun verdict(
        hasOrigin: Boolean = false,
        contentType: String = "application/json",
        windowOpen: Boolean = true
    ) = LanServer.nudgeVerdict(hasOrigin, contentType, windowOpen)

    @Test
    fun aHubsNudgeIsHonoured() {
        assertEquals(200, verdict())
        assertEquals(200, verdict(contentType = "application/json; charset=utf-8"))
    }

    @Test
    fun aPageInABrowserOnThisLanIsRefused() {
        // The drive-by: a cross-site POST needs no preflight, so without this a
        // page anyone on the LAN opened could put every TV into a sweep loop.
        // A browser always sends Origin, and cannot send JSON cross-site
        // without a preflight — so either signal alone is enough to refuse.
        assertEquals(403, verdict(hasOrigin = true))
        assertEquals(403, verdict(contentType = "text/plain"))
        assertEquals(403, verdict(contentType = ""))
        assertEquals(403, verdict(contentType = "application/x-www-form-urlencoded"))
    }

    @Test
    fun originIsRefusedEvenWhenEverythingElseLooksRight() {
        assertEquals(403, verdict(hasOrigin = true, contentType = "application/json"))
    }

    @Test
    fun aShutWindowIsASlowDown() {
        // The gap itself (one per caller every ten seconds) is the window's,
        // and LanThrottleTest holds it with the real constants.
        assertEquals(429, verdict(windowOpen = false))
        assertEquals(403, verdict(hasOrigin = true, windowOpen = false))
    }

    @Test
    fun aCallerNeverSeenBeforeIsNotTreatedAsRepeating() {
        // The hub's very first announcement must never be a 429.
        assertTrue(LanServer.syncNudgeWindow().allows("10.0.0.9", 0L))
    }
}
