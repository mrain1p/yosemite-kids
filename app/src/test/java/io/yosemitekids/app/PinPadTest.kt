package io.yosemitekids.app

import io.yosemitekids.app.ui.PIN_BACKSPACE
import io.yosemitekids.app.ui.pinAfter
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The parent PIN pad's one rule about what a key does to the code. Every
 * finished code is a guess the parent's GuessLock counts, so a mistyped digit
 * has to be taken back before the fourth lands, not paid for with a try.
 */
class PinPadTest {

    @Test
    fun digitsAppendUpToFour() {
        assertEquals("1", pinAfter("", "1"))
        assertEquals("1234", pinAfter("123", "4"))
    }

    @Test
    fun digitsStopAtFour() {
        assertEquals("1234", pinAfter("1234", "5"))
    }

    @Test
    fun backspaceDropsTheLast() {
        assertEquals("1", pinAfter("12", PIN_BACKSPACE))
    }

    @Test
    fun backspaceOnEmptyIsEmpty() {
        assertEquals("", pinAfter("", PIN_BACKSPACE))
    }
}
