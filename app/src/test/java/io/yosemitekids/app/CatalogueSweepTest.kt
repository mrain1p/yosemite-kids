package io.yosemitekids.app

import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.CatalogueQueue
import io.yosemitekids.app.data.CatalogueSpend
import io.yosemitekids.app.data.CatalogueSweep
import io.yosemitekids.app.data.CatalogueSweep.Outcome
import io.yosemitekids.app.data.CatalogueWords
import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.LanClient
import io.yosemitekids.app.data.Screener
import io.yosemitekids.app.data.ScreeningStore
import kotlinx.coroutines.runBlocking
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
 * A phone's share of screening the hub's catalogue, which spends a parent's
 * API balance: when it may, what the hub's answer means, and what one turn
 * does with the call it pays for.
 */
class CatalogueSweepTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val ai = AiConfig(enabled = true, model = "m", rulesVersion = 7)
    private val t = 1_780_000_000_000L
    private val gap = CatalogueQueue.MIN_GAP_MS

    private fun row(id: String, note: String? = null) =
        CatalogueQueue.Row(ChannelIndex.IndexedVideo(id, "Title $id", "Chan", null, 300, "UC1"), note)

    private fun page(
        rows: List<CatalogueQueue.Row> = listOf(row("aaaaaaaaaa1")),
        rulesVersion: Int = 7,
        waiting: Int = rows.size,
        full: Boolean = false,
        hubScreens: Boolean = false
    ) = CatalogueQueue.Page(rulesVersion, waiting, full, hubScreens, 0, rows)

    @Test
    fun beforeRefusesWithoutTheParentsOptIn() {
        assertEquals(Outcome.OFF, CatalogueSweep.before(false, 0L, t, ai, degraded = false))
        assertEquals(Outcome.NOT_READY, CatalogueSweep.before(true, 0L, t, ai.copy(enabled = false), degraded = false))
        assertEquals(Outcome.NOT_READY, CatalogueSweep.before(true, 0L, t, ai.copy(model = ""), degraded = false))
        assertEquals(Outcome.NOT_READY, CatalogueSweep.before(true, 0L, t, ai, degraded = true))
        assertEquals(Outcome.TOO_SOON, CatalogueSweep.before(true, t - gap + 60_000L, t, ai, degraded = false))
        assertNull(CatalogueSweep.before(true, t - gap, t, ai, degraded = false))
        assertNull("a clock that went backwards does not hold the gap shut", CatalogueSweep.before(true, t + gap, t, ai, false))
    }

    @Test
    fun aPageIsScreenedOnlyUnderTheSameRules() {
        assertEquals(Outcome.HUB_SILENT, CatalogueSweep.of(null, ai))
        assertEquals(Outcome.NOT_A_PARENT, CatalogueSweep.of(LanClient.CatalogueReply(403, null), ai))
        assertEquals(Outcome.HUB_OLDER, CatalogueSweep.of(LanClient.CatalogueReply(400, null), ai))
        assertEquals(Outcome.HUB_OLDER, CatalogueSweep.of(LanClient.CatalogueReply(200, null), ai))
        assertEquals(Outcome.HUB_SILENT, CatalogueSweep.of(LanClient.CatalogueReply(503, null), ai))
        assertEquals(Outcome.HUB_SCREENS, CatalogueSweep.of(LanClient.CatalogueReply(200, page(hubScreens = true)), ai))
        assertEquals(Outcome.OUT_OF_STEP, CatalogueSweep.of(LanClient.CatalogueReply(200, page(rulesVersion = 6)), ai))
        assertEquals(Outcome.FULL, CatalogueSweep.of(LanClient.CatalogueReply(200, page(full = true)), ai))
        assertEquals(Outcome.NOTHING_WAITING, CatalogueSweep.of(LanClient.CatalogueReply(200, page(emptyList())), ai))
        assertNull(CatalogueSweep.of(LanClient.CatalogueReply(200, page()), ai))
    }

    @Test
    fun aTurnJudgesThePageOncePushesItAndCountsTheSpend() = runBlocking {
        val rows = (1..30).map { row("v" + it.toString().padStart(10, '0'), if (it == 1) "no slime" else null) }
        var judged: List<CatalogueQueue.Row>? = null
        var pushed: String? = null
        val calls = mutableListOf<CatalogueSpend.Call>()
        var unsent: String? = "stale"
        val outcome = CatalogueSweep.turn(
            rows,
            judge = { asked ->
                judged = asked
                val results = asked.map { AiScreener.Result(it.video.videoId, AiScreener.Verdict.ALLOW, "fine") }
                val entries = CatalogueQueue.entries(results, asked, 7, t)
                Screener.CatalogueBatch(ScreeningStore.toWire(entries), entries.size, AiScreener.Usage(1200, 340))
            },
            push = { pushed = it; true },
            keepUnsent = { unsent = it },
            record = { calls += it },
            now = t
        )
        assertEquals(Outcome.SCREENED, outcome)
        assertEquals(rows, judged)
        assertEquals("no slime", judged!!.first().note)
        val wire = JSONObject(pushed!!)
        assertEquals(30, wire.length())
        assertTrue(wire.keys().asSequence().all { wire.getJSONObject(it).getBoolean("cq") })
        assertEquals(listOf(CatalogueSpend.Call(t, 30, 1200, 340)), calls)
        assertNull("a batch that reached the hub is not kept", unsent)

        // A failed call is counted, and nothing is posted.
        pushed = null
        calls.clear()
        val failed = CatalogueSweep.turn(rows, { null }, { pushed = it; true }, { unsent = it }, { calls += it }, t)
        assertEquals(Outcome.FAILED, failed)
        assertNull(pushed)
        assertEquals(listOf(CatalogueSpend.Call(t, 0, ok = false)), calls)

        // A push that fails keeps the paid-for batch for the next turn.
        CatalogueSweep.turn(
            rows,
            judge = { Screener.CatalogueBatch("{\"x\":1}", 1, null) },
            push = { false },
            keepUnsent = { unsent = it },
            record = {},
            now = t
        )
        assertEquals("{\"x\":1}", unsent)

        // A turn answered from this phone's own store asked nobody: it is
        // posted, and the AI page's count of calls does not move.
        pushed = null
        calls.clear()
        val fromStore = CatalogueSweep.turn(
            rows,
            judge = { Screener.CatalogueBatch("{\"y\":1}", 0, null, called = false) },
            push = { pushed = it; true },
            keepUnsent = { unsent = it },
            record = { calls += it },
            now = t
        )
        assertEquals(Outcome.SCREENED, fromStore)
        assertEquals("{\"y\":1}", pushed)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun theAiPageSaysWhatWaitsAndWhatItCost() {
        val waiting = CatalogueSweep.line(LanClient.CatalogueReply(200, page(emptyList(), waiting = 1234)))
        assertTrue(waiting, waiting.contains("1,234"))
        assertTrue(waiting, waiting.contains("About 42 calls"))
        assertEquals(CatalogueWords.ALL_SCREENED, CatalogueSweep.line(LanClient.CatalogueReply(200, page(emptyList(), waiting = 0))))
        assertEquals(CatalogueWords.HUB_SCREENS, CatalogueSweep.line(LanClient.CatalogueReply(200, page(hubScreens = true))))
        assertEquals(CatalogueWords.NOT_A_PARENT, CatalogueSweep.line(LanClient.CatalogueReply(403, null)))
        assertEquals(CatalogueWords.HUB_OLDER, CatalogueSweep.line(LanClient.CatalogueReply(400, null)))
        assertEquals(CatalogueWords.HUB_SILENT, CatalogueSweep.line(null))
        assertTrue(CatalogueSweep.line(LanClient.CatalogueReply(200, page(full = true))).contains("20,000"))
        val spend = CatalogueWords.spend("This phone", 7, CatalogueSpend.Totals(12, 0, 360, null, null))
        assertEquals("This phone, last 7 days: 12 calls · 360 videos.", spend)
    }
    @Test
    fun aRowThisPhoneAlreadyJudgedIsAnsweredFromItsStoreAndAsksNobody() = runBlocking {
        // A pre-play BLOCK this phone holds and never got to the hub (a
        // whole-store push past the hub's cap is refused). Asked again by
        // title, the AI could answer ALLOW, and the browser would play it.
        val store = ScreeningStore(File(tmp.root, "screening.json"))
        store.putAll(mapOf("aaaaaaaaaa1" to ScreeningStore.Entry(
            verdict = AiScreener.Verdict.BLOCK, reason = "scary", title = "Title", channel = "Chan",
            thumb = null, rulesVersion = 7, at = 1L, deep = true
        )))
        // No key and no reachable provider: a call would fail and answer null.
        val batch = Screener(store).screenCatalogue(ai, emptyList(), listOf(row("aaaaaaaaaa1", "no slime")))!!
        assertFalse("nobody was asked, so the AI page counts no call", batch.called)
        val hub = ScreeningStore(File(tmp.root, "hub.json"))
        assertEquals(1, hub.importJson(batch.json, 7))
        val sent = hub.get("aaaaaaaaaa1")!!
        assertEquals(AiScreener.Verdict.BLOCK, sent.verdict)
        assertTrue("the hub takes it as its lease's answer", sent.catalogue)
    }
}
