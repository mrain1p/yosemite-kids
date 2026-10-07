package io.yosemitekids.hub

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.SettingsSurface
import io.yosemitekids.app.data.TimeWindow
import io.yosemitekids.app.data.Whitelist
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The family's clock, reachable from the console and said there.
 *
 * `homeZone` decides every bedtime and every daily limit on the hub, which
 * refuses a kid who has either while it is missing. For a season nothing on
 * the console could set it, nothing on it said a child was refused for want
 * of it, and the kid's day bar was simply absent - a child who could not
 * watch at all drawn as a child with no rules.
 */
class HubHomeZoneTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** A Wednesday afternoon in Los Angeles, the same instant HubTodayTest uses. */
    private val at = 1_788_771_600_000L

    private val bedtime = Limits(
        windows = listOf(TimeWindow(id = "w1", label = "Bedtime", startMin = 19 * 60, endMin = 7 * 60))
    )
    private val leo = Profile(id = "leo00001", name = "Leo", limits = bedtime)
    private val ada = Profile(id = "ada00001", name = "Ada")

    private class World(val dir: File, val store: HubStore, val tokens: HubTokens, val policy: HubPolicy, val index: ChannelIndex)

    private fun world(config: Whitelist): World {
        val dir = tmp.newFolder()
        val store = HubStore(dir)
        store.edit("test", at) { config }
        val index = ChannelIndex(File(dir, "search-index"))
        val policy = HubPolicy(
            store,
            HubUsage(dir, homeZone = { runCatching { store.load().homeZone }.getOrNull() }, now = { at }),
            ScreeningStore(File(dir, "screening.json")),
            index
        ) { at }
        return World(dir, store, HubTokens(dir), policy, index)
    }

    private fun state(w: World): JSONObject =
        JSONObject(HubWeb.state(w.store, w.tokens, "/data", at, w.index, policy = w.policy))

    private fun family(zone: String? = null, vararg kids: Profile) =
        Whitelist(emptyList(), emptySet(), profiles = kids.toList(), homeZone = zone)

    @Test
    fun `a zone named on the console is stored, stamped and in the feed`() {
        val w = world(family(null, leo))
        assertTrue(HubWeb.applyPatch(w.store, "test", at, JSONObject().put("homeZone", "Pacific/Auckland")))
        val stored = w.store.load()
        assertEquals("Pacific/Auckland", stored.homeZone)
        assertTrue("stamped like any loose setting", stored.sync.at.containsKey(ConfigStamp.SETTINGS))
        assertTrue(
            "and in the change feed, naming the zone",
            stored.sync.log.any { it.code == "settings.zone" && it.text == "set the family's home time zone to Pacific/Auckland" }
        )
    }

    @Test
    fun `a zone this hub cannot read is refused and the stored one kept`() {
        val w = world(family("Europe/London", leo))
        val patch = JSONObject().put("homeZone", "Mars/Olympus")
        assertTrue(HubWeb.zoneRefused(patch))
        assertFalse(HubWeb.applyPatch(w.store, "test", at, patch))
        assertEquals("Europe/London", w.store.load().homeZone)
    }

    @Test
    fun `a page cannot clear the zone`() {
        val w = world(family("Europe/London", leo))
        val patch = JSONObject().put("homeZone", JSONObject.NULL)
        assertTrue(HubWeb.zoneRefused(patch))
        assertFalse(HubWeb.applyPatch(w.store, "test", at, patch))
        assertEquals("Europe/London", w.store.load().homeZone)
        assertFalse("an empty name is no zone either", HubWeb.applyPatch(w.store, "test", at, JSONObject().put("homeZone", "")))
        assertEquals("Europe/London", w.store.load().homeZone)
    }

    @Test
    fun `a refused zone does not cost the rest of the patch`() {
        val w = world(family("Europe/London", leo))
        val patch = JSONObject().put("homeZone", "nope").put("sponsorSkip", false)
        assertTrue(HubWeb.zoneRefused(patch))
        assertTrue(HubWeb.applyPatch(w.store, "test", at, patch))
        val stored = w.store.load()
        assertFalse(stored.sponsorSkip)
        assertEquals("Europe/London", stored.homeZone)
    }

    @Test
    fun `a zone that reads is not refused`() {
        assertFalse(HubWeb.zoneRefused(JSONObject().put("homeZone", "America/New_York")))
        assertFalse("a patch that does not name it refuses nothing", HubWeb.zoneRefused(JSONObject().put("sponsorSkip", true)))
    }

    @Test
    fun `the console is told which kid needs a zone, and in what words`() {
        val s = state(world(family(null, leo, ada)))
        val today = s.getJSONObject("today")
        assertTrue(today.getJSONObject(leo.id).getBoolean("needsHomeZone"))
        assertFalse("Ada has no rule that needs a day, and no bar either", today.has(ada.id))
        assertEquals(
            SettingsSurface.homeZoneNeeded(listOf("Leo")),
            s.getJSONObject("hub").getString("homeZoneNeeded")
        )
    }

    @Test
    fun `a paused kid with no zone is still said to need one`() {
        val paused = leo.copy(limits = bedtime.copy(pausedUntilMillis = at + 60 * 60_000L))
        val s = state(world(family(null, paused)))
        assertTrue(s.getJSONObject("today").getJSONObject(leo.id).getBoolean("needsHomeZone"))
    }

    @Test
    fun `nothing is said once a zone is set, and the bar comes back`() {
        val capped = leo.copy(limits = Limits(sessionMinutes = 20, weekdaySessions = 3, weekendSessions = 3))
        val s = state(world(family("Pacific/Auckland", capped)))
        assertEquals("", s.getJSONObject("hub").getString("homeZoneNeeded"))
        val t = s.getJSONObject("today").getJSONObject(leo.id)
        assertTrue(t.has("budgetMinutes"))
        assertFalse(t.has("needsHomeZone"))
    }
}
