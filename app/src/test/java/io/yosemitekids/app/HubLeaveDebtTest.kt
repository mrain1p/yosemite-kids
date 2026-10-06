package io.yosemitekids.app

import io.yosemitekids.app.data.HubEnrolment
import io.yosemitekids.app.data.PairedDevice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A device owed a leave from a hub this phone stopped using, met again by
 * "Connect my TVs".
 *
 * Adding a hub used to clear the whole debt, so the TV that was off when the
 * family moved to a new hub kept the old one, answered `hub: true` for good
 * (a hub that is gone never refuses it), and was skipped as already done. The
 * debt now survives the new hub, and Connect delivers it before deciding.
 */
class HubLeaveDebtTest {

    private val tv = PairedDevice("Kitchen TV", "192.168.1.20", 8765, "t", id = "tv-id")

    private fun ask(
        hasHub: Boolean,
        owed: Set<String>,
        clears: Boolean = true
    ): Triple<Boolean?, List<String>, List<String>> {
        val told = mutableListOf<String>()
        val settled = mutableListOf<String>()
        val out = runBlocking {
            HubEnrolment.hubAfterDebt(
                tv, hasHub, owed,
                clear = { told += it.name; clears },
                settle = { settled += it }
            )
        }
        return Triple(out, told, settled)
    }

    @Test
    fun aDeviceStillOnTheOldHubIsToldToLeaveItAndThenHandedTheNewOne() {
        val (hasHub, told, settled) = ask(hasHub = true, owed = setOf(tv.key))
        assertEquals("the old hub is not \"already done\"", false, hasHub)
        assertEquals(listOf("Kitchen TV"), told)
        assertEquals("settled before the new hub reaches it, or the sweep would strip that too", listOf(tv.key), settled)
    }

    @Test
    fun aDeviceOwedALeaveThatHasNoHubIsSettledWithoutAsking() {
        val (hasHub, told, settled) = ask(hasHub = false, owed = setOf(tv.key))
        assertEquals(false, hasHub)
        assertTrue(told.isEmpty())
        assertEquals(listOf(tv.key), settled)
    }

    @Test
    fun aDeviceThatCannotBeToldStaysOwedAndCountsAsMissed() {
        val (hasHub, told, settled) = ask(hasHub = true, owed = setOf(tv.key), clears = false)
        assertNull(hasHub)
        assertEquals(listOf("Kitchen TV"), told)
        assertTrue("still owed for the sweep or the next Connect", settled.isEmpty())
    }

    @Test
    fun aDeviceOwedNothingAnswersAsItDid() {
        for (has in listOf(true, false)) {
            val (hasHub, told, settled) = ask(hasHub = has, owed = setOf("someone-else"))
            assertEquals(has, hasHub)
            assertTrue(told.isEmpty())
            assertTrue(settled.isEmpty())
        }
    }
}
