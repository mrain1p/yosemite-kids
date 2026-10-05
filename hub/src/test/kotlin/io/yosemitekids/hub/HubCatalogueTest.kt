package io.yosemitekids.hub

import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.CatalogueQueue
import io.yosemitekids.app.data.CatalogueWords
import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * `GET /index-unscreened`, the leases behind it, the answers `POST /verdicts`
 * adopts, and the count the console says.
 *
 * Every case here is about the family's money as much as the browser: a row
 * handed to two phones is paid for twice, an answer refused is paid for
 * again on the next turn, and a row that never stops coming back is a loop
 * on a parent's API balance.
 */
class HubCatalogueTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val admin = "test-admin-token"
    private var clock = 1_780_000_000_000L
    private val rules = 7
    private val ai = AiConfig(enabled = true, model = "m", rulesVersion = rules)

    private lateinit var dir: File
    private lateinit var store: HubStore
    private lateinit var tokens: HubTokens
    private lateinit var index: ChannelIndex
    private lateinit var server: HubServer
    private var port = 0

    @Before
    fun setUp() {
        dir = tmp.newFolder("hub")
        store = HubStore(dir)
        tokens = HubTokens(dir)
        index = ChannelIndex(File(dir, "search-index"))
        server = HubServer(store, tokens, 0, admin, dir.absolutePath, index = index) { clock }
        port = server.start()
    }

    @After
    fun tearDown() = server.stop()

    private fun channel(id: String, note: String? = null) =
        WhitelistEntry(id, "https://www.youtube.com/channel/$id", id, SourceKind.CHANNEL, aiNote = note)

    private fun family(vararg sources: WhitelistEntry, ai: AiConfig = this.ai) {
        store.edit("test", clock) { Whitelist(sources = sources.toList(), blockedVideoIds = emptySet(), ai = ai) }
    }

    /** [n] rows on [source], uploaded by [uploader], newest first, ids `<prefix>NNNN` padded to eleven. */
    private fun rows(source: String, prefix: String, n: Int, uploader: String = source): List<String> {
        val ids = (1..n).map { prefix + it.toString().padStart(11 - prefix.length, '0') }
        index.addVideos(
            source,
            ids.map { ChannelIndex.IndexedVideo(it, "Title $it", uploader, null, 300, source) },
            complete = true
        )
        return ids
    }

    private fun enrol(name: String, kind: HubTokens.Kind = HubTokens.Kind.PARENT): String =
        tokens.approve(tokens.startEnrolment(name, clock)!!, clock, kind).getOrThrow().value

    private fun lease(token: String?, limit: Int? = 30): Pair<Int, String> =
        call("/index-unscreened" + (limit?.let { "?limit=$it" } ?: ""), "GET", null, token)

    private fun page(token: String, limit: Int = 30): CatalogueQueue.Page {
        val (code, body) = lease(token, limit)
        assertEquals(body, 200, code)
        return CatalogueQueue.parse(body) ?: error("not a page: $body")
    }

    private fun ids(p: CatalogueQueue.Page) = p.rows.map { it.video.videoId }

    /** What a phone posts back for [rows]: the catalogue's verdicts, all ALLOW. */
    private fun answers(rows: List<CatalogueQueue.Row>, verdict: AiScreener.Verdict = AiScreener.Verdict.ALLOW) =
        ScreeningStore.toWire(
            CatalogueQueue.entries(rows.map { AiScreener.Result(it.video.videoId, verdict, "r") }, rows, rules, clock)
        )

    private fun merged(body: String, token: String): Int {
        val (code, text) = call("/verdicts", "POST", body, token)
        assertEquals(text, 200, code)
        return JSONObject(text).getInt("merged")
    }

    // --- who is handed rows ------------------------------------------------

    @Test
    fun aParentIsHandedTheRowsNoVerdictCovers() {
        family(channel("UC1"), channel("UC2"))
        val a = rows("UC1", "a", 3)
        val b = rows("UC2", "b", 2)
        val p = page(enrol("Mum's phone"))
        assertEquals(rules, p.rulesVersion)
        assertEquals(5, p.waiting)
        assertEquals("each channel's newest first, channels taking turns", listOf(a[0], b[0], a[1], b[1], a[2]), ids(p))
        assertFalse(p.full)
        assertFalse(p.hubScreens)
    }

    @Test
    fun aTelevisionAndAStrangerAreRefused() {
        family(channel("UC1"))
        rows("UC1", "a", 3)
        val (code, body) = lease(enrol("Living room TV", HubTokens.Kind.DEVICE))
        assertEquals(403, code)
        assertEquals("parents only", JSONObject(body).getString("error"))
        assertEquals(401, lease(null).first)
        assertEquals(405, call("/index-unscreened", "POST", "{}", enrol("Mum's phone")).first)
    }

    @Test
    fun twoParentsAreNeverHandedTheSameRows() {
        family(channel("UC1"))
        rows("UC1", "a", 40)
        val mum = enrol("Mum's phone")
        val dad = enrol("Dad's phone")
        val first = ids(page(mum))
        val second = ids(page(dad))
        assertEquals(30, first.size)
        assertEquals(10, second.size)
        assertTrue(first.intersect(second.toSet()).isEmpty())
        // Unanswered, a lease lapses, and the rows go to whoever asks next.
        clock += CatalogueQueue.LEASE_MS
        assertEquals(first, ids(page(dad)))
    }

    @Test
    fun limitZeroCountsAndLeasesNothing() {
        family(channel("UC1"))
        val a = rows("UC1", "a", 12)
        val mum = enrol("Mum's phone")
        val counted = page(mum, limit = 0)
        assertTrue(counted.rows.isEmpty())
        assertEquals(12, counted.waiting)
        assertEquals(a, ids(page(mum)))
        assertEquals("a limit past a batch is a batch", 200, lease(mum, 999).first)
    }

    // --- what comes back ---------------------------------------------------

    @Test
    fun whatThePhoneSendsBackClearsTheRows() {
        family(channel("UC1"))
        rows("UC1", "a", 40)
        val mum = enrol("Mum's phone")
        val handed = page(mum)
        assertEquals(30, merged(answers(handed.rows), mum))
        val after = page(mum)
        assertEquals(10, after.waiting)
        assertTrue(ids(after).intersect(ids(handed).toSet()).isEmpty())
    }

    @Test
    fun aNoteEditIsRescreenedOnceAndTheAnswerKept() {
        // The loop this closes: the edit makes the held ALLOW stale, the
        // queue lists it, a phone screens it, and the answer used to be
        // refused because a verdict was held - every quarter hour, paid.
        family(channel("UC1", note = "no slime"))
        val x = rows("UC1", "x", 1, uploader = "Chan").single()
        val mum = enrol("Mum's phone")
        val held = feedVerdict(x, "no slime")
        assertEquals(1, merged(held, mum))
        assertTrue("current under its note, nothing waits", ids(page(mum, 0)).isEmpty() && page(mum, 0).waiting == 0)

        family(channel("UC1", note = "no slime or toys"))
        val p = page(mum)
        assertEquals(listOf(x), ids(p))
        assertEquals("no slime or toys", p.rows.single().note)
        assertEquals(1, merged(answers(p.rows), mum))
        // A device still on the old note does not undo it.
        assertEquals(0, merged(feedVerdict(x, "no slime", at = clock + 1), mum))
        assertTrue(ids(page(mum)).isEmpty())
    }

    @Test
    fun anAnswerToNoQuestionIsNotAdoptedOverAHeldVerdict() {
        family(channel("UC1", note = "no slime"))
        val x = rows("UC1", "x", 1, uploader = "Chan").single()
        val mum = enrol("Mum's phone")
        assertEquals(1, merged(feedVerdict(x, "no slime"), mum))
        family(channel("UC1", note = "no slime or toys"))
        // Nobody asked for x: the hub has no lease on it.
        val row = CatalogueQueue.Row(index.loadSource("UC1").single(), "no slime or toys")
        assertEquals(0, merged(answers(listOf(row)), mum))
    }

    @Test
    fun aRowLeasedThreeTimesUnansweredIsSetAsideForADay() {
        family(channel("UC1"))
        val x = rows("UC1", "x", 1).single()
        val mum = enrol("Mum's phone")
        val start = clock
        repeat(CatalogueQueue.MAX_LEASES_PER_DAY) {
            assertEquals(listOf(x), ids(page(mum)))
            clock += CatalogueQueue.LEASE_MS
        }
        val waits = page(mum)
        assertTrue(waits.rows.isEmpty())
        assertEquals(1, waits.waiting)
        assertEquals(1, waits.setAside)
        clock = start + CatalogueQueue.DAY_MS
        assertEquals(listOf(x), ids(page(mum)))
    }

    @Test
    fun theQueueStopsAtTheCeiling() {
        val screening = ScreeningStore(File(dir, "ceiling.json"))
        val ix = ChannelIndex(File(dir, "ceiling-index"))
        val ids = (1..7).map { "c" + it.toString().padStart(10, '0') }
        ix.addVideos("UC1", ids.map { ChannelIndex.IndexedVideo(it, "t", "UC1", null, 300, "UC1") }, complete = true)
        screening.putAll(ids.take(5).associateWith {
            ScreeningStore.Entry(AiScreener.Verdict.ALLOW, "", "", "", null, rules, 1L)
        })
        val c = HubCatalogue(ix, screening, notes = { emptyMap() }, ceiling = 5) { clock }
        val config = Whitelist(listOf(channel("UC1")), emptySet(), ai = ai)
        val p = c.lease(config, "Mum's phone", 30)
        assertTrue(p.full)
        assertTrue(p.rows.isEmpty())
        assertEquals(2, p.waiting)
        assertTrue(c.summary(config).full)
    }

    // --- what the console says --------------------------------------------

    @Test
    fun theConsoleSaysHowManyAreHiddenAndWhoIsScreening() {
        family(channel("UC1"))
        rows("UC1", "a", 40)
        val session = signIn() ?: error("could not sign in")
        val before = catalogueOf(session)
        assertTrue(before.getBoolean("on"))
        assertEquals(40, before.getInt("indexed"))
        assertEquals(40, before.getInt("waiting"))
        assertTrue(before.isNull("volunteer"))
        val lines = before.getJSONArray("lines").let { a -> (0 until a.length()).map { a.getString(it) } }
        assertEquals(listOf(CatalogueWords.hidden(40), CatalogueWords.NOBODY), lines)
        assertEquals(CatalogueWords.short(40), before.getString("line"))

        page(enrol("Mum's phone"))
        val after = catalogueOf(session)
        assertEquals("Mum's phone", after.getJSONObject("volunteer").getString("name"))
        assertEquals(CatalogueWords.volunteer("Mum's phone", 0), after.getJSONArray("lines").getString(1))
    }

    @Test
    fun screeningOffSaysSoAndCountsNothing() {
        family(channel("UC1"), ai = ai.copy(enabled = false))
        rows("UC1", "a", 4)
        val c = catalogueOf(signIn() ?: error("could not sign in"))
        assertFalse(c.getBoolean("on"))
        assertEquals(0, c.getInt("waiting"))
        assertEquals(CatalogueWords.OFF, c.getJSONArray("lines").getString(0))
        assertTrue(c.isNull("line"))
        assertEquals(0, page(enrol("Mum's phone")).waiting)
    }

    // --- helpers -----------------------------------------------------------

    /** A phone's own feed verdict for [id], judged under [note]: not the catalogue's. */
    private fun feedVerdict(id: String, note: String, at: Long = clock) = ScreeningStore.toWire(
        mapOf(
            id to ScreeningStore.Entry(
                AiScreener.Verdict.ALLOW, "fine", "Title $id", "Chan", null, rules, at,
                noteHash = AiScreener.noteHash(note)
            )
        )
    )

    private fun catalogueOf(session: String): JSONObject {
        val (code, body) = call("/api/state", "GET", null, null, session)
        assertEquals(200, code)
        return JSONObject(body).getJSONObject("catalogue")
    }

    private fun signIn(): String? {
        val c = (URL("http://127.0.0.1:$port/login").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        c.outputStream.use { it.write(JSONObject().put("secret", admin).toString().toByteArray()) }
        if (c.responseCode != 200) return null
        return JSONObject(c.inputStream.bufferedReader().readText()).optString("session").ifEmpty { null }
    }

    private fun call(
        path: String,
        method: String,
        body: String?,
        token: String?,
        session: String? = null
    ): Pair<Int, String> {
        val c = (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            token?.let { setRequestProperty("X-Token", it) }
            session?.let { setRequestProperty(HubServer.SESSION_HEADER, it) }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        body?.let { b -> c.outputStream.use { it.write(b.toByteArray()) } }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        return code to text
    }
}
