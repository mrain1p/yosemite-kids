package io.yosemitekids.app

import io.yosemitekids.app.data.HubEnrolment.HubLeave
import io.yosemitekids.app.data.LanClient.LeaveAnswer
import io.yosemitekids.app.ui.DeviceSync
import io.yosemitekids.app.ui.hubLeaveText
import io.yosemitekids.app.ui.rejoinPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the hub card says when a phone leaves a hub or must join it again.
 *
 * A Disconnect runs after its dialog has gone, so this sentence is the only
 * account a parent gets of it, and "done" would hide the one device they have
 * to know about: the one that was off, or that no longer trusts this phone.
 */
class HubLeaveTextTest {

    private fun leave(
        hub: LeaveAnswer = LeaveAnswer.LEFT,
        told: List<String> = emptyList(),
        missed: List<String> = emptyList(),
        untrusted: List<String> = emptyList(),
        everywhere: Boolean = true
    ) = hubLeaveText(HubLeave(hub, told, missed, untrusted, everywhere))

    @Test
    fun everyDeviceToldReadsAsDone() {
        assertEquals(
            "Disconnected from the hub. Told 2 of 2 devices to stop using it too.",
            leave(told = listOf("TV", "Tablet"))
        )
        assertEquals(
            "Disconnected from the hub. Told 1 of 1 device to stop using it too.",
            leave(told = listOf("TV"))
        )
    }

    @Test
    fun aDeviceThatWasOffIsNamedAndOwed() {
        assertEquals(
            "Disconnected from the hub. Told 2 of 3 devices to stop using it too; " +
                "Kitchen TV was off and will be told the next time it answers.",
            leave(told = listOf("TV", "Tablet"), missed = listOf("Kitchen TV"))
        )
        assertEquals(
            "Disconnected from the hub. Told 0 of 2 devices to stop using it too; " +
                "Kitchen TV and Tablet were off and will be told the next time they answer.",
            leave(missed = listOf("Kitchen TV", "Tablet"))
        )
    }

    @Test
    fun aDeviceThatNoLongerTrustsThisPhoneIsNotClaimedAsTold() {
        assertEquals(
            "Disconnected from the hub. Told 1 of 2 devices to stop using it too. " +
                "Bedroom tablet no longer trusts this phone, so it was not told.",
            leave(told = listOf("TV"), untrusted = listOf("Bedroom tablet"))
        )
    }

    @Test
    fun justThisPhone() {
        // A co-parent's own phone: the household's devices stay on the hub.
        assertEquals(
            "Disconnected this phone from the hub. Your devices still use it.",
            leave(everywhere = false)
        )
    }

    @Test
    fun aPhoneWithNoDevicesIsJustDisconnected() {
        assertEquals("Disconnected from the hub.", leave())
    }

    @Test
    fun anOlderOrSilentHubIsTold() {
        val base = "Disconnected this phone from the hub. Your devices still use it."
        assertEquals(
            base + " This hub is older than the phone and cannot forget it by itself: " +
                "remove this phone on its Devices page.",
            leave(hub = LeaveAnswer.NO_ROUTE, everywhere = false)
        )
        assertEquals(
            base + " The hub didn't answer, so it still lists this phone: " +
                "remove it on its Devices page if it comes back.",
            leave(hub = LeaveAnswer.UNREACHABLE, everywhere = false)
        )
        // The console removed it first: nothing left to say about the hub.
        assertEquals(base, leave(hub = LeaveAnswer.ALREADY_GONE, everywhere = false))
    }

    // --- rejoining in place ------------------------------------------------

    private val asParent = DeviceSync.Reachable("h", 0L, enrolledAs = "parent")
    private val asDevice = DeviceSync.Reachable("h", 0L, enrolledAs = "device")

    @Test
    fun aHubThatRefusesThisPhoneOffersARejoin() {
        assertEquals(
            "The hub no longer knows this phone. Enter the hub password to rejoin.",
            rejoinPrompt(DeviceSync.Revoked(401), asParent, "hub password")
        )
    }

    @Test
    fun aPhoneFiledAsAKidsDeviceIsOfferedARejoinAsAParent() {
        // The silent case: it syncs, and is never handed the AI key.
        val prompt = rejoinPrompt(asDevice, asDevice, "admin token")
        assertTrue(prompt, prompt!!.contains("kid's device"))
        assertTrue(prompt, prompt.endsWith("Enter the admin token to rejoin as a parent."))
    }

    @Test
    fun aHubThatTakesThisPhoneAsAParentAsksForNothing() {
        assertNull(rejoinPrompt(asParent, asParent, "hub password"))
        // A hub older than enrolledAs says nothing about the kind; nothing is assumed.
        assertNull(rejoinPrompt(DeviceSync.Reachable("h", 0L), DeviceSync.Reachable("h", 0L), "hub password"))
        // Switched off is not refused.
        assertNull(rejoinPrompt(DeviceSync.Offline, asParent, "hub password"))
        assertNull(rejoinPrompt(null, null, "hub password"))
    }
}
