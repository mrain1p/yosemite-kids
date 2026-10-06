package io.yosemitekids.app

import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.CatalogueQueue
import io.yosemitekids.app.data.ScreeningStore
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
 * Verdicts are paid for once; losing them re-bills the family. These tests pin
 * the persistence and merge behavior that protects that money: atomic writes,
 * the never-overwrite import rule, the size cap, and writes from separate
 * store instances landing in one file without clobbering each other.
 */
class ScreeningStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun storeFile() = File(tmp.root, "screening.json")

    private fun entry(at: Long = 1L, rv: Int = 1, verdict: AiScreener.Verdict = AiScreener.Verdict.ALLOW) =
        ScreeningStore.Entry(
            verdict = verdict, reason = "r", title = "t", channel = "c",
            thumb = null, rulesVersion = rv, at = at
        )

    @Test
    fun `verdicts survive a reload through a fresh instance`() {
        ScreeningStore(storeFile()).putAll(mapOf("vid1" to entry(), "vid2" to entry(verdict = AiScreener.Verdict.BLOCK)))
        val reread = ScreeningStore(storeFile())
        assertEquals(AiScreener.Verdict.ALLOW, reread.get("vid1")?.verdict)
        assertEquals(AiScreener.Verdict.BLOCK, reread.get("vid2")?.verdict)
    }

    @Test
    fun `persist leaves no temp file behind and survives repeated writes`() {
        val store = ScreeningStore(storeFile())
        store.putAll(mapOf("a" to entry(at = 1)))
        // Second write renames over an existing file — the path that differs per OS.
        store.putAll(mapOf("b" to entry(at = 2)))
        assertNotNull(store.get("a"))
        assertNotNull(store.get("b"))
        assertFalse(File(tmp.root, "screening.json.tmp").exists())
    }

    @Test
    fun `import never overwrites an existing verdict for the same rules`() {
        val store = ScreeningStore(storeFile())
        store.putAll(mapOf("vid" to entry(verdict = AiScreener.Verdict.ALLOW)))
        val peer = ScreeningStore(File(tmp.root, "peer.json"))
        peer.putAll(mapOf("vid" to entry(verdict = AiScreener.Verdict.BLOCK), "new" to entry()))
        val imported = store.importJson(peer.exportJson(1), 1)
        assertEquals(1, imported)
        assertEquals(AiScreener.Verdict.ALLOW, store.get("vid")?.verdict)
        assertNotNull(store.get("new"))
    }

    @Test
    fun `import ignores entries from a different rules version`() {
        val store = ScreeningStore(storeFile())
        val peer = ScreeningStore(File(tmp.root, "peer.json"))
        peer.putAll(mapOf("old" to entry(rv = 1), "cur" to entry(rv = 2)))
        assertEquals(1, store.importJson(peer.exportJson(2), 2))
        assertNull(store.get("old"))
        assertNotNull(store.get("cur"))
    }

    @Test
    fun `cap strips the oldest verdicts once past 5000`() {
        val store = ScreeningStore(storeFile())
        store.putAll((1..5001).associate { "v$it" to entry(at = it.toLong()) })
        assertEquals(4000, store.screenedCount(1))
        assertNull(store.get("v1"))
        assertNotNull(store.get("v5001"))
    }

    @Test
    fun `the catalogue flag round-trips and is absent by default`() {
        // Absent rather than false, so every verdict written before the flag
        // existed keeps its bytes and an older build reading one ignores it.
        val store = ScreeningStore(storeFile())
        store.putAll(mapOf("cq1" to entry().copy(catalogue = true), "feed" to entry(at = 2)))
        val wire = JSONObject(store.exportJson(1))
        assertTrue(wire.getJSONObject("cq1").getBoolean("cq"))
        assertFalse(wire.getJSONObject("feed").has("cq"))
        val reread = ScreeningStore(storeFile())
        assertTrue(reread.get("cq1")!!.catalogue)
        assertFalse(reread.get("feed")!!.catalogue)
        // And toWire is the same bytes for the same entries.
        assertEquals(
            JSONObject(store.exportJson(1)).getJSONObject("cq1").toString(),
            JSONObject(ScreeningStore.toWire(mapOf("cq1" to store.get("cq1")!!))).getJSONObject("cq1").toString()
        )
    }

    @Test
    fun `a store keeps what it was told to`() {
        // The hub keeps far more than a device: its catalogue's verdicts sit
        // beside every phone's. The slack above the keep is a quarter of it.
        val small = ScreeningStore(File(tmp.root, "small.json"), keep = 8)
        small.putAll((1..10).associate { "v$it" to entry(at = it.toLong()) })
        assertEquals("ten is inside the slack of a keep of eight", 10, small.screenedCount(1))
        small.putAll(mapOf("v11" to entry(at = 11)))
        assertEquals(8, small.screenedCount(1))
        assertNull(small.get("v3"))
        assertNotNull(small.get("v4"))
        assertNotNull(small.get("v11"))
        assertTrue(CatalogueQueue.CEILING < ScreeningStore.HUB_KEEP)
    }

    @Test
    fun `devices are not handed catalogue verdicts`() {
        val store = ScreeningStore(storeFile(), keep = ScreeningStore.HUB_KEEP)
        store.putAll(
            (1..3).associate { "cq$it" to entry(at = it.toLong()).copy(catalogue = true) } +
                (1..2).associate { "traded$it" to entry(at = 10L + it) }
        )
        val toDevices = JSONObject(store.exportJson(1, forDevices = true))
        assertEquals(setOf("traded1", "traded2"), toDevices.keys().asSequence().toSet())
        assertEquals(5, JSONObject(store.exportJson(1)).length())
    }

    @Test
    fun `a device pulling from a hub too old to keep its catalogue back adopts none of it`() {
        // What a hub rolled back behind catalogue screening serves: its whole
        // file, the catalogue's lean ALLOWs newer than this device's own.
        val oldHub = ScreeningStore.toWire(
            (1..3).associate { "cq$it" to entry(at = 100L + it).copy(catalogue = true) } +
                mapOf("traded" to entry(at = 50))
        )
        val device = ScreeningStore(storeFile())
        device.putAll(mapOf("mine" to entry(at = 1)))
        assertEquals(1, device.importJson(oldHub, 1, dropCatalogue = true))
        assertNotNull(device.get("traded"))
        assertNull("the hub's catalogue would trim this device's own verdicts away", device.get("cq1"))
        assertNotNull(device.get("mine"))
        // The hub's own import keeps them, as before.
        val hub = ScreeningStore(File(tmp.root, "hub.json"), keep = ScreeningStore.HUB_KEEP)
        assertEquals(4, hub.importJson(oldHub, 1))
    }

    @Test
    fun `a supersede predicate decides only what the old rule would keep`() {
        val store = ScreeningStore(storeFile())
        store.putAll(mapOf("x" to entry(verdict = AiScreener.Verdict.REVIEW)))
        val incoming = ScreeningStore.toWire(
            mapOf("x" to entry(at = 5, verdict = AiScreener.Verdict.ALLOW).copy(catalogue = true))
        )
        assertEquals(0, store.importJson(incoming, 1) { _, _, _ -> false })
        assertEquals(AiScreener.Verdict.REVIEW, store.get("x")?.verdict)
        val asked = mutableListOf<String>()
        assertEquals(1, store.importJson(incoming, 1) { id, _, _ -> asked += id; true })
        assertEquals(AiScreener.Verdict.ALLOW, store.get("x")?.verdict)
        // Never asked about an id nobody holds: the old rule adopts that alone.
        val fresh = ScreeningStore.toWire(mapOf("y" to entry(at = 6)))
        assertEquals(1, store.importJson(fresh, 1) { id, _, _ -> asked += id; false })
        assertEquals(listOf("x"), asked)
    }

    @Test
    fun `concurrent writers through separate instances lose nothing`() {
        // The production shape of the race: the feed screener's putAll on one
        // instance while the LAN server imports through another.
        val a = ScreeningStore(storeFile())
        val b = ScreeningStore(storeFile())
        val t1 = Thread { repeat(50) { i -> a.putAll(mapOf("a$i" to entry(at = i.toLong()))) } }
        val t2 = Thread { repeat(50) { i -> b.putAll(mapOf("b$i" to entry(at = i.toLong()))) } }
        t1.start(); t2.start(); t1.join(); t2.join()
        val reread = ScreeningStore(storeFile())
        repeat(50) { i ->
            assertNotNull("a$i lost", reread.get("a$i"))
            assertNotNull("b$i lost", reread.get("b$i"))
        }
    }
}
