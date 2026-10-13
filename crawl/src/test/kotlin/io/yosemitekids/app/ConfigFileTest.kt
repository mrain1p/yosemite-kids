package io.yosemitekids.app

import io.yosemitekids.app.data.ConfigFile
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigMerge
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.SyncMeta
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * config.json on disk, for both faces (guard 108).
 *
 * `ConfigStore` on a device and `HubStore` on the hub each kept their own copy
 * of this discipline, and the copies drifted: which bodies are "not a
 * config", what a blank file is, whether damaged bytes survive the write
 * that displaces them, and what a merge that moved only `updatedAt` means.
 * These pin the one copy left, so both faces answer each question the same
 * way.
 */
class ConfigFileTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val T = 1_780_000_000_000L
    private val lock = Any()

    private fun configFile(text: String? = null): ConfigFile {
        val f = File(tmp.root, "config.json")
        text?.let { f.writeText(it) }
        return ConfigFile(f, lock)
    }

    private fun unreadable(): File = File(tmp.root, "config.json.unreadable")

    private fun entry(id: String) =
        WhitelistEntry(id, "https://www.youtube.com/channel/$id", id, SourceKind.CHANNEL)

    /** A sectioned document holding [ids], each stamped at [T], serialized at [updatedAt]. */
    private fun doc(vararg ids: String, updatedAt: Long = T, extraAt: Map<String, Long> = emptyMap()): String {
        val at = ids.associate { ConfigStamp.src(it) to T } + extraAt
        val w = Whitelist(
            sources = ids.map { entry(it) },
            blockedVideoIds = emptySet(),
            sync = SyncMeta(docAt = (at.values + 0L).max(), at = at)
        )
        return JSONObject(ConfigJson.toJson(w)).put("updatedAt", updatedAt).toString(2)
    }

    private fun withKey(json: String, key: String): String {
        val root = JSONObject(json)
        val ai = root.optJSONObject("ai") ?: JSONObject().also { root.put("ai", it) }
        ai.put("apiKey", key)
        return root.toString(2)
    }

    @Test
    fun commitWritesExactlyTheStrippedBytes() {
        val cf = configFile()
        val json = withKey(doc("UC1"), "sk-must-not-land")
        val written = cf.commit(json)
        assertEquals(ConfigJson.stripSecrets(json), cf.file.readText())
        assertEquals("commit answers with what it wrote", written, cf.file.readText())
        assertFalse("a credential reached the file", cf.file.readText().contains("sk-must-not-land"))
        assertFalse(File(tmp.root, "config.json.tmp").exists())
    }

    @Test
    fun damagedBytesAreKeptAsideByTheWriteThatDisplacesThem() {
        val cf = configFile("{not json")
        cf.commit(doc("UC1"))
        assertEquals("{not json", unreadable().readText())
        assertEquals(listOf("UC1"), ConfigJson.fromJson(cf.file.readText()).sources.map { it.id })
    }

    @Test
    fun readableBytesAreNeverCopiedAside() {
        val cf = configFile()
        cf.commit(doc("UC1"))
        cf.commit(doc("UC1", "UC2"))
        assertFalse(unreadable().exists())
    }

    @Test
    fun aBlankFileIsAbsentNotDamaged() {
        val cf = configFile("  \n")
        assertNull(cf.raw())
        assertFalse(ConfigFile.isDamaged(""))
        assertFalse(ConfigFile.isDamaged("  \n"))
        assertFalse(ConfigFile.isDamaged(null))
        assertTrue(ConfigFile.isDamaged("{x"))
        cf.commit(doc("UC1"))
        assertFalse("a blank file is nothing to keep", unreadable().exists())
    }

    @Test
    fun beforeReplaceSeesWhatIsDisplacedAndWhatReplacesIt() {
        val old = doc("UC1")
        val cf = configFile(old)
        val next = withKey(doc("UC1", "UC2"), "sk-must-not-land")
        var seen: Triple<String?, String, String>? = null
        cf.commit(next) { displaced, safe -> seen = Triple(displaced, safe, cf.file.readText()) }
        assertEquals("the hook is handed the bytes it displaces", old, seen!!.first)
        assertEquals("and the stripped bytes that replace them", ConfigJson.stripSecrets(next), seen!!.second)
        assertEquals("and runs while the old document still stands", old, seen!!.third)
    }

    @Test
    fun aHookThatThrowsWritesNothing() {
        val old = doc("UC1")
        val cf = configFile(old)
        assertTrue(runCatching { cf.commit(doc("UC1", "UC2")) { _, _ -> error("no slot for it") } }.isFailure)
        assertEquals(old, cf.file.readText())
    }

    @Test
    fun aBodyThatIsNotAConfigIsRefusedAndNothingIsTouched() {
        val old = doc("UC1")
        val cf = configFile(old)
        val stamp = cf.file.lastModified()
        assertNull(cf.merge("<html>", ""))
        assertNull(cf.merge("{\"entries\": ", ""))
        assertEquals(old, cf.file.readText())
        assertEquals(stamp, cf.file.lastModified())
    }

    @Test
    fun aPushOfWhatWeHoldWritesNothingAndIsNotNews() {
        val held = doc("UC1")
        val cf = configFile(held)
        val m = cf.merge(held, "")!!
        assertNull(m.result.merged)
        assertFalse(m.changed)
        assertEquals(held, cf.file.readText())
    }

    @Test
    fun aMergeThatOnlyMovesUpdatedAtIsWrittenButIsNotNews() {
        val cf = configFile(doc("UC1", updatedAt = T))
        val m = cf.merge(doc("UC1", updatedAt = T + 60_000), "")!!
        assertNotNull("a newer updatedAt is still written", m.result.merged)
        assertFalse("but the same rules and stamps are not news", m.changed)
        assertEquals(T + 60_000, JSONObject(cf.file.readText()).optLong("updatedAt"))
        assertEquals(T + 60_000, cf.updatedAt())
    }

    @Test
    fun aMergeThatLearnsAChannelIsNews() {
        val cf = configFile(doc("UC1"))
        val m = cf.merge(doc("UC1", "UC2"), "")!!
        assertTrue(m.changed)
        assertFalse(m.repaired)
        assertEquals(listOf("UC1", "UC2"), m.after.sources.map { it.id })
        assertEquals(listOf("UC1", "UC2"), ConfigJson.fromJson(cf.file.readText()).sources.map { it.id })
    }

    @Test
    fun aMergeOverADamagedFileAdoptsThePeerAndKeepsTheDamage() {
        val cf = configFile("{x")
        val m = cf.merge(doc("UC1"), "")!!
        assertTrue(m.changed)
        assertTrue(m.repaired)
        assertNull("nothing readable was there before", m.before)
        assertEquals("{x", unreadable().readText())
        assertEquals(listOf("UC1"), ConfigJson.fromJson(cf.file.readText()).sources.map { it.id })
    }

    @Test
    fun aMergeOnAFreshInstallIsNewsAndKeepsNothingAside() {
        val cf = configFile()
        val m = cf.merge(doc("UC1"), "")!!
        assertTrue(m.changed)
        assertFalse(m.repaired)
        assertFalse(unreadable().exists())
    }

    @Test
    fun theKeyTravelsOutOfBandAndNeverLands() {
        val cf = configFile(doc("UC1"))
        val m = cf.merge(withKey(doc("UC1", "UC2"), "sk-from-a-peer"), "")!!
        assertEquals("sk-from-a-peer", m.result.apiKey)
        assertFalse(cf.file.readText().contains("sk-from-a-peer"))
    }

    @Test
    fun movedReadsTheRulesAndTheStampsNeverTheBytes() {
        val w = ConfigJson.fromJson(doc("UC1"))
        assertFalse(ConfigFile.moved(null, null))
        assertTrue("nothing to a document is a move", ConfigFile.moved(null, w))
        assertFalse(
            "the same rules serialized twice are the same document",
            ConfigFile.moved(w, ConfigJson.fromJson(doc("UC1", updatedAt = T + 60_000)))
        )
        assertTrue("an added channel", ConfigFile.moved(w, ConfigJson.fromJson(doc("UC1", "UC2"))))
        assertTrue(
            "a moved stamp with the same rules (the master heartbeat, a tombstone)",
            ConfigFile.moved(w, ConfigJson.fromJson(doc("UC1", extraAt = mapOf(ConfigStamp.MASTER to T + 1))))
        )
        val logged = w.copy(sync = w.sync.copy(log = listOf(ConfigMerge.Change("x", "added a channel", "id1", T))))
        assertFalse("a change-log line alone is not a move: it is in neither hash", ConfigFile.moved(w, logged))
    }

    @Test
    fun updatedAtIsReadWithoutAParse() {
        assertEquals(T, configFile(doc("UC1", updatedAt = T)).updatedAt())
        assertEquals(0L, configFile("{x").updatedAt())
        assertEquals(0L, ConfigFile(File(tmp.root, "absent.json"), lock).updatedAt())
    }
}
