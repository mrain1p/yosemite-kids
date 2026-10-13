package io.yosemitekids.hub

import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The hub's half of `ConfigFile` (guard 108): its store now writes, merges
 * and refuses through the core a device uses, with its own ring and cache
 * hung on the write's hook. These pin what the hub kept of its own through
 * the move - a push that changes nothing is not news, a body that is not a
 * config touches nothing, and a push still rotates the copy it displaces.
 */
class HubConfigFileTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val now = 1_780_000_000_000L

    private var nudges = 0

    private fun store(): HubStore = HubStore(tmp.newFolder("hub"), onChanged = { nudges++ })

    private fun withChannels(vararg ids: String) = Whitelist(
        ids.map { WhitelistEntry(it, "https://www.youtube.com/channel/$it", it, SourceKind.CHANNEL) },
        emptySet()
    )

    private fun slots(store: HubStore): List<File> =
        File(store.dataDir, "versions").listFiles()?.filter { it.name.endsWith(".json") }.orEmpty()

    @Test
    fun aPushThatOnlyMovesUpdatedAtIsWrittenButIsNotNews() {
        val store = store()
        store.edit("The hub", now) { withChannels("UC1") }
        nudges = 0
        val later = JSONObject(store.raw()!!).let { it.put("updatedAt", it.getLong("updatedAt") + 60_000) }
        val outcome = store.merge(later.toString(2), "Dad's phone", now + 60_000)!!
        assertFalse("the same rules are not news", outcome.changed)
        assertEquals("so no device is nudged", 0, nudges)
        assertEquals(later.getLong("updatedAt"), store.updatedAt())
    }

    @Test
    fun aBodyThatIsNotAConfigTouchesNothing() {
        val store = store()
        store.edit("The hub", now) { withChannels("UC1") }
        val before = store.raw()
        assertNull(store.merge("<html>", "a browser", now + 60_000))
        assertEquals(before, store.raw())
        assertFalse(File(store.dataDir, "config.json.unreadable").exists())
    }

    @Test
    fun aPushThatMovesTheRulesKeepsTheCopyItDisplacesInTheRing() {
        val store = store()
        store.edit("The hub", now) { withChannels("UC1") }
        val displaced = store.raw()!!
        val phone = ConfigJson.toJson(
            store.load().let { it.copy(sources = withChannels("UC1", "UC2").sources) }
        )
        // A stamped push: the phone's edit is the hub's own document plus a
        // channel, under a stamp newer than anything the hub minted.
        val stampedPhone = JSONObject(phone).apply {
            val sync = getJSONObject("sync")
            sync.getJSONObject("at").put("src|UC2", now + HubVersions.COALESCE_MS)
            sync.put("docAt", now + HubVersions.COALESCE_MS)
        }.toString(2)
        nudges = 0
        val outcome = store.merge(stampedPhone, "Dad's phone", now + HubVersions.COALESCE_MS)!!
        assertTrue(outcome.changed)
        assertEquals(1, nudges)
        assertEquals(listOf("UC1", "UC2"), store.load().sources.map { it.id })
        assertTrue(
            "the ring holds what the push displaced",
            slots(store).any { ConfigJson.fromJson(it.readText()).sources.map { s -> s.id } == listOf("UC1") }
        )
        assertTrue("and the first slot is those bytes", slots(store).any { it.readText() == displaced })
    }
}
