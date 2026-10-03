package io.yosemitekids.hub

import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.Rulings
import io.yosemitekids.app.data.VideoRulings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.HttpURLConnection
import java.net.URL

/**
 * `POST /api/rule`: the console's rulings, decided on the box by the phone's
 * own rule (VideoRulings, guard 87) rather than by the page's arithmetic over
 * a copy of the maps.
 */
class HubRuleTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val admin = "test-admin-token"
    private var clock = 1_780_000_000_000L
    private val v = "abc12345"

    private lateinit var store: HubStore
    private lateinit var tokens: HubTokens
    private lateinit var server: HubServer
    private var port = 0

    @Before
    fun setUp() {
        val dir = tmp.newFolder("hub")
        store = HubStore(dir)
        tokens = HubTokens(dir)
        server = HubServer(store, tokens, 0, admin, dir.absolutePath) { clock }
        port = server.start()
        store.edit("test", clock) {
            it.copy(profiles = listOf(Profile(id = "11111111", name = "Leo"), Profile(id = "22222222", name = "Mia")))
        }
    }

    @After
    fun tearDown() = server.stop()

    private val kids = linkedSetOf("11111111", "22222222")

    @Test
    fun allowingOneKidAFamilyBlockedVideoConvertsTheBlock() {
        store.edit("test", clock) { it.copy(blockedVideoIds = setOf(v)) }
        val expected = VideoRulings.allow(Rulings.of(store.load()), v, setOf("11111111"), kids)
        val session = signIn()!!
        assertEquals("OK", rule(session, JSONObject().put("id", v).put("allow", true).put("kid", "11111111")).getString("why"))

        val after = store.load()
        assertEquals(expected, Rulings.of(after))
        assertFalse("the allow takes effect", after.isBlockedFor(v, "11111111"))
        assertTrue("the block holds for the other kid", after.isBlockedFor(v, "22222222"))
    }

    @Test
    fun aChipFromACachedPageThatSendsNoOnStillFlips() {
        val session = signIn()!!
        val before = Rulings.of(store.load())
        val body = JSONObject().put("id", v).put("allow", false).put("kid", "22222222")
        rule(session, body)
        assertEquals(setOf("22222222"), store.load().blockedFor[v])
        rule(session, body)
        assertEquals(before, Rulings.of(store.load()))
    }

    @Test
    fun aChipThatSaysOnKeepsACoParentsBlockAndATapRepeatedChangesNothing() {
        // Dad blocked the video for Mia on his phone after Mum's page drew
        // her chip unpressed. Mum presses it to block: the hub must keep the
        // block, not flip it off. The same body again changes nothing.
        store.edit("test", clock) { it.copy(blockedFor = mapOf(v to setOf("22222222"))) }
        val session = signIn()!!
        val press = JSONObject().put("id", v).put("allow", false).put("kid", "22222222").put("on", true)
        assertEquals("OK", rule(session, press).getString("why"))
        assertEquals(setOf("22222222"), store.load().blockedFor[v])
        rule(session, press)
        assertEquals(setOf("22222222"), store.load().blockedFor[v])
        rule(session, JSONObject(press.toString()).put("on", false))
        assertFalse("and off takes it off", v in store.load().blockedFor)
    }

    @Test
    fun aFamilyAllowLiftsEveryBlock() {
        store.edit("test", clock) { it.copy(blockedVideoIds = setOf(v), blockedFor = mapOf(v to setOf("11111111"))) }
        val session = signIn()!!
        rule(session, JSONObject().put("id", v).put("allow", true).put("everyone", true))
        val after = store.load()
        assertTrue(v in after.aiAllowedVideoIds)
        assertFalse(v in after.blockedVideoIds)
        assertFalse(v in after.blockedFor)
    }

    @Test
    fun anUnknownKidOrAMalformedIdChangesNothingAndSaysWhy() {
        val session = signIn()!!
        val before = Rulings.of(store.load())
        val ghost = rule(session, JSONObject().put("id", v).put("allow", true).put("kid", "33333333"))
        assertFalse(ghost.getBoolean("ruled"))
        assertEquals("BAD_KID", ghost.getString("why"))
        assertEquals("BAD_KID", rule(session, JSONObject().put("id", v).put("allow", true)).getString("why"))
        val bad = rule(session, JSONObject().put("id", "abc,123").put("allow", true).put("everyone", true))
        assertEquals("BAD_ID", bad.getString("why"))
        assertEquals(before, Rulings.of(store.load()))
    }

    @Test
    fun rulingIsSessionGated() {
        val (code, _) = post("/api/rule", JSONObject().put("id", v).put("allow", true).put("everyone", true).toString(), null)
        assertEquals(401, code)
        assertTrue(store.load().aiAllowedVideoIds.isEmpty())
    }

    @Test
    fun reviewItemsCarryWhatIsInForcePerKid() {
        // A family-blocked video on the blocked pile: every kid is blocked,
        // none allowed, whatever the per-kid map happens to hold - the raw
        // maps are what the console used to draw, and they said "nobody".
        store.edit("test", clock) {
            it.copy(blockedVideoIds = setOf(v), allowedFor = mapOf(v to setOf("11111111")))
        }
        val device = tokens.approve(tokens.startEnrolment("Mum's phone", clock)!!, clock, HubTokens.Kind.PARENT).getOrThrow().value
        post("/verdicts", verdictJson(v), null, device)

        val session = signIn()!!
        val (code, body) = call("/api/state", "GET", null, session, null)
        assertEquals(200, code)
        val review = JSONObject(body).getJSONObject("review")
        val item = review.getJSONArray("blocked").getJSONObject(0)
        assertEquals(v, item.getString("id"))
        assertEquals(setOf("11111111", "22222222"), strings(item.getJSONArray("blockFor")))
        assertEquals(emptySet<String>(), strings(item.getJSONArray("allowFor")))
        assertTrue(item.getBoolean("familyBlocked"))
        assertEquals(io.yosemitekids.app.data.SettingsSurface.RULING_SPLIT_NOTE, review.getString("splitNote"))
    }

    // --- plumbing ---------------------------------------------------------

    private fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }.toSet()

    private fun rule(session: String, body: JSONObject): JSONObject {
        val (code, reply) = post("/api/rule", body.toString(), session)
        assertEquals(200, code)
        return JSONObject(reply)
    }

    /** One AI block verdict in `ScreeningStore`'s wire shape, under the rules the family is on. */
    private fun verdictJson(videoId: String): String =
        JSONObject().put(
            videoId,
            JSONObject()
                .put("v", AiScreener.Verdict.BLOCK.name)
                .put("why", "shouting the whole way through")
                .put("title", "Loud unboxing")
                .put("channel", "SomeChannel")
                .put("rv", store.load().ai.rulesVersion)
                .put("at", clock)
        ).toString()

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

    private fun post(path: String, body: String, session: String?, device: String? = null) =
        call(path, "POST", body, session, device)

    private fun call(path: String, method: String, body: String?, session: String?, device: String?): Pair<Int, String> {
        val c = (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            session?.let { setRequestProperty(HubServer.SESSION_HEADER, it) }
            device?.let { setRequestProperty("X-Token", it) }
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
