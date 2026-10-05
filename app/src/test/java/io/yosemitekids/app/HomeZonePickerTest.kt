package io.yosemitekids.app

import io.yosemitekids.app.ui.offeredZones
import io.yosemitekids.app.ui.zoneName
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the phone's home-zone picker offers. Places, never offsets: a fixed
 * offset does not follow summer time, so a family that picked "Etc/GMT+5"
 * would find every bedtime an hour out for half the year, with nothing on
 * any screen to say why.
 */
class HomeZonePickerTest {

    @Test
    fun `the picker offers places, not offsets`() {
        assertEquals(
            listOf("America/New_York", "Europe/London"),
            offeredZones(listOf("Europe/London", "Etc/GMT+5", "SystemV/EST5", "UTC", "America/New_York"))
        )
    }

    @Test
    fun `a zone reads as a parent would say it`() {
        assertEquals("America/New York", zoneName("America/New_York"))
        assertEquals("America/Argentina/Buenos Aires", zoneName("America/Argentina/Buenos_Aires"))
    }
}
