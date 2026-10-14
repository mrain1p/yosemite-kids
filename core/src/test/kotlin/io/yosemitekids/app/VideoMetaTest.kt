package io.yosemitekids.app

import io.yosemitekids.app.ui.channelInitial
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The letter a channel with no picture wears, on the phone, the television
 * and the tablet alike. It is decided once (channelInitial in :core) so the
 * three squares agree, and these pin the cases a name actually arrives in:
 * a leading space, a leading digit, a leading emoji, an accent, nothing.
 */
class VideoMetaTest {

    @Test
    fun `a channel's initial is its first letter or digit, upper-cased`() {
        assertEquals("S", channelInitial("SciShow Kids"))
        assertEquals("3", channelInitial(" 3 Little Pigs"))
        assertEquals("F", channelInitial("🐸 Frogs"))
        assertEquals("", channelInitial(""))
        assertEquals("", channelInitial("  ★ "))
        assertEquals("É", channelInitial("émile"))
        // Not the device's language: a Turkish locale would dot this "i".
        assertEquals("I", channelInitial("insects"))
    }
}
