package io.yosemitekids.hub

import io.yosemitekids.app.data.ChannelIndex

import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.BackupFile
import io.yosemitekids.app.data.EnrolmentToken
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.SyncMeta
import io.yosemitekids.app.data.WatchStateWire
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The hub over real HTTP.
 *
 * Driven through a socket rather than by calling the handlers, because the
 * things most likely to be wrong are at that boundary: status codes, the
 * shape of a body, whether an unauthenticated caller is actually refused.
 */
class HubServerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val T = 1_780_000_000_000L
    private val ADMIN = "test-admin-token"

    private lateinit var store: HubStore
    private lateinit var tokens: HubTokens
    private lateinit var server: HubServer
    private lateinit var index: ChannelIndex
    private var port = 0

    @Before
    fun setUp() {
        val dir = tmp.newFolder("data")
        store = HubStore(dir)
        tokens = HubTokens(dir)
        index = ChannelIndex(File(dir, "search-index"))
        server = HubServer(store, tokens, 0, ADMIN, index = index) { T }
        port = server.start()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun entry(id: String) = WhitelistEntry(
        id = id,
        url = "https://www.youtube.com/channel/$id",
        label = id,
        kind = SourceKind.CHANNEL
    )

    private fun config(vararg ids: String, at: Long = T) = ConfigJson.toJson(
        Whitelist(
            sources = ids.map { entry(it) },
            blockedVideoIds = emptySet(),
            sync = SyncMeta(docAt = at, at = ids.associate { ConfigStamp.src(it) to at })
        )
    )

    private fun call(
        path: String,
        method: String = "GET",
        token: String? = null,
        body: String? = null
    ): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        token?.let { c.setRequestProperty("X-Token", it) }
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        c.disconnect()
        return code to text
    }

    private fun callAdmin(path: String, body: String): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.setRequestProperty("X-Admin-Token", ADMIN)
        c.doOutput = true
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        c.disconnect()
        return code to text
    }

    /** Enrol a device the way a real one would, and return its token. */
    private fun enrolled(name: String = "Living Room TV"): String {
        val (code, body) = call("/enrol", "POST", body = JSONObject().put("name", name).toString())
        assertEquals(200, code)
        val c = JSONObject(body).getString("code")
        val (ac, ab) = callAdmin("/approve", JSONObject().put("code", c).toString())
        assertEquals(200, ac)
        return JSONObject(ab).getString("token")
    }

    // --- the gate -------------------------------------------------------

    @Test
    fun anUnknownCallerReachesNothing() {
        // The hub holds a family's whole configuration. Everything except
        // asking to join is behind a token.
        listOf("/status", "/config").forEach { path ->
            assertEquals("$path must refuse an unknown caller", 401, call(path).first)
        }
        assertEquals(401, call("/config", "POST", body = config("UCaaa")).first)
    }

    @Test
    fun aRevokedDeviceStopsBeingAbleToRead() {
        val token = enrolled()
        assertEquals(200, call("/status", token = token).first)
        tokens.revoke(EnrolmentToken(token))
        assertEquals(401, call("/status", token = token).first)
    }

    @Test
    fun healthNeedsNoTokenSoAContainerCanBeProbed() {
        assertEquals(200, call("/health").first)
    }

    // --- the wire contract ----------------------------------------------

    @Test
    fun statusCarriesExactlyTheKeysTheAppReads() {
        // These names are read by LanClient.fullStatus in :app. The hub cannot
        // depend on :app to check that, so the contract is pinned here by
        // name — if either side renames one, this fails rather than the app
        // quietly treating the hub as a pre-merge peer forever.
        val (code, body) = call("/status", token = enrolled())
        assertEquals(200, code)
        val json = JSONObject(body)
        listOf("hash", "updatedAt", "syncV", "syncHash").forEach {
            assertTrue("/status must carry '$it' — LanClient.fullStatus reads it", json.has(it))
        }
    }

    @Test
    fun advertisingSyncVIsWhatMakesTheHubAMergePeer() {
        // Without syncV the app classes a peer as pre-merge and push-only, so
        // the hub would receive config and never contribute any.
        val json = JSONObject(call("/status", token = enrolled()).second)
        assertEquals(SyncMeta.VERSION, json.getInt("syncV"))
    }

    // --- config ---------------------------------------------------------

    @Test
    fun aFreshHubHasNoConfigToServe() {
        assertEquals(404, call("/config", token = enrolled()).first)
    }

    @Test
    fun aPushedConfigComesBackOnGet() {
        val token = enrolled()
        assertEquals(200, call("/config", "POST", token, config("UCaaa")).first)

        val (code, body) = call("/config", token = token)
        assertEquals(200, code)
        assertEquals(listOf("UCaaa"), ConfigJson.fromJson(body).sources.map { it.id })
    }

    @Test
    fun twoDevicesPushingDifferentChannelsBothSurvive() {
        // The reason the hub exists in this shape at all: it merges rather
        // than storing whichever push landed last.
        val a = enrolled("Dad's phone")
        val b = enrolled("Mum's phone")
        call("/config", "POST", a, config("UCdad", at = T + 1))
        call("/config", "POST", b, config("UCmum", at = T + 2))

        val held = ConfigJson.fromJson(call("/config", token = a).second)
        assertEquals(setOf("UCdad", "UCmum"), held.sources.map { it.id }.toSet())
    }

    @Test
    fun aPushReportsWhetherAnythingWasLearned() {
        val token = enrolled()
        val first = JSONObject(call("/config", "POST", token, config("UCaaa")).second)
        assertTrue("the first push is new", first.getBoolean("changed"))

        val again = JSONObject(call("/config", "POST", token, config("UCaaa")).second)
        assertFalse("re-pushing the same config changes nothing", again.getBoolean("changed"))
    }

    @Test
    fun aPushTellsAPeerWhenItIsBehind() {
        val token = enrolled()
        call("/config", "POST", token, config("UCaaa", "UCbbb"))
        // A device that only knows one of them should be told to come back.
        val body = JSONObject(call("/config", "POST", token, config("UCaaa")).second)
        assertTrue("the peer is missing a channel the hub holds", body.getBoolean("peerBehind"))
    }

    @Test
    fun garbageIsRefusedAndChangesNothing() {
        val token = enrolled()
        call("/config", "POST", token, config("UCaaa"))
        assertEquals(400, call("/config", "POST", token, "{{{ not json").first)
        assertEquals(
            "a refused push must leave the config untouched",
            listOf("UCaaa"),
            ConfigJson.fromJson(call("/config", token = token).second).sources.map { it.id }
        )
    }


    @Test
    fun theHashStillMatchesWhenThePushCarriedAnApiKey() {
        // The test above was passing trivially: its fixture carries no API
        // key, so the one field the hub actually removes was never in play.
        // With a key present the hub serves and hashes a config that differs
        // from the one it was sent — which is correct, and is exactly the
        // case that has to stay self-consistent.
        val token = enrolled()
        val withKey = ConfigJson.toJson(
            Whitelist(
                sources = listOf(entry("UCaaa")),
                blockedVideoIds = emptySet(),
                ai = AiConfig(enabled = true, model = "m", apiKey = "sk-never"),
                sync = SyncMeta(docAt = T, at = mapOf(ConfigStamp.src("UCaaa") to T))
            )
        )
        call("/config", "POST", token, withKey)

        val status = JSONObject(call("/status", token = token).second)
        val served = ConfigJson.fromJson(call("/config", token = token).second)
        assertEquals(ConfigJson.fingerprint(served), status.getString("hash"))

        // And that hash is precisely what a phone holding the key computes
        // with includeSecrets = false. This is the wire half of the
        // agreement ConfigSecretlessTest pins locally; if it breaks, the hub
        // reads as out of sync forever and the reconcile never rests.
        val onThePhone = ConfigJson.fromJson(withKey)
        assertEquals(
            ConfigJson.fingerprint(onThePhone, includeSecrets = false),
            status.getString("hash")
        )
    }
    @Test
    fun theHashInAStatusMatchesTheConfigItServes() {
        // If these ever disagree, every device decides it is out of sync with
        // the hub on every sweep and pushes forever.
        val token = enrolled()
        call("/config", "POST", token, config("UCaaa"))
        val status = JSONObject(call("/status", token = token).second)
        val served = ConfigJson.fromJson(call("/config", token = token).second)
        assertEquals(ConfigJson.fingerprint(served), status.getString("hash"))
    }

    // --- secrets --------------------------------------------------------

    @Test
    fun anApiKeyInAPushNeverReachesTheHubsDisk() {
        val token = enrolled()
        val withKey = ConfigJson.toJson(
            Whitelist(
                sources = listOf(entry("UCaaa")),
                blockedVideoIds = emptySet(),
                ai = io.yosemitekids.app.data.AiConfig(model = "m", apiKey = "sk-must-not-land"),
                sync = SyncMeta(at = mapOf(ConfigStamp.src("UCaaa") to T))
            )
        )
        call("/config", "POST", token, withKey)

        val onDisk = File(tmp.root, "data/config.json").readText()
        assertFalse("a credential must never reach the hub's volume", onDisk.contains("sk-must-not-land"))
        assertTrue("but the config it arrived with must", onDisk.contains("UCaaa"))
    }

    @Test
    fun anOversizedBodyIsRefusedRatherThanRead() {
        // The server answers 413 from the Content-Length alone and never reads
        // the megabytes — which is the point, since this faces the network. The
        // client then fails mid-write, so either outcome is the refusal
        // working; what must not happen is the body being swallowed and stored.
        val token = enrolled()
        call("/config", "POST", token, config("UCaaa"))
        val huge = "x".repeat(2 * 1024 * 1024)

        val refused = runCatching { call("/config", "POST", token, huge) }
            .fold({ it.first == 413 }, { true })
        assertTrue("an oversized body must be refused", refused)
        assertEquals(
            "and must not disturb what is stored",
            listOf("UCaaa"),
            ConfigJson.fromJson(call("/config", token = token).second).sources.map { it.id }
        )
    }

    // --- enrolment ------------------------------------------------------

    @Test
    fun enrolmentNeedsNoTokenButGrantsNothingOnItsOwn() {
        val (code, body) = call("/enrol", "POST", body = JSONObject().put("name", "New TV").toString())
        assertEquals(200, code)
        val issued = JSONObject(body).getString("code")
        assertEquals(HubTokens.CODE_LENGTH, issued.length)
        // Holding a code is not being paired. A human still has to approve it.
        assertEquals(401, call("/status").first)
        assertTrue(tokens.devices().isEmpty())
    }

    @Test
    fun twoEnrolmentsGetDifferentCodes() {
        val a = JSONObject(call("/enrol", "POST", body = "{}").second).getString("code")
        val b = JSONObject(call("/enrol", "POST", body = "{}").second).getString("code")
        assertNotEquals(a, b)
    }

    // --- the admin gate -------------------------------------------------

    @Test
    fun approvingNeedsTheAdminSecret() {
        // The device code proves someone is standing at the device. The admin
        // token proves they are entitled to add one. Neither alone is enough,
        // and this is the half an attacker on the network would not have.
        val body = JSONObject(call("/enrol", "POST", body = "{}").second)
        val code = body.getString("code")

        val c = URL("http://127.0.0.1:$port/approve").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.setRequestProperty("X-Admin-Token", "not-the-admin-token")
        c.doOutput = true
        c.outputStream.use { it.write(JSONObject().put("code", code).toString().toByteArray()) }
        assertEquals(401, c.responseCode)
        c.disconnect()

        assertTrue("a refused approval must enrol nothing", tokens.devices().isEmpty())
    }

    @Test
    fun approvingWithNoAdminHeaderAtAllIsRefused() {
        val code = JSONObject(call("/enrol", "POST", body = "{}").second).getString("code")
        assertEquals(401, call("/approve", "POST", body = JSONObject().put("code", code).toString()).first)
    }

    @Test
    fun thePendingListIsAdminOnly() {
        // It names the devices asking to join and their live codes — handing
        // that to an unauthenticated caller would hand them enrolment itself.
        call("/enrol", "POST", body = JSONObject().put("name", "Kitchen tablet").toString())
        assertEquals(401, call("/pending").first)
    }

    @Test
    fun anAdminSeesWhatIsWaiting() {
        call("/enrol", "POST", body = JSONObject().put("name", "Kitchen tablet").toString())
        val c = URL("http://127.0.0.1:$port/pending").openConnection() as HttpURLConnection
        c.setRequestProperty("X-Admin-Token", ADMIN)
        val text = c.inputStream.bufferedReader().readText()
        c.disconnect()
        val arr = JSONObject(text).getJSONArray("pending")
        assertEquals(1, arr.length())
        assertEquals("Kitchen tablet", arr.getJSONObject(0).getString("name"))
    }

    @Test
    fun aWrongCodeFromAnAdminSaysWhy() {
        call("/enrol", "POST", body = "{}")
        val (code, body) = callAdmin("/approve", JSONObject().put("code", "WRONGCOD").toString())
        assertEquals(409, code)
        assertEquals("UNKNOWN_CODE", JSONObject(body).getString("refused"))
    }

    // --- the search index ------------------------------------------------

    private fun vids(sourceId: String, vararg ids: String) = ids.map {
        ChannelIndex.IndexedVideo(
            videoId = it, title = "t $it", channelName = "c",
            thumbnailUrl = null, durationSeconds = 60, sourceId = sourceId
        )
    }

    private fun get(path: String, token: String?, headers: Map<String, String>): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = "GET"
        token?.let { c.setRequestProperty("X-Token", it) }
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        c.disconnect()
        return code to text
    }

    @Test
    fun statusNamesTheHubByItsSelfTokenAndKind() {
        // LanClient.fullStatus reads both: 'token' backfills PairedDevice.id,
        // 'kind' is what the settings screens badge by.
        val json = JSONObject(call("/status", token = enrolled()).second)
        assertEquals(tokens.selfToken().value, json.getString("token"))
        assertEquals("hub", json.getString("kind"))
    }

    @Test
    fun theIndexIsBehindTheSameTokenAsEverythingElse() {
        assertEquals(401, call("/index-status").first)
        assertEquals(401, call("/index?source=UCaaa").first)
    }

    @Test
    fun theIndexIsServedInTheDeviceWireFormat() {
        val token = enrolled()
        assertEquals("{}", call("/index-status", token = token).second)
        index.addVideos("UCaaa", vids("UCaaa", "v1", "v2"), complete = true)
        assertEquals(index.statusJson(), call("/index-status", token = token).second)
        val (code, body) = call("/index?source=UCaaa", token = token)
        assertEquals(200, code)
        assertEquals(index.exportSourceWithState("UCaaa"), body)
        assertEquals(404, call("/index?source=UCzzz", token = token).first)
        assertEquals(400, call("/index?source=..%2Fetc", token = token).first)
        // A channel added by its link keeps the link's form as its id.
        index.addVideos("@handle", vids("@handle", "v3"), complete = true)
        assertEquals(index.exportSourceWithState("@handle"), call("/index?source=%40handle", token = token).second)
        assertEquals(400, call("/index", token = token).first)
    }

    @Test
    fun theHubTakesNobodysCopyOfTheIndex() {
        // A device that could POST here could truncate a source the hub had
        // crawled further. The device side has this route; the hub must not.
        assertEquals(405, call("/index?source=UCaaa", "POST", enrolled(), "{}").first)
    }

    @Test
    fun aPullArmsTheHubAndAPlainStatusReadDoesNot() {
        val token = enrolled()
        call("/index-status", token = token)
        assertFalse("comparing before a push is not pulling", tokens.armed(T))
        get("/index-status", token, mapOf("X-Index-Pull" to "1"))
        assertTrue(tokens.armed(T))
        assertTrue(tokens.armed(T + HubTokens.ARM_WINDOW_MS))
        assertFalse("a day without a pull disarms", tokens.armed(T + HubTokens.ARM_WINDOW_MS + 1))
    }

    @Test
    fun anUnknownCallersPullArmsNothing() {
        assertEquals(401, get("/index-status", "not-a-token", mapOf("X-Index-Pull" to "1")).first)
        assertFalse(tokens.armed(T))
    }

    // --- routes the hub does not have -------------------------------------

    @Test
    fun aDeviceRouteTheHubDoesNotHaveIsA404AndNotThePage() {
        // THE property. "/" is registered last and answers anything unclaimed
        // with the admin page, so a phone sweeping /watchstate, /verdicts and
        // /stats across every peer got 200 and a page of HTML from the hub:
        // the mergers parsed it to nothing and StatsCache wrote index.html
        // into files/stats_cache/ on every sweep, for ever. Nothing failed,
        // because a 200 is a success. (/watchstate has since been answered.)
        val token = enrolled()
        val (code, body) = call("/stats", token = token)
        assertEquals(404, code)
        assertFalse("a 404 that carries the page is the bug, not the fix", body.contains("<html"))
        assertTrue("and it is JSON, like every other refusal here", body.trimStart().startsWith("{"))
    }

    @Test
    fun everyDeviceOnlyRouteRefusesRatherThanRendering() {
        // The whole list, because the one that matters is whichever one a
        // future build of the app starts calling.
        val token = enrolled()
        HubServer.DEVICE_ONLY.forEach { path ->
            val (code, body) = call(path, token = token)
            assertEquals("$path must not be answered with the page", 404, code)
            assertFalse(path, body.contains("<html"))
        }
    }

    @Test
    fun watchstateIsAnsweredOnlyToAnEnrolledToken() {
        assertEquals(401, call("/watchstate").first)
        val (code, body) = call("/watchstate", token = enrolled())
        assertEquals(200, code)
        assertTrue("the hub speaks the devices' wire", WatchStateWire.decode(body) != null)
    }

    @Test
    fun watchstateLeftDeviceOnly() {
        assertFalse("/watchstate" in HubServer.DEVICE_ONLY)
    }

    @Test
    fun watchstateTakesItsOwnCap() {
        // A family's whole watch state is the one device body that can honestly
        // pass the megabyte every other route stops at.
        val token = enrolled()
        val pad = { n: Int -> JSONObject().put("pad", "x".repeat(n)).toString() }
        assertEquals(200, call("/watchstate", "POST", token, pad(2 * 1024 * 1024)).first)
        val refused = runCatching { call("/watchstate", "POST", token, pad(WatchStateWire.MAX_BODY_BYTES + 1)) }
            .fold({ it.first == 413 }, { true })
        assertTrue("past the wire's own cap is still refused", refused)
        val configRefused = runCatching { call("/config", "POST", token, "x".repeat(1024 * 1024 + 1)) }
            .fold({ it.first == 413 }, { true })
        assertTrue("and every other route keeps its megabyte", configRefused)
    }

    @Test
    fun aParentsTypoStillLandsOnTheAdminPage() {
        // The control. Without it the guard above would also pass if the
        // catch-all had simply been turned into a blanket 404, which would
        // send a parent who typed /kids to a status code instead of the GUI.
        val (code, body) = call("/kids")
        assertEquals(200, code)
        assertTrue(body.contains("Yosemite Kids hub"))
    }

    // --- the installable shell -------------------------------------------

    /** Status, Content-Type + Cache-Control, and the raw bytes. */
    private fun bytes(path: String): Triple<Int, String, ByteArray> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        val code = c.responseCode
        val meta = c.getHeaderField("Content-Type").orEmpty() + "|" + c.getHeaderField("Cache-Control").orEmpty()
        val body = (if (code in 200..299) c.inputStream else c.errorStream)?.readBytes() ?: ByteArray(0)
        c.disconnect()
        return Triple(code, meta, body)
    }

    private val pngMagic = listOf<Byte>(-119, 80, 78, 71)

    @Test
    fun theAppShellIsInstallable() {
        // No token: a browser fetches the manifest and the icons before any
        // session exists. They carry no family data, which is what makes
        // serving them unauthenticated safe.
        val (code, meta, body) = bytes("/manifest.webmanifest")
        assertEquals(200, code)
        assertTrue(meta, meta.contains("application/manifest+json"))
        val m = JSONObject(String(body, Charsets.UTF_8))
        assertEquals("standalone", m.getString("display"))
        assertEquals("/", m.getString("start_url"))
        assertEquals("/", m.getString("scope"))
    }

    @Test
    fun everyIconTheManifestNamesIsServedAndIsAPng() {
        val icons = JSONObject(String(bytes("/manifest.webmanifest").third, Charsets.UTF_8)).getJSONArray("icons")
        val sizes = (0 until icons.length()).map { icons.getJSONObject(it).getString("sizes") }
        // Chrome offers no install without an icon of at least 192, and
        // Android crops the launcher icon unless one is declared maskable.
        assertTrue(sizes.toString(), sizes.any { it.startsWith("192") })
        assertTrue(sizes.toString(), sizes.any { it.startsWith("512") })
        assertTrue(
            "one icon must be purpose=maskable",
            (0 until icons.length()).any { icons.getJSONObject(it).optString("purpose") == "maskable" }
        )
        for (i in 0 until icons.length()) {
            val src = icons.getJSONObject(i).getString("src")
            val (code, meta, body) = bytes(src)
            assertEquals("$src must be served", 200, code)
            assertTrue(meta, meta.contains("image/png"))
            // The magic bytes, not the status: "/" answers a path it does
            // not know with the page's HTML and a 200, so a renamed icon
            // would pass a status check while the app stopped installing.
            assertEquals("$src is not a PNG", pngMagic, body.take(4))
        }
        val (appleCode, appleMeta, appleBody) = bytes("/apple-touch-icon.png")
        assertEquals("iOS reads this one and never the manifest", 200, appleCode)
        assertTrue(appleMeta, appleMeta.contains("image/png"))
        assertEquals(pngMagic, appleBody.take(4))
    }

    @Test
    fun theServiceWorkerIsServedUncachedAndCachesOnlyTheShell() {
        val (code, meta, body) = bytes("/sw.js")
        assertEquals(200, code)
        assertTrue(meta, meta.contains("text/javascript"))
        // A browser holding yesterday's worker serves yesterday's shell long
        // after the container was rebuilt, and the usual cure is uninstalling.
        assertTrue(meta, meta.contains("no-cache"))
        val js = String(body, Charsets.UTF_8)
        assertTrue("the worker must pass through anything outside SHELL", js.contains("SHELL.indexOf(url.pathname) === -1"))
        // Cache Storage outlives the session and the sign-out. Guard 19 says
        // the same thing about the source; this says it about what is served.
        assertFalse("no family route may be cached", js.contains("\"/api"))
    }

    @Test
    fun theStaticAssetsAnswerNothingButAGet() {
        listOf("/manifest.webmanifest", "/sw.js", "/icon-192.png").forEach {
            assertEquals("$it must be GET-only", 405, call(it, "POST", body = "{}").first)
        }
    }

    // --- the admin password ----------------------------------------------

    /** POST with arbitrary headers, returning status, body and any Set-Cookie. */
    private fun post(
        path: String,
        body: String,
        headers: Map<String, String> = emptyMap()
    ): Triple<Int, String, String?> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        c.doOutput = true
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        val cookie = c.getHeaderField("Set-Cookie")
        c.disconnect()
        return Triple(code, text, cookie)
    }

    private fun setPassword(current: String, next: String, session: String? = null) =
        post(
            "/password",
            JSONObject().put("current", current).put("next", next).toString(),
            if (session == null) emptyMap() else mapOf(HubServer.SESSION_HEADER to session)
        )

    /** The session /login hands back in its body — a header from then on, never a cookie. */
    private fun session(secret: String): String {
        val (code, body, cookie) = post("/login", JSONObject().put("secret", secret).toString())
        assertEquals(200, code)
        assertEquals("a cookie is a credential the browser attaches on its own", null, cookie)
        return JSONObject(body).getString("session")
    }

    @Test
    fun `setup says whether the hub is claimed, and carries nothing else`() {
        val (code, body) = call("/setup")
        assertEquals("no token: a browser reads this before it can have one", 200, code)
        val json = JSONObject(body)
        // Exactly one key, so nobody later adds the device count to a route
        // that answers an unauthenticated stranger.
        assertEquals(setOf("password"), json.keySet())
        assertFalse(json.getBoolean("password"))

        setPassword(ADMIN, "a good password")
        assertTrue(JSONObject(call("/setup").second).getBoolean("password"))
    }

    @Test
    fun approveIsThrottledLikeEverythingElse() {
        // The hole this design closes. /approve checked the header itself,
        // with no rate limit at all: an unmetered guessing oracle, four
        // threads wide, and a processor exhaustion attack once a key
        // derivation sits behind it.
        val code = JSONObject(call("/enrol", "POST", body = JSONObject().put("name", "TV").toString()).second)
            .getString("code")
        repeat(HubSessions.MAX_ATTEMPTS) { attempt ->
            val refused = post(
                "/approve",
                JSONObject().put("code", code).toString(),
                mapOf("X-Admin-Token" to "wrong-guess-$attempt")
            )
            assertEquals("guess $attempt", 401, refused.first)
        }
        // Now every further guess is refused with a wait rather than a "no",
        // which it would not have been before: this route had no counter of
        // its own at all.
        val (after, _) = post(
            "/approve",
            JSONObject().put("code", code).toString(),
            mapOf("X-Admin-Token" to "one guess too many")
        )
        assertEquals(429, after)
    }

    @Test
    fun theRecoveryTokenIsTheWayBackInWhileTheLockoutHolds() {
        // The gate used to answer 429 before it looked at the secret at all,
        // which made the exemption HubTokens.verifyAdminSecret documents
        // (`allowPassword`) unreachable: the one credential meant to survive
        // a lockout was never compared. Anyone who merely wanted a family
        // shut out of their own hub had only to keep failing, for ever, and
        // the way back was the container log.
        setPassword(ADMIN, "a good password")
        repeat(HubSessions.MAX_ATTEMPTS) {
            assertEquals("guess $it", 401, post("/login", JSONObject().put("secret", "guess-$it").toString()).first)
        }

        // The throttle is not weakened. Under lockout the password is not
        // derived at all, so it is refused whether it is wrong OR right.
        assertEquals(429, post("/login", JSONObject().put("secret", "one guess too many").toString()).first)
        assertEquals(
            "a correct password must still wait out the lockout",
            429, post("/login", JSONObject().put("secret", "a good password").toString()).first
        )

        // And the recovery token gets in, which is what it is for. 96 bits of
        // hex gain nothing from a rate limit, and it is one constant-time
        // byte compare with no derivation behind it.
        assertEquals(200, post("/login", JSONObject().put("secret", ADMIN).toString()).first)

        // Signing in clears the record, so the parent has their password back.
        assertEquals(200, post("/login", JSONObject().put("secret", "a good password").toString()).first)
    }

    @Test
    fun loginTakesThePasswordOrTheRecoveryToken() {
        assertEquals(200, post("/login", JSONObject().put("secret", ADMIN).toString()).first)
        setPassword(ADMIN, "a good password")
        assertEquals(200, post("/login", JSONObject().put("secret", "a good password").toString()).first)
        assertEquals("the recovery token still signs in", 200, post("/login", JSONObject().put("secret", ADMIN).toString()).first)
        assertEquals(401, post("/login", JSONObject().put("secret", "a bad password").toString()).first)
        // A page cached by the service worker still sends the old key name.
        assertEquals(200, post("/login", JSONObject().put("token", "a good password").toString()).first)
    }

    @Test
    fun changingThePasswordTakesEffectWithoutARestart() {
        // The server is handed the ENVIRONMENT token, not the resolved one,
        // and reads the rest through HubTokens on every call. Capturing the
        // credential by value at boot is the regression this catches.
        setPassword(ADMIN, "the first password")
        assertEquals(200, post("/login", JSONObject().put("secret", "the first password").toString()).first)
        setPassword("the first password", "the second password")
        assertEquals(200, post("/login", JSONObject().put("secret", "the second password").toString()).first)
        assertEquals(401, post("/login", JSONObject().put("secret", "the first password").toString()).first)
    }

    @Test
    fun changingThePasswordNeedsTheCurrentOneEvenInsideASession() {
        setPassword(ADMIN, "the first password")
        val mine = session("the first password")
        // A live session is not enough: that browser may be a phone on a
        // kitchen counter, and this is what stops whoever picks it up from
        // locking the parent out of their own hub.
        assertEquals(401, setPassword("", "another password", mine).first)
        assertEquals(401, setPassword("not the password", "another password", mine).first)
        assertEquals(200, setPassword("the first password", "another password", mine).first)
    }

    @Test
    fun changingThePasswordEndsOtherSessionsAndKeepsTheCallersOwn() {
        setPassword(ADMIN, "the first password")
        val kitchen = session("the first password")
        val mine = session("the first password")
        assertEquals(200, get("/api/state", null, mapOf(HubServer.SESSION_HEADER to mine)).first)

        assertEquals(200, setPassword("the first password", "another password", mine).first)
        assertEquals("the caller stays signed in", 200, get("/api/state", null, mapOf(HubServer.SESSION_HEADER to mine)).first)
        assertEquals("every other session ends", 401, get("/api/state", null, mapOf(HubServer.SESSION_HEADER to kitchen)).first)
    }

    @Test
    fun theFirstPasswordRotatesTheRecoveryTokenAndShowsItOnce() {
        // Unpinned, which is the only case a rotation can mean anything: this
        // class's own server is built with ADMIN as YOSEMITE_KIDS_ADMIN_TOKEN,
        // and a token minted under a pinned one could never sign in.
        val dir = tmp.newFolder("unpinned")
        val own = HubTokens(dir)
        val fromLog = own.adminToken(null)
        val unpinned = HubServer(HubStore(dir), own, 0, null, index = ChannelIndex(File(dir, "search-index"))) { T }
        val pinnedPort = port
        port = unpinned.start()
        try {
            val (code, body, _) = setPassword(fromLog, "a good password")
            assertEquals(200, code)
            val json = JSONObject(body)
            val rotated = json.getString("recovery")
            assertNotEquals(fromLog, rotated)
            assertFalse("nothing is pinned here", json.has("pinned"))
            assertEquals("the token shown once signs in", 200, post("/login", JSONObject().put("secret", rotated).toString()).first)
            assertEquals("the one in the log no longer does", 401, post("/login", JSONObject().put("secret", fromLog).toString()).first)
            // A later change rotates nothing: silently invalidating a token a
            // parent wrote down is itself a lockout.
            val second = JSONObject(setPassword("a good password", "another password").second)
            assertTrue(second.isNull("recovery"))
        } finally {
            unpinned.stop()
            port = pinnedPort
        }
    }

    @Test
    fun aPinnedRecoveryTokenIsNeverReplacedByOneThatCannotSignIn() {
        // YOSEMITE_KIDS_ADMIN_TOKEN overrides any stored token, so a token
        // rotated under it was shown once and never worked. Now nothing is
        // minted and the reply says why.
        val (code, body, _) = setPassword(ADMIN, "a good password")
        assertEquals(200, code)
        val json = JSONObject(body)
        assertTrue(json.isNull("recovery"))
        assertTrue(json.getBoolean("pinned"))

        val (refused, why, _) = post("/recovery", JSONObject().put("current", "a good password").toString())
        assertEquals(409, refused)
        assertEquals("pinned", JSONObject(why).getString("error"))
        assertEquals("the pinned token still signs in", 200, post("/login", JSONObject().put("secret", ADMIN).toString()).first)
    }

    // --- a device taking itself off ---------------------------------------

    /**
     * POST /unenrol the way LanClient sends it. Content-Type explicitly:
     * HttpURLConnection's default is form-urlencoded, which the route refuses
     * as a browser's no-preflight shape.
     */
    private fun unenrol(token: String?, body: String = "{}", type: String = "application/json"): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port/unenrol").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        token?.let { c.setRequestProperty("X-Token", it) }
        c.setRequestProperty("Content-Type", type)
        c.doOutput = true
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        c.disconnect()
        return code to text
    }

    @Test
    fun unenrolRevokesExactlyTheCallerAndAReplayIsRefused() {
        val a = enrolled("Mum's phone")
        val b = enrolled("Living Room TV")
        val (code, body) = unenrol(a)
        assertEquals(200, code)
        assertTrue(JSONObject(body).getBoolean("left"))
        assertFalse(tokens.isEnrolled(EnrolmentToken(a)))
        assertTrue("a sibling is untouched", tokens.isEnrolled(EnrolmentToken(b)))
        assertEquals("the token is gone, so a replay proves nothing", 401, unenrol(a).first)
    }

    @Test
    fun unenrolIgnoresABodyNamingAnotherDevice() {
        val a = enrolled("Mum's phone")
        val b = enrolled("Living Room TV")
        assertEquals(200, unenrol(a, JSONObject().put("token", b).toString()).first)
        assertTrue("the body names nobody", tokens.isEnrolled(EnrolmentToken(b)))
        assertFalse("the caller is the one who left", tokens.isEnrolled(EnrolmentToken(a)))
    }

    @Test
    fun unenrolRefusesABrowserAndAPlainPost() {
        val a = enrolled("Mum's phone")
        // Through the raw socket: HttpURLConnection drops Origin silently, and
        // this test would then pass for the wrong reason.
        val fromAPage = listOf("Host: 127.0.0.1:$port", "Origin: http://evil.example", "X-Token: $a")
        assertEquals(403, raw("POST /unenrol HTTP/1.1", fromAPage, "{}"))
        assertTrue(tokens.isEnrolled(EnrolmentToken(a)))
        assertEquals(403, unenrol(a, type = "text/plain").first)
        assertTrue(tokens.isEnrolled(EnrolmentToken(a)))
    }

    @Test
    fun unenrolWithNoTokenTouchesNothing() {
        val a = enrolled("Mum's phone")
        val b = enrolled("Living Room TV")
        assertEquals(401, unenrol(null).first)
        assertEquals(405, call("/unenrol", token = a).first)
        assertTrue(tokens.isEnrolled(EnrolmentToken(a)))
        assertTrue(tokens.isEnrolled(EnrolmentToken(b)))
    }

    @Test
    fun aDeviceThatLeavesIsNamedInTheDeviceLog() {
        val a = enrolled("Dad's phone")
        assertEquals(200, unenrol(a).first)
        val state = JSONObject(get("/api/state", null, mapOf(HubServer.SESSION_HEADER to session(ADMIN))).second)
        val reports = state.getJSONArray("reports")
        val left = (0 until reports.length()).map { reports.getJSONObject(it) }
            .firstOrNull { it.getString("level") == "left" }
        assertTrue("a 'left' line in $reports", left != null)
        assertEquals("Dad's phone", left!!.getString("who"))
        assertEquals("took itself off this hub", left.getString("msg"))
    }

    @Test
    fun statusSaysWhichKindOfEnrolmentTheCallerHolds() {
        val code = JSONObject(call("/enrol", "POST", body = JSONObject().put("name", "Mum's phone").toString()).second)
            .getString("code")
        val parent = JSONObject(callAdmin("/approve", JSONObject().put("code", code).put("kind", "parent").toString()).second)
            .getString("token")
        assertEquals("parent", JSONObject(call("/status", token = parent).second).getString("enrolledAs"))
        // What every older phone sends, and what a code typed on the console meant.
        assertEquals("device", JSONObject(call("/status", token = enrolled()).second).getString("enrolledAs"))
    }

    @Test
    fun onceAPasswordExistsTheRecoveryTokenNoLongerEnrolsDevices() {
        setPassword(ADMIN, "a good password")
        val code = JSONObject(call("/enrol", "POST", body = JSONObject().put("name", "TV").toString()).second)
            .getString("code")
        // A leaked log line can no longer quietly add a device. It can only
        // take the hub over visibly, by changing the password.
        val (refused, body) = callAdmin("/approve", JSONObject().put("code", code).toString())
        assertEquals(401, refused)
        assertEquals("password", JSONObject(body).getString("error"))

        val withPassword = post(
            "/approve",
            JSONObject().put("code", code).toString(),
            mapOf("X-Admin-Token" to "a good password")
        )
        assertEquals("the password still enrols", 200, withPassword.first)
    }

    @Test
    fun aRefusalNeverEchoesWhatWasSubmitted() {
        setPassword(ADMIN, "a good password")
        val guess = "unmistakable-wrong-guess"
        val (_, body, _) = post("/login", JSONObject().put("secret", guess).toString())
        assertFalse(body, body.contains(guess))
        assertFalse("nor the real one", body.contains("a good password"))
        assertEquals("password", JSONObject(body).getString("error"))
    }

    @Test
    fun aSecretInAQueryStringIsNeverAccepted() {
        // guarded() logs the request URI on a failure, so a secret must
        // travel in a body or a header and never in a query.
        assertEquals(401, post("/login?secret=$ADMIN", "{}").first)
        assertEquals(401, post("/password?current=$ADMIN", JSONObject().put("next", "a good password").toString()).first)
    }

    // --- the LAN-facing edges ---------------------------------------------

    @Test
    fun enrolStopsAnsweringSomethingOnTheLanThatWillNotStop() {
        // /enrol needs no credential, because a device that has never been
        // here holds none — and it writes to devices.json on every call. It
        // was unthrottled, so anything on the network could keep appending
        // rows for as long as it liked.
        repeat(HubServer.MAX_ENROLMENTS_PER_WINDOW) {
            assertEquals("join $it", 200, call("/enrol", "POST", body = "{}").first)
        }
        val (code, body) = call("/enrol", "POST", body = "{}")
        assertEquals(429, code)
        assertTrue("a refusal has to say how long to wait", JSONObject(body).getInt("retryAfter") > 0)
    }

    @Test
    fun theJoinWindowSitsBetweenTheLockoutAndTheCap() {
        // Neither of these is visible from either end, and both were got
        // wrong on the way in: the window started at ten and closed on
        // exactly the attempt the sign-in lockout closes on, which :app's
        // HubIntegrationTest caught as a parent being told "that is not a
        // Yosemite Kids hub" for what was really "wait".
        assertTrue(
            "the join window must outlast the admin lockout: HubEnrolment.mint " +
                "spends one /enrol slot per wrong secret, and it reads any non-200 " +
                "from /enrol as 'not a hub' — so closing first turns a wait into a " +
                "wrong address",
            HubServer.MAX_ENROLMENTS_PER_WINDOW > HubSessions.MAX_ATTEMPTS
        )
        assertTrue(
            "the pending cap must stay above the join window, or the cap bites " +
                "first and the window is decoration",
            HubTokens.MAX_PENDING > HubServer.MAX_ENROLMENTS_PER_WINDOW
        )
    }

    @Test
    fun enrolRefusesABrowserOnAnotherSite() {
        // A device enrols over plain HTTP with no browser in the loop, and
        // the phone's OkHttp calls carry no Origin at all — so an Origin that
        // is not ours is a page somewhere trying to fill this hub's queue.
        assertEquals(
            403,
            raw(
                "POST /enrol HTTP/1.1",
                listOf("Host: 127.0.0.1:$port", "Origin: http://evil.example"),
                JSONObject().put("name", "TV").toString()
            )
        )
        // The control: the same request from this origin is fine, so the
        // refusal above is about the Origin and not about the raw socket.
        assertEquals(
            200,
            raw(
                "POST /enrol HTTP/1.1",
                listOf("Host: 127.0.0.1:$port", "Origin: http://127.0.0.1:$port"),
                JSONObject().put("name", "TV").toString()
            )
        )
    }

    @Test
    fun approveAndPendingRefuseABrowserOnAnotherSite() {
        // The same refusal /login, /password and /recovery already make: a
        // page on another site must not spend an admin secret a browser is
        // holding. The real caller is unaffected: the phone sends no Origin,
        // and the console approves nothing at all.
        val cross = listOf(
            "Host: 127.0.0.1:$port",
            "Origin: http://evil.example",
            "X-Admin-Token: $ADMIN"
        )
        assertEquals(
            403,
            raw("POST /approve HTTP/1.1", cross, JSONObject().put("code", "WHATEVER").toString())
        )
        assertEquals(403, raw("GET /pending HTTP/1.1", cross))
    }

    /**
     * A request over a raw socket.
     *
     * `HttpURLConnection` silently drops `Origin` — it is on the JDK's
     * restricted-header list — so a cross-site test written through that
     * connection passes while proving nothing, which is worse than not
     * having it. `HubWebTest` learned this the same way.
     */
    private fun raw(requestLine: String, headers: List<String>, body: String? = null): Int =
        java.net.Socket("127.0.0.1", port).use { socket ->
            val all = headers.toMutableList()
            if (body != null) {
                all += "Content-Type: application/json"
                all += "Content-Length: ${body.toByteArray().size}"
            }
            all += "Connection: close"
            val request = (listOf(requestLine) + all + listOf("", body.orEmpty()))
                .joinToString("\r\n")
            socket.getOutputStream().apply { write(request.toByteArray()); flush() }
            socket.getInputStream().bufferedReader().readLine().orEmpty()
                .split(" ").getOrNull(1)?.toIntOrNull() ?: -1
        }

    @Test
    fun theRealEnrolmentFlowStillWorksExactlyAsThePhoneDrivesIt() {
        // HubEnrolment.mint: POST /enrol with no headers at all, then POST
        // /approve with X-Admin-Token. Neither carries an Origin, and both
        // must keep working after the hardening above.
        val token = enrolled("Dad's phone")
        assertTrue(tokens.isEnrolled(EnrolmentToken(token)))
        assertEquals(200, call("/status", token = token).first)
    }

    @Test
    fun aStalledCallerIsDroppedRatherThanHoldingAWorker() {
        // The device's LanServer gives every accepted socket a ten-second
        // read timeout; this server had none, so half a request line held one
        // of four worker threads for as long as the caller cared to wait.
        java.net.Socket("127.0.0.1", port).use { s ->
            s.soTimeout = (HubServer.REQUEST_TIMEOUT_SECONDS + 15) * 1000
            s.getOutputStream().apply {
                // A request that never ends: no blank line, then silence.
                write("GET /health HTTP/1.1\r\nHost: 127.0.0.1\r\n".toByteArray())
                flush()
            }
            val started = System.currentTimeMillis()
            val outcome = runCatching { s.getInputStream().read() }
            val waited = System.currentTimeMillis() - started
            // Either end of stream or a reset: both mean the server let go.
            // A SocketTimeoutException means it did not, and is not a
            // java.net.SocketException, so it fails here rather than passing.
            val dropped = outcome.getOrNull() == -1 ||
                outcome.exceptionOrNull() is java.net.SocketException
            assertTrue("the hub held a half-finished request for ${waited}ms", dropped)
        }
    }

    @Test
    fun theRequestTimeoutIsActuallyConfigured() {
        // The behaviour is proved above; this names the mechanism, because it
        // is a system property read once per JVM and deleting the line that
        // sets it would break nothing visible until a caller stalled.
        assertEquals(
            HubServer.REQUEST_TIMEOUT_SECONDS.toString(),
            System.getProperty(HubServer.REQUEST_TIMEOUT_PROPERTY)
        )
    }

    // --- what this hub says about itself ----------------------------------

    @Test
    fun healthNamesTheBuildThatIsAnswering() {
        val (code, body) = call("/health")
        assertEquals(200, code)
        val json = JSONObject(body)
        assertTrue("a probe still has to read as 'up'", json.getBoolean("ok"))
        // The point of the field: an image left behind does not merely lack a
        // control, it drops the config key behind it on the next save here.
        // Nothing could check which side of the two-release gate a hub was on.
        assertEquals(HubBuild.VERSION, json.getString("version"))
        assertTrue("a blank version is a version nothing can gate on", HubBuild.VERSION.isNotBlank())
    }

    @Test
    fun statusTellsAPairedDeviceWhichHubItIsTalkingTo() {
        val json = JSONObject(call("/status", token = enrolled()).second)
        assertEquals(HubBuild.VERSION, json.getString("hubVersion"))
    }

    @Test
    fun everyResponseCarriesTheBaselineSecurityHeaders() {
        // They used to be on the admin page alone. A JSON error a browser was
        // steered into fetching is the reply a sniffed content type or a
        // frame has something to work with; the page is the one that plainly
        // has not. Four different response paths, on purpose: the JSON
        // funnel at 200 and at 401, an asset, and the page itself.
        listOf("/health", "/status", "/icon-192.png", "/", "/stats").forEach { path ->
            val got = headersOf(path)
            assertEquals("$path: X-Content-Type-Options", "nosniff", got["X-Content-Type-Options"])
            assertEquals("$path: X-Frame-Options", "DENY", got["X-Frame-Options"])
            assertEquals("$path: Referrer-Policy", "no-referrer", got["Referrer-Policy"])
        }
    }

    /** The three baseline headers on a GET, whatever the status code is. */
    private fun headersOf(path: String): Map<String, String?> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.responseCode
        val got = listOf("X-Content-Type-Options", "X-Frame-Options", "Referrer-Policy")
            .associateWith { c.getHeaderField(it) }
        c.disconnect()
        return got
    }

    // --- a config this hub cannot read -----------------------------------

    @Test
    fun `nothing is saved over a config that will not parse, and the way out stays open`() {
        // A family, then a file that is there and is not JSON. This is what a
        // half-written save, a truncated copy or an edited-by-hand volume
        // leaves behind, and every reader in the hub turns it into a plausible
        // emptiness: zero kids, zero channels, "idle: no config yet".
        val s = session(ADMIN)
        val headers = mapOf(HubServer.SESSION_HEADER to s)
        // Seeded through the store: "UC1" is not a channel id the parser
        // takes, so adding it through the route saved nothing, and this test
        // damaged a file that had never held a family.
        store.edit("The hub", T) { it.copy(sources = listOf(entry("UC1"))) }
        // The backup a parent took before it broke, and what it held.
        val backup = BackupFile.wrap(store.raw()!!, T, "hub")
        val before = ConfigJson.fingerprint(store.load())
        File(store.dataDir, "config.json").writeText("{ this is not json")

        assertTrue("the hub knows it cannot read its own document", store.degraded())

        // The dangerous one: a parent looking at an empty console and adding
        // their channels back would write that emptiness over the file, and
        // that emptiness is what every device merges next.
        val (code, body) = post("/api/channels", JSONObject().put("add", "https://www.youtube.com/channel/UC2").toString(), headers)
        assertEquals(503, code)
        assertEquals("config-unreadable", JSONObject(body).getString("error"))
        assertTrue(JSONObject(body).getString("detail").isNotEmpty())
        assertEquals(
            "and the file is untouched, so a restore still has something to compare against",
            "{ this is not json", File(store.dataDir, "config.json").readText()
        )

        // The way out must not be blocked by the thing it repairs, and it
        // must actually lead out. This used to post `{}`, which
        // BackupFile.configIn refuses before the restore is reached, so it
        // proved only that the route was not a 503 — while a real backup
        // answered 500, because the restore re-read the file it was replacing.
        val (restored, said) = post("/api/restore", backup, headers)
        assertEquals("a real backup restores over the unreadable file: $said", 200, restored)
        assertTrue(JSONObject(said).getBoolean("restored"))
        assertTrue("the reply says it wrote over a file it could not read", JSONObject(said).optBoolean("repaired"))
        assertEquals(true, JSONObject(call("/health").second).getBoolean("configOk"))
        assertEquals("the family is the backup's", before, ConfigJson.fingerprint(store.load()))
    }

    @Test
    fun `a version restored over a config that will not parse brings the hub back`() {
        val headers = mapOf(HubServer.SESSION_HEADER to session(ADMIN))
        store.edit("The hub", T) { it.copy(sources = listOf(entry("UC1"))) }
        val first = ConfigJson.fingerprint(store.load())
        // The second edit displaces the first document into the ring.
        store.edit("The hub", T) { it.copy(sources = listOf(entry("UC1"), entry("UC2"))) }
        val slot = HubVersions.list(store).getJSONObject(0).getString("id")
        File(store.dataDir, "config.json").writeText("{ half a family")

        val (code, body) = post("/api/versions", JSONObject().put("restore", slot).toString(), headers)
        assertEquals("the console's own way out answers 200, not 500: $body", 200, code)
        assertTrue(JSONObject(body).getBoolean("restored"))
        assertTrue(JSONObject(body).optBoolean("repaired"))
        assertEquals(true, JSONObject(call("/health").second).getBoolean("configOk"))
        assertEquals(first, ConfigJson.fingerprint(store.load()))
        // An ordinary restore, over a file that reads, says nothing new.
        val (_, again) = post("/api/versions", JSONObject().put("restore", slot).toString(), headers)
        assertFalse(JSONObject(again).has("repaired"))
    }

    @Test
    fun `health says whether the config can be read, and nothing about the family`() {
        val (code, body) = call("/health")
        assertEquals(200, code)
        assertEquals(true, JSONObject(body).getBoolean("configOk"))
        File(store.dataDir, "config.json").writeText("{ not json either")
        assertEquals(false, JSONObject(call("/health").second).getBoolean("configOk"))
        assertFalse("still says nothing about who is in the family", JSONObject(call("/health").second).has("kids"))
    }
}
