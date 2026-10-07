package io.yosemitekids.app

import io.yosemitekids.app.data.CHANNEL_LAYOUT_POPULAR
import io.yosemitekids.app.data.CHANNEL_ORDER_ALPHA
import io.yosemitekids.app.data.ConfigMerge
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.PairingToken
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SettingsScalars
import io.yosemitekids.app.data.Whitelist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The loose `settings` scalars, one row each. The table is what ties the
 * merge's key list, the stamper's diff and copy, the change feed's lines and
 * the collision notice's names together, so these tests are where a scalar
 * added in one place and not the others fails.
 */
class SettingsScalarsTest {

    private val T0 = 1_780_000_000_000L
    private val TOKEN = PairingToken("aa11bb22cc33dd44ee55ff6600112233")

    /**
     * One edit per row that moves that scalar alone. A row with no entry here
     * fails [everyRowHasAMoveInThisTest]: a new scalar is a new line in this
     * map, which is the point.
     */
    private val moves: Map<String, (Whitelist) -> Whitelist> = mapOf(
        "settings.sponsor" to { w -> w.copy(sponsorSkip = !w.sponsorSkip) },
        "settings.autoplay" to { w -> w.copy(autoplayNext = !w.autoplayNext) },
        "settings.suggest" to { w -> w.copy(suggestSimilar = !w.suggestSimilar) },
        "settings.layout" to { w -> w.copy(channelLayout = CHANNEL_LAYOUT_POPULAR) },
        "settings.order" to { w -> w.copy(channelOrder = CHANNEL_ORDER_ALPHA) },
        "settings.listen" to { w -> w.copy(listenPercent = 75) },
        "settings.qualityTv" to { w -> w.copy(qualityTv = 720) },
        "settings.qualityPhone" to { w -> w.copy(qualityPhone = 480) },
        "settings.pageSize" to { w -> w.copy(pageSize = 20) },
        "settings.dates" to { w -> w.copy(showVideoAge = !w.showVideoAge) },
        "settings.zone" to { w -> w.copy(homeZone = "Europe/London") },
        "settings.devices" to { w -> w.copy(deviceProfiles = mapOf(TOKEN to "kid1")) }
    )

    // One kid, so a device can be assigned to someone: an assignment to
    // nobody the family has is scrubbed by the stamper (KidRefs).
    private val base = Whitelist(sources = emptyList(), blockedVideoIds = emptySet(), profiles = listOf(Profile(id = "kid1", name = "Leo")))

    @Test
    fun everyMergedSettingsKeyHasARow() {
        assertEquals(
            ConfigMerge.SETTINGS_KEYS.toSet(),
            SettingsScalars.all.map { it.json }.toSet() - "deviceProfiles"
        )
    }

    @Test
    fun everyRowHasAMoveInThisTest() {
        assertEquals(SettingsScalars.all.map { it.code }.toSet(), moves.keys)
        assertEquals("codes are unique", SettingsScalars.all.size, SettingsScalars.all.map { it.code }.toSet().size)
    }

    @Test
    fun eachScalarAloneIsADifference() {
        SettingsScalars.all.forEach { row ->
            val next = moves.getValue(row.code)(base)
            assertTrue("${row.code} moved and differ() did not see it", SettingsScalars.differ(base, next))
            assertEquals(listOf(row.code), SettingsScalars.moved(base, next).map { it.code })
        }
        assertFalse(SettingsScalars.differ(base, base.copy()))
    }

    @Test
    fun eachScalarSurvivesTheStamper() {
        // The third of the three places a scalar must be named: the copy
        // through in stamped. A row the stamper does not copy is a setting
        // that logs a line and then reverts.
        SettingsScalars.all.forEach { row ->
            val next = moves.getValue(row.code)(base)
            val out = ConfigStamp.stamped(base, base, next, T0, "Dad's phone", "a1b2c3d4").config
            assertEquals("${row.code} did not survive the stamper", row.read(next), row.read(out))
            assertEquals(listOf(row.code), out.sync.log.map { it.code })
        }
    }

    @Test
    fun theNounsAreDescribesWords() {
        val next = base.copy(autoplayNext = false, suggestSimilar = false, showVideoAge = true)
        assertEquals(
            listOf("autoplay", "suggestions", "showing when a video came out"),
            SettingsScalars.nouns(base, next)
        )
    }

    @Test
    fun eachLineSaysWhatItBecame() {
        fun said(code: String) = SettingsScalars.logLines(base, moves.getValue(code)(base)).single().second
        assertEquals("turned autoplay off", said("settings.autoplay"))
        assertEquals("set channel pages to popular first", said("settings.layout"))
        assertEquals("set the channel row order to A to Z", said("settings.order"))
        assertEquals("set listening with the screen locked to 0.75x", said("settings.listen"))
        assertEquals("set TV picture quality to 720p", said("settings.qualityTv"))
        assertEquals("set videos before “Show more” to 20", said("settings.pageSize"))
        assertEquals("turned release dates on", said("settings.dates"))
        assertEquals("set the family's home time zone to Europe/London", said("settings.zone"))
        val back = SettingsScalars.logLines(base.copy(qualityTv = 720, listenPercent = 50), base)
        assertEquals(
            "in the table's order",
            listOf("turned off listening with the screen locked", "set TV picture quality to auto"),
            back.map { it.second }
        )
    }

    @Test
    fun aDeviceLineNamesNoToken() {
        val lines = SettingsScalars.logLines(base, moves.getValue("settings.devices")(base))
        assertEquals(1, lines.size)
        assertFalse("a pairing credential in the change feed", lines.single().second.contains(TOKEN.value))
        assertFalse(lines.single().second.contains("kid1"))
    }

    @Test
    fun aBulkSaveIsOneLine() {
        val next = base.copy(
            sponsorSkip = false, autoplayNext = false, suggestSimilar = false,
            channelOrder = CHANNEL_ORDER_ALPHA, qualityTv = 720
        )
        assertEquals(
            listOf(ConfigStamp.SETTINGS to "changed sponsor skipping, autoplay and 3 more settings"),
            SettingsScalars.logLines(base, next)
        )
        val three = base.copy(sponsorSkip = false, autoplayNext = false, suggestSimilar = false)
        assertEquals("three is still a line each", 3, SettingsScalars.logLines(base, three).size)
    }

    @Test
    fun theCollisionNounsReadTheJsonBlobs() {
        assertEquals(listOf("autoplay"), SettingsScalars.nounsForJson("{\"autoplay\":false}", "{}"))
        assertEquals(
            listOf("autoplay", "TV picture quality"),
            SettingsScalars.nounsForJson("{\"autoplay\":false,\"qualityTv\":720}", "{\"qualityTv\":1080}")
        )
        assertEquals("unreadable is empty, never a guess", emptyList<String>(), SettingsScalars.nounsForJson("{", "{}"))
    }
}
