package io.yosemitekids.app

import io.yosemitekids.app.data.ConfigMerge
import io.yosemitekids.app.data.SyncNotices
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The banner a parent reads after a merge went against their phone. The
 * settings one named nothing ("App settings changed"), the same vagueness the
 * change feed's "changed app settings" had, one door over.
 */
class SyncNoticesTest {

    private fun settings(mine: String, theirs: String) =
        ConfigMerge.Collision(unit = "settings", code = "settings", mine = mine, mineAt = 1L, theirs = theirs, theirsAt = 2L)

    @Test
    fun aSettingsCollisionNamesTheSettings() {
        assertEquals(
            "Autoplay and TV picture quality changed (Dad's phone). Your version was replaced.",
            SyncNotices.describe(settings("{\"autoplay\":false,\"qualityTv\":720}", "{}"), "Dad's phone").text
        )
    }

    @Test
    fun aSettingsCollisionItCannotReadKeepsTheGeneralSentence() {
        assertEquals(
            "App settings changed. Your version was replaced.",
            SyncNotices.describe(settings("not json", "{}"), null).text
        )
    }
}
