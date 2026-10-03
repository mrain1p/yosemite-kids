package io.yosemitekids.app

import io.yosemitekids.app.data.LanClient
import io.yosemitekids.app.data.LanClient.LeaveAnswer
import io.yosemitekids.app.data.LanClient.StatusAnswer
import io.yosemitekids.app.ui.DeviceSync
import io.yosemitekids.app.ui.syncStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a peer's answer means, said once.
 *
 * Every LAN call used to collapse its answer to null or false, so a 403 - a
 * device that stopped trusting this phone, fixed only by pairing again - read
 * exactly like a television that was asleep, and a hub answering a leave
 * with 404 read like a leave that worked.
 */
class LanAnswersTest {

    @Test
    fun aLeaveIsReadByTheCodeThePeerAnswers() {
        assertEquals(LeaveAnswer.LEFT, LanClient.leaveAnswer(200))
        assertEquals(LeaveAnswer.LAST_ADMIN, LanClient.leaveAnswer(409))
        assertEquals(LeaveAnswer.ALREADY_GONE, LanClient.leaveAnswer(401))
        assertEquals(LeaveAnswer.ALREADY_GONE, LanClient.leaveAnswer(403))
        // An older hub answers a POST it does not know from its page, with 405.
        assertEquals(LeaveAnswer.NO_ROUTE, LanClient.leaveAnswer(404))
        assertEquals(LeaveAnswer.NO_ROUTE, LanClient.leaveAnswer(405))
        assertEquals(LeaveAnswer.UNREACHABLE, LanClient.leaveAnswer(500))
    }

    @Test
    fun aRefusalIsSweptForOncePerEpisode() {
        val episodes = LanClient.RefusalEpisodes()
        assertTrue("the first refusal sweeps and says so", episodes.begin("k"))
        assertFalse("the second does neither", episodes.begin("k"))
        assertTrue(episodes.isOpen("k"))
        assertFalse("another device is its own episode", episodes.isOpen("other"))
        episodes.end("k")
        assertFalse(episodes.isOpen("k"))
        assertTrue("an answer ends it, and the next refusal is news again", episodes.begin("k"))
        assertTrue(episodes.begin("other"))
    }

    @Test
    fun theFleetReadsARefusalAsRevokedNotOffline() {
        assertEquals(DeviceSync.Revoked(403), syncStateOf(StatusAnswer.Refused(403)))
        assertEquals(DeviceSync.Offline, syncStateOf(StatusAnswer.Unreachable))
        val ok = syncStateOf(
            StatusAnswer.Ok(LanClient.DeviceStatus("h", 0L, null, enrolledAs = "parent"))
        )
        assertTrue(ok is DeviceSync.Reachable)
        assertEquals("parent", (ok as DeviceSync.Reachable).enrolledAs)
    }

    @Test
    fun onlyAnOkCarriesAStatus() {
        val status = LanClient.DeviceStatus("h", 0L, null)
        assertEquals(status, StatusAnswer.Ok(status).status)
        assertEquals(null, StatusAnswer.Refused(401).status)
        assertEquals(null, StatusAnswer.Unreachable.status)
    }
}
