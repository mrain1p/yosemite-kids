package io.yosemitekids.app

import io.yosemitekids.app.data.LanClient
import io.yosemitekids.app.data.PairedDevice
import io.yosemitekids.app.ui.DeviceSync
import io.yosemitekids.app.ui.NOT_REACHED_YET
import io.yosemitekids.app.ui.UnpairStep
import io.yosemitekids.app.ui.askingCount
import io.yosemitekids.app.ui.behind
import io.yosemitekids.app.ui.canBeAskedToUpdate
import io.yosemitekids.app.ui.deviceStatusLine
import io.yosemitekids.app.ui.devicesRowLine
import io.yosemitekids.app.ui.holdings
import io.yosemitekids.app.ui.hubBehindText
import io.yosemitekids.app.ui.otherParents
import io.yosemitekids.app.ui.outOfStep
import io.yosemitekids.app.ui.stillDiffersText
import io.yosemitekids.app.ui.unpairStep
import io.yosemitekids.app.ui.unreached
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The line under each device on Devices & sync, and the derivations the page
 * makes from a sweep: who is behind, who the other parents are, who is asking
 * to manage something, and what this phone holds on each device.
 */
class DeviceFleetTest {

    private val now = 1_000_000_000_000L
    private fun answer(name: String? = "0.12.2-fork", code: Int? = 49) =
        DeviceSync.Reachable("h", 0L, versionName = name, versionCode = code)

    @Test
    fun inSyncCarriesTheVersionAndNothingElse() {
        val (line, amber) = deviceStatusLine(
            sync = answer(), last = answer(), seenAt = now, inSync = true, myVersionCode = 49, now = now
        )
        assertEquals("In sync · 0.12.2-fork", line)
        assertFalse(amber)
    }

    @Test
    fun aHubWhoseCrawlStandsAsideSaysSoAndATelevisionNeverDoes() {
        val hub = DeviceSync.Reachable("h", 0L, versionName = "0.12.2-fork", crawlWaits = 3)
        val (line, amber) = deviceStatusLine(
            sync = hub, last = hub, seenAt = now, inSync = true, isHub = true,
            myVersionName = "0.12.2-fork", now = now
        )
        assertEquals("In sync · 0.12.2-fork · crawl standing aside for a watching child, 3 turns in a row", line)
        assertFalse("the crawl doing what it should is not a fault", amber)
        val tv = deviceStatusLine(sync = hub, last = hub, seenAt = now, inSync = true, myVersionCode = 49, now = now)
        assertEquals("In sync · 0.12.2-fork", tv.first)
    }

    @Test
    fun outOfSyncIsAmber() {
        val (line, amber) = deviceStatusLine(
            sync = answer(), last = answer(), seenAt = now, inSync = false, myVersionCode = 49, now = now
        )
        assertEquals("Out of sync · 0.12.2-fork", line)
        assertTrue(amber)
    }

    @Test
    fun offlineKeepsTheLastAnswerAndSaysWhenItWasSeen() {
        // The version outlives the Offline: a switched-off TV is still the
        // build it was twenty minutes ago.
        val (line, amber) = deviceStatusLine(
            sync = DeviceSync.Offline, last = answer(), seenAt = now - 20 * 60_000L, inSync = false,
            myVersionCode = 49, now = now
        )
        assertEquals("Offline · seen 20m ago · 0.12.2-fork", line)
        assertTrue(amber)
    }

    @Test
    fun offlineWithNoAnswerYetIsJustOffline() {
        val (line, _) = deviceStatusLine(
            sync = DeviceSync.Offline, last = null, seenAt = null, inSync = false, myVersionCode = 49, now = now
        )
        assertEquals("Offline", line)
    }

    @Test
    fun aDeviceThatRefusedThisPhoneSaysSoInAmber() {
        // It used to read "Offline — open Yosemite Kids on it", which sent a
        // parent to a television that was on, answering, and refusing.
        val (line, amber) = deviceStatusLine(
            sync = DeviceSync.Revoked(403), last = answer(), seenAt = now, inSync = false, isHub = false,
            myVersionCode = 49, now = now
        )
        assertEquals("No longer trusts this phone · 0.12.2-fork", line)
        assertTrue(amber)
        val (hubLine, _) = deviceStatusLine(
            sync = DeviceSync.Revoked(401), last = null, seenAt = null, inSync = false, isHub = true,
            myVersionCode = 49, now = now
        )
        assertTrue(hubLine, hubLine.startsWith("No longer knows this phone"))
    }

    @Test
    fun checkingIsNeverAmber() {
        val (line, amber) = deviceStatusLine(
            sync = null, last = null, seenAt = null, inSync = false, myVersionCode = 49, now = now
        )
        assertEquals("Checking…", line)
        assertFalse(amber)
    }

    @Test
    fun behindMeansAnOlderVersionCodeAndNamesTheUpdate() {
        val old = answer("0.12.1-fork", 47)
        assertTrue(old.behind(isHub = false, myVersionCode = 49))
        val (line, _) = deviceStatusLine(
            sync = old, last = old, seenAt = now, inSync = true, myVersionCode = 49, now = now
        )
        assertEquals("In sync · 0.12.1-fork · update available", line)
    }

    @Test
    fun anUnknownVersionIsNotBehind() {
        // A build that names neither number. Unknown must not light the amber dot.
        assertFalse(answer(name = null, code = null).behind(isHub = false, myVersionCode = 49))
        val (line, _) = deviceStatusLine(
            sync = answer(null, null), last = answer(null, null), seenAt = now, inSync = true,
            myVersionCode = 49, now = now
        )
        assertEquals("In sync", line)
    }

    // --- a hub older than this phone ------------------------------------------

    /** What a hub answers once LanClient.fullStatus has folded hubVersion in: a name, never a code. */
    private fun hubAnswer(name: String?) =
        DeviceSync.Reachable("h", 0L, versionName = name, versionCode = null, kind = "hub")

    @Test
    fun aHubOlderThanThisPhoneIsBehindByItsName() {
        val old = hubAnswer("1.14.0")
        assertTrue(old.behind(isHub = true, myVersionCode = 24, myVersionName = "1.15.0"))
        val (line, _) = deviceStatusLine(
            sync = old, last = old, seenAt = now, inSync = true, isHub = true,
            myVersionCode = 24, myVersionName = "1.15.0", now = now
        )
        // Not "update available": Update now cannot reach a container.
        assertEquals("In sync · 1.14.0 · older than this phone", line)
    }

    @Test
    fun aHubOnThisPhonesBuildOrNewerIsNotBehind() {
        assertFalse(hubAnswer("1.15.0").behind(isHub = true, myVersionCode = 24, myVersionName = "1.15.0"))
        assertFalse(hubAnswer("1.16.0").behind(isHub = true, myVersionCode = 24, myVersionName = "1.15.0"))
    }

    @Test
    fun aHubThatNamesNoBuildIsNotBehind() {
        val silent = hubAnswer(null)
        assertFalse(silent.behind(isHub = true, myVersionCode = 24, myVersionName = "1.15.0"))
        val (line, _) = deviceStatusLine(
            sync = silent, last = silent, seenAt = now, inSync = true, isHub = true,
            myVersionCode = 24, myVersionName = "1.15.0", now = now
        )
        assertEquals("In sync", line)
    }

    @Test
    fun onlyWhatThisPhoneFiledAsTheHubIsJudgedByName() {
        // A television that names an old build and no code is not behind:
        // unknown stays unknown for an APK.
        val tv = DeviceSync.Reachable("h", 0L, versionName = "0.1.0", versionCode = null, kind = "tv")
        assertFalse(tv.behind(isHub = false, myVersionCode = 24, myVersionName = "1.15.0"))
        // And a peer saying it is a hub does not choose the rule it is judged
        // by: this phone's own record (PairedDevice.isHub) does.
        val claims = hubAnswer("0.1.0")
        assertFalse(claims.behind(isHub = false, myVersionCode = 24, myVersionName = "1.15.0"))
    }

    @Test
    fun theHubIsNeverOfferedUpdateNow() {
        // No versionCode, so the APK question is never asked of it.
        assertFalse(hubAnswer("1.14.0").canBeAskedToUpdate(myVersionCode = 24))
    }

    @Test
    fun theHubBehindTextSaysWhatToDo() {
        val say = hubBehindText("1.14.0", "1.15.0")
        assertTrue(say, say.contains("The hub runs 1.14.0 and this phone runs 1.15.0"))
        assertTrue(say, say.contains("docker compose pull"))
    }

    @Test
    fun aPushThatStillDiffersBlamesAnOlderHubByName() {
        val hubDevice = PairedDevice("Hub", "10.0.0.9", 8765, "t", isHub = true)
        val blamed = stillDiffersText(hubDevice, hubAnswer("1.14.0"), "1.15.0")
        assertTrue(blamed, blamed.contains("runs 1.14.0"))
        assertTrue(blamed, blamed.contains("docker compose pull"))

        // A television, or a hub on this phone's build, gets the sentence that
        // names the common cause first: blaming a version sent a parent to
        // update a hub built from the same commit.
        val tvDevice = PairedDevice("Living Room TV", "10.0.0.2", 8765, "t")
        val oldTv = DeviceSync.Reachable("h", 0L, versionName = "1.14.0", versionCode = 20)
        val common = "Living Room TV saved it but still holds different settings — it knows " +
            "something this phone hasn't pulled yet. Pull, then push again. If that never " +
            "settles, it may be on an older build."
        assertEquals(common, stillDiffersText(tvDevice, oldTv, "1.15.0"))
        assertTrue(
            stillDiffersText(hubDevice, hubAnswer("1.15.0"), "1.15.0")
                .endsWith("it may be on an older build.")
        )
    }

    @Test
    fun otherParentsAreEveryAdminButThisPhoneGroupedAcrossDevices() {
        val tv = PairedDevice("Living Room TV", "10.0.0.2", 8765, "t", id = "tv")
        val tablet = PairedDevice("Tablet", "10.0.0.3", 8765, "t", id = "tab")
        val admins = mapOf(
            "tv" to listOf("Mike's Phone" to "me", "Sarah's Phone" to "sarah"),
            "tab" to listOf("Sarah's Phone" to "sarah", "Mike's Phone" to "me")
        )
        val parents = otherParents(listOf(tv, tablet), admins, myToken = "me")
        assertEquals(1, parents.size)
        assertEquals("Sarah's Phone", parents[0].name)
        assertEquals(listOf(tv, tablet), parents[0].manages)
    }

    @Test
    fun noSweepYetMeansNoParents() {
        val tv = PairedDevice("Living Room TV", "10.0.0.2", 8765, "t", id = "tv")
        assertTrue(otherParents(listOf(tv), emptyMap(), myToken = "me").isEmpty())
    }

    // --- phones asking to manage, and the counts the root shows ------------

    private val tv = PairedDevice("Living Room TV", "10.0.0.2", 8765, "me", id = "tv")
    private val tablet = PairedDevice("Tablet", "10.0.0.3", 8765, "me", id = "tab")
    private val hub = PairedDevice(PairedDevice.HUB_NAME, "10.0.0.9", 8765, "enrolment", id = "hub", isHub = true)

    @Test
    fun askingCountsEachPhoneOnceAcrossDevices() {
        // A co-parent's phone that knocked on both televisions is one phone
        // waiting, not two.
        val reachable = mapOf<String, DeviceSync>("tv" to answer(), "tab" to answer())
        val oneAsker = mapOf(
            "tv" to listOf("Dad's phone" to "dad"),
            "tab" to listOf("Dad's phone" to "dad")
        )
        assertEquals(1, askingCount(listOf(tv, tablet), reachable, oneAsker))
        val twoAskers = oneAsker + ("tab" to listOf("Dad's phone" to "dad", "Gran's phone" to "gran"))
        assertEquals(2, askingCount(listOf(tv, tablet), reachable, twoAskers))
    }

    @Test
    fun askingIgnoresADeviceNotAnsweringNow() {
        // A switched-off TV's last list is not a request anyone can approve
        // now, and a television that refused this phone lists nothing for it.
        val pending = mapOf(
            "tv" to listOf("Dad's phone" to "dad"),
            "tab" to listOf("Gran's phone" to "gran"),
            "hub" to listOf("Someone" to "x")
        )
        val states = mapOf<String, DeviceSync>(
            "tv" to DeviceSync.Offline,
            "tab" to DeviceSync.Revoked(403),
            "hub" to answer()
        )
        assertEquals(0, askingCount(listOf(tv, tablet, hub), states, pending))
    }

    @Test
    fun theDevicesRowCountsWhatNeedsAParent() {
        assertEquals(
            "3 paired · 1 offline · 1 needs pairing again · 2 asking to manage",
            devicesRowLine(3, true, 1, 1, 2)
        )
        assertEquals("3 paired · 0 offline · 2 need pairing again", devicesRowLine(3, true, 0, 2, 0))
        assertEquals("2 paired · 0 offline", devicesRowLine(2, true, 0, 0, 0))
        // The tile says "Nothing paired"; the row says the way out.
        assertEquals("Pair a TV or join a hub", devicesRowLine(0, true, 0, 0, 0))
        // Before anything has answered a count is not news.
        assertEquals("2 paired", devicesRowLine(2, false, 0, 1, 1))
    }

    @Test
    fun theFleetNamesWhoIsOutOfStep() {
        // The sync verdict's two lists, by the rule the root's tile counts
        // with: a device that answered with other settings is out of step,
        // and one that did not answer (off, or refusing this phone) is
        // neither in nor out — it is named as not having answered. One still
        // being asked is in no list yet.
        val lounge = PairedDevice("Lounge TV", "10.0.0.4", 8765, "me", id = "lounge")
        val kitchen = PairedDevice("Kitchen tablet", "10.0.0.5", 8765, "me", id = "kitchen")
        val asking = PairedDevice("Den TV", "10.0.0.6", 8765, "me", id = "den")
        val devices = listOf(tv, tablet, lounge, kitchen, asking)
        val states = mapOf<String, DeviceSync>(
            "tv" to DeviceSync.Reachable("same", 0L),
            "tab" to DeviceSync.Reachable("other", 0L),
            "lounge" to DeviceSync.Offline,
            "kitchen" to DeviceSync.Revoked(403),
            "den" to DeviceSync.Checking
        )
        assertEquals(listOf(tablet), outOfStep(devices, states, { "same" }, ""))
        assertEquals(listOf(lounge, kitchen), unreached(devices, states))
        assertEquals(emptyList<PairedDevice>(), outOfStep(listOf(asking), states, { "same" }, ""))
    }

    // --- what this phone holds ---------------------------------------------

    private fun holdingOf(
        device: PairedDevice,
        state: DeviceSync? = null,
        last: DeviceSync.Reachable? = null,
        admins: List<Pair<String, String>>? = null
    ) = holdings(
        listOf(device),
        state?.let { mapOf(device.key to it) }.orEmpty(),
        last?.let { mapOf(device.key to it) }.orEmpty(),
        admins?.let { mapOf(device.key to it) }.orEmpty(),
        myToken = "me"
    ).single()

    @Test
    fun holdingsWarnWhenThisPhoneIsTheOnlyManager() {
        // The early warning for the 409 trap: a sole admin cannot hand the TV
        // back, so losing this phone leaves it needing a reinstall.
        val h = holdingOf(tv, answer(), answer(), admins = listOf("Mum" to "me"))
        assertTrue(h.line, h.line.startsWith("Only this phone manages it"))
        assertTrue(h.amber)
    }

    @Test
    fun holdingsNameTheOtherParents() {
        val h = holdingOf(tv, answer(), answer(), admins = listOf("Mum" to "me", "Dad's phone" to "t2"))
        assertEquals("This phone and Dad's phone manage it.", h.line)
        assertFalse(h.amber)
        val three = holdingOf(tv, answer(), answer(), admins = listOf("Mum" to "me", "Dad" to "t2", "Gran" to "t3"))
        assertEquals("This phone, Dad and Gran manage it.", three.line)
    }

    @Test
    fun holdingsSayWhenADeviceNoLongerTrustsThisPhone() {
        // The admins list it gave before it refused is not current, so the
        // refusal wins over it.
        val h = holdingOf(tv, DeviceSync.Revoked(403), answer(), admins = listOf("Mum" to "me"))
        assertEquals("It no longer trusts this phone. Scan its QR again.", h.line)
        assertTrue(h.amber)
    }

    @Test
    fun aHubEnrolmentFiledAsAKidsDeviceIsFlagged() {
        val asDevice = answer().copy(enrolledAs = "device")
        val h = holdingOf(hub, asDevice, asDevice)
        assertTrue(h.line, h.line.contains("never hands this phone the AI key"))
        assertTrue(h.amber)
        // Still said while the hub is switched off: how it filed this phone
        // has not changed because it went quiet.
        assertTrue(holdingOf(hub, DeviceSync.Offline, asDevice).amber)
    }

    @Test
    fun aHubSaysWhichEnrolmentThisPhoneHolds() {
        val asParent = answer().copy(enrolledAs = "parent")
        assertEquals("Joined as a parent's phone.", holdingOf(hub, asParent, asParent).line)
        // A hub older than enrolledAs took this phone and says no more.
        val old = holdingOf(hub, answer(), answer())
        assertEquals("Joined.", old.line)
        assertFalse(old.amber)
        val gone = holdingOf(hub, DeviceSync.Revoked(401), asParent)
        assertTrue(gone.line, gone.line.startsWith("The hub no longer knows this phone"))
        assertTrue(gone.amber)
    }

    @Test
    fun aDeviceNotReachedYetClaimsNothing() {
        val h = holdingOf(tv)
        assertEquals(NOT_REACHED_YET, h.line)
        assertEquals("Not reached yet.", h.line)
        assertFalse(h.amber)
        assertEquals(NOT_REACHED_YET, holdingOf(hub).line)
    }

    // --- unpairing a television --------------------------------------------

    @Test
    fun anUnpairForgetsOnlyWhatTheDeviceLetGo() {
        // The 409 keeps the device: forgetting a TV whose only admin this
        // phone was left it unclaimable for ever.
        assertEquals(UnpairStep.FORGET, unpairStep(LanClient.LeaveAnswer.LEFT))
        assertEquals(UnpairStep.FORGET, unpairStep(LanClient.LeaveAnswer.ALREADY_GONE))
        assertEquals(UnpairStep.LAST_ADMIN, unpairStep(LanClient.LeaveAnswer.LAST_ADMIN))
        assertEquals(UnpairStep.NO_ANSWER, unpairStep(LanClient.LeaveAnswer.UNREACHABLE))
        assertEquals(UnpairStep.TOO_OLD, unpairStep(LanClient.LeaveAnswer.NO_ROUTE))
    }
}
