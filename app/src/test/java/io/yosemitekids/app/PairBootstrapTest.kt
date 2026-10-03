package io.yosemitekids.app

import io.yosemitekids.app.data.LanServer
import io.yosemitekids.app.data.LanServer.PairVerdict
import io.yosemitekids.app.data.PairingWindow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The first-admin bootstrap: the one path in the product that grants a
 * credential to a caller holding none.
 *
 * `POST /pair-request` on a device no phone manages yet makes the first
 * well-formed requester its admin, but only while the device's QR is on
 * screen. For a season that was eight lines inside `LanServer.handle`, which
 * needs a ConfigStore and so cannot run on the JVM, and no test named it.
 * `LanServer.pairVerdict` is the decision now, and guard 89 holds the route to
 * it; this states what it decides.
 */
class PairBootstrapTest {

    private val a = "a".repeat(32)
    private val b = "b".repeat(32)

    // PairingWindow is a process singleton: a window one test left open would
    // be open for the next.
    @Before
    fun closeBefore() = PairingWindow.close()

    @After
    fun closeAfter() = PairingWindow.close()

    @Test
    fun theFirstPhoneBecomesAdminOnlyWhileTheQrIsOnScreen() {
        assertEquals(PairVerdict.BOOTSTRAP, LanServer.pairVerdict(a, emptySet(), windowOpen = true))
        assertEquals(PairVerdict.CLOSED, LanServer.pairVerdict(a, emptySet(), windowOpen = false))
    }

    @Test
    fun aManagedDeviceNeverBootstrapsWhateverTheWindowSays() {
        // The window re-opening on a managed TV (a parent showing the QR to
        // add a second phone) must park the request for an admin, never grant.
        assertEquals(PairVerdict.PENDING, LanServer.pairVerdict(a, setOf(b), windowOpen = true))
        assertEquals(PairVerdict.PENDING, LanServer.pairVerdict(a, setOf(b), windowOpen = false))
    }

    @Test
    fun aPhoneAlreadyApprovedIsToldSoAndGrantedNothingNew() {
        val verdict = LanServer.pairVerdict(a, setOf(a), windowOpen = false)
        assertEquals(PairVerdict.KNOWN, verdict)
        assertEquals("approved", verdict.wire)
        assertFalse(verdict.grants)
    }

    @Test
    fun onlyTheBootstrapGrants() {
        assertEquals(listOf(PairVerdict.BOOTSTRAP), PairVerdict.values().filter { it.grants })
        // The words an older phone already reads: nothing new on the wire.
        assertEquals(setOf("approved", "pending", "closed"), PairVerdict.values().map { it.wire }.toSet())
    }

    @Test
    fun theWindowLapsesFifteenSecondsAfterTheLastTick() {
        PairingWindow.keepOpen(1_000)
        assertEquals(15_000L, PairingWindow.LINGER_MS)
        assertTrue(PairingWindow.isOpen(15_999))
        assertFalse(PairingWindow.isOpen(16_000))
        PairingWindow.close()
        assertFalse(PairingWindow.isOpen(1_000))
    }

    @Test
    fun aWindowNobodyOpenedIsClosed() {
        assertFalse(PairingWindow.isOpen(0))
        assertFalse(PairingWindow.isOpen(Long.MAX_VALUE / 2))
    }

    @Test
    fun theGateRefusesABrowserAPlainPostAndARepeater() {
        val big = LanServer.PAIR_REQUEST_MIN_GAP_MS * 10
        assertEquals(403, LanServer.pairGate(true, "application/json", big))
        assertEquals(403, LanServer.pairGate(false, "text/plain", big))
        assertEquals(429, LanServer.pairGate(false, "application/json", LanServer.PAIR_REQUEST_MIN_GAP_MS - 1))
        assertEquals(200, LanServer.pairGate(false, "application/json; charset=utf-8", LanServer.PAIR_REQUEST_MIN_GAP_MS))
    }

    @Test
    fun onlyAThirtyTwoHexTokenIsConsidered() {
        assertTrue(LanServer.isPairToken("a".repeat(32)))
        assertFalse(LanServer.isPairToken("A".repeat(32)))
        assertFalse(LanServer.isPairToken("a".repeat(31)))
        assertFalse(LanServer.isPairToken("a".repeat(33)))
        assertFalse(LanServer.isPairToken("../etc"))
    }
}
