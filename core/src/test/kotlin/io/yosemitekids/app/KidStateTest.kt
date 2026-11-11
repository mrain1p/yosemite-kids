package io.yosemitekids.app

import io.yosemitekids.app.ui.IconSet
import io.yosemitekids.app.ui.KidState
import io.yosemitekids.app.ui.KidWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The page's one state, built from the refusal code on both faces. Pinned
 * here because the television and the browser each build it from their own
 * verdict, and the only thing holding them to one answer is that both go
 * through [KidState.of].
 */
class KidStateTest {

    private val t = 1_790_000_000_000L

    @Test
    fun `every clock code maps`() {
        val onBreak = KidState.of("break", null, "11:49am", t)
        assertTrue(onBreak is KidState.BreakUntil)
        assertTrue(onBreak.resting)
        assertEquals("break", onBreak.icon)
        assertEquals(t, onBreak.untilMillis)
        assertEquals("11:49am", onBreak.until)

        assertEquals("moon", KidState.of("window", "Bedtime", "7:00am").icon)
        assertEquals("moon", KidState.of("window", " bedtime ", "7:00am").icon)
        assertEquals("break", KidState.of("window", "School", "3:30pm").icon)
        assertEquals("star", KidState.of("out-of-time").icon)
        assertEquals("lock", KidState.of("paused").icon)
        assertEquals("lock", KidState.of("paused-open").icon)
        assertNotEquals(KidState.of("paused").say, KidState.of("paused-open").say)

        for (watching in listOf(KidState.of("ok"), KidState.of(null))) {
            assertEquals(KidState.Watching, watching)
            assertFalse(watching.resting)
            assertNull(watching.say)
            assertNull(watching.icon)
        }
    }

    @Test
    fun `a state says what the refusal says`() {
        val cases = listOf(
            Triple("break", null, "11:49am"),
            Triple("window", "Bedtime", "7:00am"),
            Triple("window", null, null),
            Triple("out-of-time", null, null),
            Triple("paused", null, null),
            Triple("paused-open", null, null),
            Triple("needs-home-zone", null, null)
        )
        for ((code, label, at) in cases) {
            assertEquals(KidWords.refusal(code, label, at), KidState.of(code, label, at).say)
        }
    }

    @Test
    fun `an unknown code rests the page`() {
        val odd = KidState.of("from-a-newer-hub")
        assertTrue(odd is KidState.Other)
        assertTrue(odd.resting)
        assertEquals(KidWords.refusal("from-a-newer-hub"), odd.say)
        assertEquals("lock", odd.icon)
    }

    @Test
    fun `every icon a state can name is in the set`() {
        val states = listOf(
            KidState.of("break"), KidState.of("window", "Bedtime"), KidState.of("window", "School"),
            KidState.of("out-of-time"), KidState.of("paused"), KidState.of("paused-open"),
            KidState.of("needs-home-zone"), KidState.of("from-a-newer-hub")
        )
        for (s in states) assertTrue("${s.icon} is not in IconSet", s.icon in IconSet.names)
    }

    /** The banner draws the state's icon, so its words do not draw it again. */
    @Test
    fun theBannerSaysItOnceInWordsAndOnceInAPicture() {
        val rest = KidState.of("break", reopensAt = "11:16am")
        assertEquals("Time for a break. You can watch again at 11:16am", rest.banner)
        assertEquals(KidWords.breakUntil("11:16am"), rest.say)
        assertNull(KidState.of("ok").banner)
        assertEquals("no picture here", KidState.withoutClosingGlyph("no picture here"))
        assertEquals("ends with 3:30pm.", KidState.withoutClosingGlyph("ends with 3:30pm."))
    }
}
