package io.yosemitekids.app

import io.yosemitekids.app.ui.PlayerPip
import io.yosemitekids.app.ui.PlayerPip.Action
import io.yosemitekids.app.ui.PlayerPip.EndStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The picture-in-picture window's own rules.
 *
 * The window used to play on through a channel at each video's end, so a
 * sitting could be spent in a corner nobody was watching. These are the
 * decisions the player asks before it lines anything up; the system calls
 * around them need a device, the decisions do not.
 */
class PlayerPipTest {

    @Test
    fun fullScreenEndsOnTheCard() {
        // The card (and the parent's autoplay behind its countdown) is the
        // full-screen end, whatever the lineup holds.
        assertEquals(EndStep.CARD, PlayerPip.atVideoEnd(inPip = false, chosenNext = false))
        assertEquals(EndStep.CARD, PlayerPip.atVideoEnd(inPip = false, chosenNext = true))
    }

    @Test
    fun aCornerWindowNeverMovesOnByItself() {
        // Nothing the child chose comes next: the window closes.
        assertEquals(EndStep.FINISH, PlayerPip.atVideoEnd(inPip = true, chosenNext = false))
    }

    @Test
    fun theChildsOwnUpNextStillStepsOnInTheCorner() {
        assertEquals(EndStep.NEXT, PlayerPip.atVideoEnd(inPip = true, chosenNext = true))
    }

    @Test
    fun theChannelAppendsOnlyWhileFullScreen() {
        assertTrue(PlayerPip.mayAutoplay(inPip = false))
        assertFalse(PlayerPip.mayAutoplay(inPip = true))
    }

    @Test
    fun theWindowAlwaysOffersClose() {
        assertEquals(listOf(Action.PAUSE, Action.CLOSE), PlayerPip.actions(playing = true))
        assertEquals(listOf(Action.PLAY, Action.CLOSE), PlayerPip.actions(playing = false))
    }
}
