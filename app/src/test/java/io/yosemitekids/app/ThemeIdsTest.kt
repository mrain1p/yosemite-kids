package io.yosemitekids.app

import io.yosemitekids.app.ui.KID_THEMES
import io.yosemitekids.app.ui.KidWords
import io.yosemitekids.app.ui.themeLabel
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The phone's three looks are the ones the browser's kid corner offers.
 * KID_THEMES is what KidPrefs stores and the phone's sheet draws; the
 * browser's chips come from KidWords.THEMES through the hub. The ids have
 * to be the same list in the same order, and a chip says the same word on
 * both, or one family's tablet and phone describe one look two ways.
 */
class ThemeIdsTest {

    @Test
    fun `the phone's looks are KidWords' looks, with KidWords' labels`() {
        assertEquals(KidWords.THEMES.map { it.first }, KID_THEMES)
        for (id in KID_THEMES) assertEquals(id, KidWords.themeLabel(id), themeLabel(id))
    }
}
