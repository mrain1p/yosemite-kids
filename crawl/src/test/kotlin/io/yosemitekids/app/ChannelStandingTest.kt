package io.yosemitekids.app

import io.yosemitekids.app.data.KidHome
import io.yosemitekids.app.data.KidHome.Standing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which channels a child has, and how many: one rule on every face. The
 * phone's home said 48, 46 or 44 for one child in one afternoon, and the
 * browser kept channels the phone hid; both now ask KidHome.standing and
 * KidHome.tally.
 */
class ChannelStandingTest {

    @Test
    fun aChannelNobodyFetchedIsStillOnItsWay() {
        assertEquals(Standing.FETCHING, KidHome.standing(fetched = false, total = 0, passing = 0, held = 0))
    }

    @Test
    fun aFetchedEmptyChannelIsStillAChannel() {
        // As the phone always drew it: an empty channel is shown, not hidden.
        assertEquals(Standing.SHOWN, KidHome.standing(fetched = true, total = 0, passing = 0, held = 0))
    }

    @Test
    fun oneRowThisChildMaySeeIsEnough() {
        assertEquals(Standing.SHOWN, KidHome.standing(fetched = true, total = 5, passing = 1, held = 4))
    }

    @Test
    fun aFeedWaitingOnScreeningIsSettlingNotGone() {
        assertEquals(Standing.CHECKING, KidHome.standing(fetched = true, total = 5, passing = 0, held = 2))
    }

    @Test
    fun aChannelWhoseEveryRowIsRuledOutLeaves() {
        assertEquals(Standing.HIDDEN, KidHome.standing(fetched = true, total = 5, passing = 0, held = 0))
    }

    @Test
    fun onlyAShownOrUnfetchedChannelStandsAsADoor() {
        assertTrue(Standing.SHOWN.reachable)
        assertTrue(Standing.FETCHING.reachable)
        assertFalse(Standing.CHECKING.reachable)
        assertFalse(Standing.HIDDEN.reachable)
    }

    @Test
    fun theTallyCountsOnceAndSaysWhenItHasSettled() {
        val settling = KidHome.tally(listOf(Standing.SHOWN, Standing.SHOWN, Standing.FETCHING, Standing.CHECKING, Standing.HIDDEN)) { it }
        assertEquals(KidHome.ChannelTally(shown = 2, waiting = 2), settling)
        assertFalse(settling.settled)
        // No number while anything is still settling: a count that moves is worse than none.
        assertNull(settling.count)

        val settled = KidHome.tally(listOf(Standing.SHOWN, Standing.SHOWN, Standing.HIDDEN)) { it }
        assertTrue(settled.settled)
        assertEquals(2, settled.count)
    }
}
