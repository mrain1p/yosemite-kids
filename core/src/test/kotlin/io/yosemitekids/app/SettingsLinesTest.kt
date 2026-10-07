package io.yosemitekids.app

import io.yosemitekids.app.data.CHANNEL_LAYOUT_NEWEST
import io.yosemitekids.app.data.CHANNEL_LAYOUT_POPULAR
import io.yosemitekids.app.data.CHANNEL_ORDER_ALPHA
import io.yosemitekids.app.data.CHANNEL_ORDER_RANDOM
import io.yosemitekids.app.data.CHANNEL_ORDER_WATCHED
import io.yosemitekids.app.data.PAUSE_UNTIL_RESUMED
import io.yosemitekids.app.data.SettingsLines
import io.yosemitekids.app.data.SettingsLines.InStep
import io.yosemitekids.app.data.SettingsLines.SyncVerdict
import io.yosemitekids.app.data.TIME_MULTIPLIERS
import io.yosemitekids.app.data.timeMultiplierLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sentences both parent faces draw. Each was built per face until these
 * existed, and each pair disagreed: the pins here are the agreed wording.
 */
class SettingsLinesTest {

    private val NOW = 1_780_000_000_000L

    // --- the pause ------------------------------------------------------

    @Test
    fun anOpenEndedPauseSaysSo() {
        // The phone's own kid card said "midnight" for this, because it
        // spelled the state itself and only knew one length.
        assertEquals("Paused until you turn it back on", SettingsLines.pauseState(PAUSE_UNTIL_RESUMED, NOW))
    }

    @Test
    fun aTimedPauseSaysMidnight() {
        assertEquals("Paused until midnight", SettingsLines.pauseState(NOW + 3_600_000, NOW))
    }

    @Test
    fun aLapsedOrAbsentPauseSaysNothing() {
        assertNull(SettingsLines.pauseState(null, NOW))
        assertNull("a pause that ended this morning is no pause", SettingsLines.pauseState(NOW - 1, NOW))
    }

    @Test
    fun pauseLogLinesNameWhoAndUntilWhen() {
        assertEquals(
            "turned off Leo's watching until a grown-up turns it back on",
            SettingsLines.pauseLogLine("Leo", PAUSE_UNTIL_RESUMED, NOW)
        )
        assertEquals("turned off everyone's watching until midnight", SettingsLines.pauseLogLine(null, NOW + 3_600_000, NOW))
        assertEquals("turned Leo's watching back on", SettingsLines.pauseLogLine("Leo", null, NOW))
    }

    @Test
    fun theThreeSubjectsAreWordedApart() {
        assertEquals("Turn off all watching", SettingsLines.pauseHeading(SettingsLines.PauseFor.Everyone))
        assertEquals("Turn off Leo's watching", SettingsLines.pauseTitle(SettingsLines.PauseFor.Kid("Leo")))
        assertTrue(
            "a screen's pause stops that screen only",
            SettingsLines.pauseBody(SettingsLines.PauseFor.Device("Lounge TV")).contains("Lounge TV only")
        )
    }

    // --- the root's rows -------------------------------------------------

    @Test
    fun playbackNamesQualityOnceWhenTheFacesAgree() {
        assertEquals("Autoplay on · quality auto", SettingsLines.playback(true, null, null))
        assertEquals("Autoplay off · up to 720p", SettingsLines.playback(false, 720, 720))
        assertEquals("a zero ceiling is no ceiling", "Autoplay on · quality auto", SettingsLines.playback(true, 0, null))
    }

    @Test
    fun playbackNamesBothCeilingsWhenTheyDiffer() {
        assertEquals("Autoplay on · TVs 1080p · phones auto", SettingsLines.playback(true, 1080, null))
    }

    @Test
    fun listingUsesTheManifestsWords() {
        assertEquals(
            "3 pinned · dates off · newest first · A to Z",
            SettingsLines.listing(3, false, CHANNEL_LAYOUT_NEWEST, CHANNEL_ORDER_ALPHA)
        )
        assertEquals(
            "Dates on · popular first · most watched",
            SettingsLines.listing(0, true, CHANNEL_LAYOUT_POPULAR, CHANNEL_ORDER_WATCHED)
        )
    }

    @Test
    fun listingLeavesOutWhatItDoesNotKnow() {
        assertEquals("Dates off · random", SettingsLines.listing(0, false, "from-a-newer-build", CHANNEL_ORDER_RANDOM))
    }

    @Test
    fun theScreeningRowNeverRepeatsTheTile() {
        assertEquals("Nothing blocked by you", SettingsLines.screening(false, 0, 0))
        assertEquals("3 videos blocked by you", SettingsLines.screening(false, 9, 3))
        assertEquals("Nothing held for review · 1 video blocked by you", SettingsLines.screening(true, 0, 1))
        assertEquals("4 held for review", SettingsLines.screening(true, 4, 0))
        for (on in listOf(true, false)) for (held in listOf(0, 1, 5)) for (blocked in listOf(0, 1, 7)) {
            val row = SettingsLines.screening(on, held, blocked)
            val tile = SettingsLines.screeningTile(on)
            assertFalse("the row said the tile's word: $row", row.split(" · ").any { it == tile })
            assertFalse("the row said On or Off: $row", Regex("\\b(On|Off)\\b").containsMatchIn(row))
        }
    }

    @Test
    fun theChannelsRowCountsSources() {
        assertEquals("1 source", SettingsLines.channels(1, 0))
        assertEquals("50 sources · 3 with new videos", SettingsLines.channels(50, 3))
    }

    // --- whether the devices agree ---------------------------------------

    @Test
    fun syncVerdictSaysSameWhenItIs() {
        assertEquals(SyncVerdict("Same on every device", InStep.SAME), SettingsLines.syncVerdict(2, true, emptyList(), emptyList()))
    }

    @Test
    fun syncVerdictNamesTheOddOneOut() {
        assertEquals(
            "Different on Lounge TV — it catches up on its own within a few minutes",
            SettingsLines.syncVerdict(3, true, listOf("Lounge TV"), emptyList()).text
        )
        assertEquals(
            "Different on Lounge TV and Kitchen tablet — they catch up on their own within a few minutes",
            SettingsLines.syncVerdict(3, true, listOf("Lounge TV", "Kitchen tablet"), emptyList()).text
        )
        val three = SettingsLines.syncVerdict(4, true, listOf("A", "B", "C"), emptyList())
        assertEquals("Different on 3 devices — they catch up on their own within a few minutes", three.text)
        assertEquals(InStep.DIFFERENT, three.state)
    }

    @Test
    fun syncVerdictSaysWhoDidNotAnswer() {
        assertEquals(
            "Same on every device that answered · Kitchen tablet did not",
            SettingsLines.syncVerdict(3, true, emptyList(), listOf("Kitchen tablet")).text
        )
    }

    @Test
    fun syncVerdictBeforeAnswersAndAlone() {
        assertEquals(InStep.CHECKING, SettingsLines.syncVerdict(2, false, emptyList(), emptyList()).state)
        val alone = SettingsLines.syncVerdict(0, false, emptyList(), emptyList())
        assertEquals(InStep.ALONE, alone.state)
        assertEquals("Nothing to compare with yet — pair a TV or join a hub", alone.text)
    }

    // --- shared words ------------------------------------------------------

    @Test
    fun ratesAreCoresListInOrder() {
        assertEquals(TIME_MULTIPLIERS.sorted(), SettingsLines.rates)
        val withOld = SettingsLines.rateChoices(200)
        assertTrue("a stored 2x stays a chip of its own", 200 in withOld)
        assertEquals(withOld.sorted(), withOld)
        assertEquals(SettingsLines.rates, SettingsLines.rateChoices(100))
        assertEquals("FREE", timeMultiplierLabel(0))
        assertEquals("1.25x", timeMultiplierLabel(125))
        assertEquals("0.5x", timeMultiplierLabel(50))
    }

    @Test
    fun theAgeRangeIsThePhonesPicker() {
        assertEquals(2..16, SettingsLines.KID_AGES)
    }

    @Test
    fun wordsCarryEveryKeyTheConsoleReads() {
        val keys = SettingsLines.words().keys
        listOf(
            "pauseIdle", "pauseTonight", "pauseOpen", "pauseResume", "pauseAction", "familyPauseHelp",
            "grantReach", "rateLabel", "rateHint", "ageHint", "lookLabel", "fingerprintHint"
        ).forEach { assertTrue("words() has no $it", it in keys) }
        assertTrue("no blank word", SettingsLines.words().values.none { it.isBlank() })
    }
}
