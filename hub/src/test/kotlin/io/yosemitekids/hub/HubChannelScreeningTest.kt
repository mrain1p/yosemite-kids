package io.yosemitekids.hub

import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.SettingsSurface
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Each channel on the console says why its videos are hidden: waiting for a
 * verdict, held back by the AI, or blocked by a parent. Before this the
 * console's channel list said none of it, and the catalogue card's one
 * number could not tell a channel nobody had screened from one the AI had
 * judged and kept back.
 */
class HubChannelScreeningTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val at = 1_780_000_000_000L
    private val admin = "test-admin-token"
    private val on = AiConfig(enabled = true, model = "m", rulesVersion = 3)
    private val src = "UCaaaaaaaaaaaaaaaaaaaaaa"

    private fun entry(verdict: AiScreener.Verdict) = ScreeningStore.Entry(
        verdict = verdict, reason = "r", title = "t", channel = "Chan", thumb = null, rulesVersion = 3, at = at
    )

    private fun world(ai: AiConfig): Pair<HubStore, HubCatalogue> {
        val dir = tmp.newFolder()
        val store = HubStore(dir)
        store.edit("test", at) {
            Whitelist(
                listOf(WhitelistEntry(src, "https://www.youtube.com/channel/$src", "Chan", SourceKind.CHANNEL)),
                emptySet(), ai = ai
            )
        }
        val index = ChannelIndex(File(dir, "search-index"))
        val ids = listOf("aaaaaaaaaa1", "aaaaaaaaaa2", "aaaaaaaaaa3")
        index.addVideos(src, ids.map { ChannelIndex.IndexedVideo(it, "Title $it", "Chan", null, 300, src) }, complete = true)
        val screening = ScreeningStore(File(dir, "screening.json"))
        // One cleared, one never screened, one the AI blocked.
        screening.putAll(mapOf(ids[0] to entry(AiScreener.Verdict.ALLOW), ids[2] to entry(AiScreener.Verdict.BLOCK)))
        return store to HubCatalogue(index, screening, notes = { emptyMap() }, now = { at })
    }

    @Test
    fun `the console tallies a channel's hidden videos only while screening is on`() {
        val (off, offCatalogue) = world(on.copy(enabled = false))
        assertEquals("{}", HubWeb.channelScreening(off, offCatalogue))

        val (store, catalogue) = world(on)
        val row = JSONObject(HubWeb.channelScreening(store, catalogue)).getJSONObject(src)
        assertEquals(1, row.getInt("shown"))
        assertEquals(1, row.getInt("waiting"))
        assertEquals(1, row.getInt("held"))
        assertEquals(0, row.getInt("blocked"))
        assertEquals(SettingsSurface.screeningLine(1, 1, 1, 0), row.getString("line"))
    }

    @Test
    fun `a block the parent just made is counted as theirs, not kept from a minute ago`() {
        val (store, catalogue) = world(on)
        HubWeb.channelScreening(store, catalogue)
        store.edit("test", at) { it.copy(blockedVideoIds = setOf("aaaaaaaaaa2")) }
        val row = JSONObject(HubWeb.channelScreening(store, catalogue)).getJSONObject(src)
        assertEquals(0, row.getInt("waiting"))
        assertEquals(1, row.getInt("blocked"))
    }

    @Test
    fun `the tally is behind the console's session`() {
        val dir = tmp.newFolder()
        val server = HubServer(HubStore(dir), HubTokens(dir), 0, admin, index = ChannelIndex(File(dir, "search-index"))) { at }
        val port = server.start()
        try {
            assertEquals(401, call(port, "/api/channel-screening").first)
            val (code, body) = call(port, "/login", "POST", JSONObject().put("secret", admin).toString())
            assertEquals(200, code)
            val session = mapOf(HubServer.SESSION_HEADER to JSONObject(body).getString("session"))
            assertEquals(405, call(port, "/api/channel-screening", "POST", "{}", session).first)
            val got = call(port, "/api/channel-screening", headers = session)
            assertEquals(200, got.first)
            assertEquals("no config, no screening, nothing to tell apart", "{}", got.second)
        } finally {
            server.stop()
        }
    }

    private fun call(
        port: Int,
        path: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap()
    ): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        c.disconnect()
        return code to text
    }
}
