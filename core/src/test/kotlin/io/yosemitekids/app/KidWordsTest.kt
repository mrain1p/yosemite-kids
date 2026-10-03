package io.yosemitekids.app

import io.yosemitekids.app.ui.KidWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sentences a child reads about a window or a break, and the one clock
 * they are spelled in.
 *
 * `SessionGuard.windowMessage` used to build the bedtime sentence itself, in
 * a shape guard 51's pattern could not see, while the browser said "It is not
 * watching time right now." about the same bedtime. Both faces now pass
 * `KidWords.refusal` the same three arguments, so these pin the one sentence
 * — and the clock spelling the You tab's pills already used, which the
 * sentence now shares.
 */
class KidWordsTest {

    @Test
    fun `bedtime names itself and when it lifts`() {
        val said = KidWords.refusal("window", "Bedtime", "7:00am")
        assertEquals("It's bedtime — you can watch again at 7:00am 🌙", said)
        assertEquals(KidWords.windowBlocked("Bedtime", "7:00am"), said)
        assertEquals("It's school hours — you can watch again at 3:30pm ⏰", KidWords.windowBlocked("School hours", "3:30pm"))
    }

    @Test
    fun `a nameless window is quiet time, and an endless one says so`() {
        assertEquals("It's quiet time right now ⏰", KidWords.windowBlocked("  ", null))
        assertEquals("Quiet time", KidWords.windowLabel(" "))
        assertEquals("Bedtime", KidWords.windowLabel(" Bedtime "))
    }

    @Test
    fun `a break refusal carries its time, and has a fallback`() {
        assertEquals(KidWords.breakUntil("4:15pm"), KidWords.refusal("break", reopensAt = "4:15pm"))
        val bare = KidWords.refusal("break")
        assertTrue(bare.isNotBlank())
        assertFalse("a break with no known end must not invent one", bare.any { it.isDigit() })
    }

    @Test
    fun `an old caller of refusal still gets its sentence`() {
        assertEquals("It is not watching time right now.", KidWords.refusal("window"))
        assertEquals("A grown-up paused watching. Ask them about it 💛", KidWords.refusal("paused-open"))
        assertEquals("That will not play right now.", KidWords.refusal("a-code-from-a-newer-hub"))
    }

    @Test
    fun `clock spells the household's convention`() {
        assertEquals("20:00", KidWords.clock(20 * 60, h24 = true))
        assertEquals("8:00pm", KidWords.clock(20 * 60, h24 = false))
        assertEquals("8:30am", KidWords.clock(8 * 60 + 30, h24 = false))
        assertEquals("12:05am", KidWords.clock(5, h24 = false))
        assertEquals("0:05", KidWords.clock(5, h24 = true))
        assertEquals("12:00pm", KidWords.clock(12 * 60, h24 = false))
    }

    @Test
    fun `a window's span names only the start when it crosses midnight`() {
        // Bedtime 20:00–07:00: the pill says when the television stops, which
        // is the half of it a child is asking about.
        assertEquals("8:00pm", KidWords.windowSpan(20 * 60, 7 * 60, h24 = false))
        assertEquals("8:30am–3:30pm", KidWords.windowSpan(8 * 60 + 30, 15 * 60 + 30, h24 = false))
        assertEquals("8:30–15:30", KidWords.windowSpan(8 * 60 + 30, 15 * 60 + 30, h24 = true))
    }
}
