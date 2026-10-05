package io.yosemitekids.app

// LIVE-YOUTUBE. This file reaches real YouTube, so it is excluded from both
// gates and from the PR build — a bot wall must not fail a check for something
// the change being tested did not do. The exclusion is DERIVED from this line
// rather than from a list of class names kept in three other files, so moving
// or renaming this test cannot leave one of them behind. Guard 77.

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.Extractor
import io.yosemitekids.app.data.Http
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.YouTubeRepository
import io.yosemitekids.hub.HubServer
import io.yosemitekids.hub.HubStore
import io.yosemitekids.hub.HubTokens
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The hub's allow-list against YouTube's real redirects.
 *
 * Since the list checks every hop (guard 7(g)), a redirect YouTube starts
 * sending somewhere off [Http.HUB_HOSTS] - a consent page, another CDN for
 * posters - is refused, and on the hub that reads as crawl failures and
 * backoff with nothing to say why. The extractor canary runs its client
 * unarmed, so it would never see one. This arms the list exactly as the
 * hub's `Main` does and makes one request of each kind the hub makes: a
 * channel's uploads, its playlists, a playlist's page (as `HubCrawl.real`
 * asks for them) and one poster through the hub's own `/kid/thumb` proxy.
 *
 * It runs beside [ExtractorSmokeTest] in `extractor-smoke.yml`, and a refusal
 * fails it wherever it runs, naming the host. The one exception is
 * www.google.com, where YouTube's captcha page lives: a refusal there is the
 * bot wall a datacenter IP gets, inconclusive in CI as the smoke test treats it.
 */
class HubAllowListLiveTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val channel = Source(
        "UC4a-Gbdw7vOaccHmFo40b9g", "https://www.youtube.com/channel/UC4a-Gbdw7vOaccHmFo40b9g",
        "canary channel", null, SourceKind.CHANNEL
    )

    @Before
    fun arm() {
        Extractor.init()
        Http.restrictTo(Http.HUB_HOSTS)
    }

    @After
    fun disarm() = Http.restrictTo(null)

    // HubServer.SESSION_HEADER, which is internal to :hub.
    private val SESSION_HEADER = "X-Session"

    /** Where YouTube's captcha page lives, and so where a bot wall's redirect lands. */
    private val BOT_WALL_HOST = "www.google.com"

    private fun <T> live(what: String, block: suspend () -> T): T = try {
        runBlocking { block() }
    } catch (e: Throwable) {
        val chain = generateSequence(e) { it.cause }.toList()
        val refused = chain.filterIsInstance<Http.Refused>().firstOrNull()?.host
        if (refused != null && refused != BOT_WALL_HOST) {
            throw AssertionError(
                "$what: YouTube sent the hub to $refused, which is not on Http.HUB_HOSTS. " +
                    "On the hub this is a crawl that fails and backs off. Widen the list on purpose " +
                    "(guard 7) or find out why YouTube sends it there.",
                e
            )
        }
        val walled = refused != null ||
            chain.any { it is ReCaptchaException || it is SignInConfirmNotBotException }
        assumeFalse(
            "CI datacenter IP got bot-checked - inconclusive, not a breakage: $e",
            walled && System.getenv("CI") == "true"
        )
        throw e
    }

    @Test
    fun theCrawlAndThePosterProxyStayOnTheList() {
        val yt = YouTubeRepository()

        val uploads = live("uploads") { yt.uploadsPage(channel, background = true) }
        println("LIVE-ALLOWLIST: uploads ${uploads.videos.size}")
        check(uploads.videos.isNotEmpty()) { "the channel's uploads came back empty" }

        val playlists = live("playlists") { yt.channelPlaylists(channel) }
        println("LIVE-ALLOWLIST: playlists ${playlists.size}")
        // A channel with no Playlists tab still has its uploads playlist,
        // which is the same request shape as one a parent added.
        val ref = playlists.firstOrNull()
        val playlist = if (ref != null) {
            Source(ref.id, ref.url, ref.name, ref.thumbnailUrl, SourceKind.PLAYLIST)
        } else {
            val uu = "UU" + channel.id.removePrefix("UC")
            Source(uu, "https://www.youtube.com/playlist?list=$uu", "uploads", null, SourceKind.PLAYLIST)
        }
        val page = live("playlist page") { yt.uploadsPage(playlist, background = true) }
        println("LIVE-ALLOWLIST: playlist ${playlist.id} ${page.videos.size}")
        check(page.videos.isNotEmpty()) { "playlist ${playlist.id} came back empty" }

        val poster = uploads.videos.firstNotNullOfOrNull { it.thumbnailUrl }
            ?: error("no video on the channel's first page carries a poster")
        assertPosterProxied(poster)
    }

    /**
     * Through the hub's own route, as a child's browser asks for it: a claimed
     * browser, `GET /kid/thumb?u=`. Plain `HttpURLConnection` to the hub,
     * because the shared client is armed and would refuse 127.0.0.1.
     */
    private fun assertPosterProxied(poster: String) {
        val dir = tmp.newFolder("hub")
        val store = HubStore(dir)
        store.edit("test", System.currentTimeMillis()) { it.copy(profiles = it.profiles + Profile(id = "k1", name = "Leo")) }
        val admin = "live-allowlist-admin"
        val server = HubServer(store, HubTokens(dir), 0, admin, index = ChannelIndex(File(dir, "search-index")))
        val port = server.start()
        try {
            val session = JSONObject(post(port, "/login", JSONObject().put("secret", admin), emptyMap()).second)
                .getString("session")
            val code = JSONObject(
                post(port, "/api/browsers", JSONObject().put("claim", "k1"), mapOf(SESSION_HEADER to session)).second
            ).getString("code")
            val claim = URL("http://127.0.0.1:$port/kid/claim").openConnection() as HttpURLConnection
            claim.requestMethod = "POST"
            claim.setRequestProperty("Content-Type", "application/json")
            claim.doOutput = true
            claim.outputStream.use { it.write(JSONObject().put("code", code).toString().toByteArray()) }
            assertEquals(200, claim.responseCode)
            val cookie = claim.getHeaderField("Set-Cookie").substringBefore(";")
            claim.disconnect()

            val thumb = URL("http://127.0.0.1:$port/kid/thumb?u=" + URLEncoder.encode(poster, "UTF-8"))
                .openConnection() as HttpURLConnection
            thumb.setRequestProperty("Cookie", cookie)
            val status = thumb.responseCode
            println("LIVE-ALLOWLIST: poster ${java.net.URI(poster).host} $status")
            assertEquals(
                "the hub's poster proxy could not fetch $poster. A 500 with 'allow-list' in the hub's " +
                    "log above is the poster's CDN redirecting off Http.HUB_HOSTS.",
                200, status
            )
            assertTrue(thumb.contentType.orEmpty().startsWith("image/"))
            thumb.disconnect()
        } finally {
            server.stop()
        }
    }

    private fun post(port: Int, path: String, body: JSONObject, headers: Map<String, String>): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        c.setRequestProperty("Content-Type", "application/json")
        c.doOutput = true
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        c.disconnect()
        assertEquals("$path answered $code: $text", 200, code)
        return code to text
    }
}
