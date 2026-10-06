package io.yosemitekids.app

import io.yosemitekids.app.ui.blockedWindowsLabel
import io.yosemitekids.app.ui.formatBytes
import io.yosemitekids.app.ui.offlineLine
import io.yosemitekids.app.ui.pickerTimeLabel
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the kid's own page says in words — the mono labels on the
 * blocked-windows card, the offline banner and a download's size.
 *
 * These are read by a five-year-old, which is why "0 downloads still play" is
 * a bug and not a rounding of the sentence. The card's clock and its window
 * spans are `KidWords.clock` and `KidWords.windowSpan` now, shared with the
 * bedtime sentence, and pinned in :core's KidWordsTest.
 */
class YouLabelsTest {

    @Test
    fun theCardCountsMinutesOnlyWhenThereIsABudgetToCountThemAgainst() {
        assertEquals(
            "VIDEOS ARE OFF · 40 OF 60 MINUTES USED",
            blockedWindowsLabel(watchedMin = 40, budgetMin = 60)
        )
        assertEquals("VIDEOS ARE OFF", blockedWindowsLabel(watchedMin = 40, budgetMin = null))
    }

    @Test
    fun thePickerSaysThePillsWords() {
        // It said "45 min left today" while the pill on the next screen said
        // "45m": one number, two spellings, one child.
        assertEquals("45 min today", pickerTimeLabel(45))
        assertEquals("1 min today", pickerTimeLabel(1))
        assertEquals("No time left", pickerTimeLabel(0))
        assertEquals("No time left", pickerTimeLabel(-3))
    }

    @Test
    fun theOfflineLineCountsHonestly() {
        assertEquals("3 downloads still play.", offlineLine(3))
        assertEquals("1 download still plays.", offlineLine(1))
        assertEquals("Nothing saved to watch without Wi-Fi.", offlineLine(0))
    }

    @Test
    fun sizesReadTheWayAPhonesStorageScreenDoes() {
        assertEquals("142 MB", formatBytes(142_000_000))
        assertEquals("1.5 GB", formatBytes(1_500_000_000))
        assertEquals("800 kB", formatBytes(800_000))
    }
}
