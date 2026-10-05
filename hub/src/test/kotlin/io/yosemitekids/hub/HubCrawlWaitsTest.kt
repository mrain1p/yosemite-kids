package io.yosemitekids.hub

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The crawl standing aside for a watching child, said to the phone.
 *
 * The console counted it on its Search index card, and the phone - the
 * Devices page a family with no laptop actually opens - said nothing, so an
 * index that sat still all evening read as a hub that had stopped. `/status`
 * now carries the count while the crawl stands aside, and nothing at zero.
 */
class HubCrawlWaitsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val at = 1_780_000_000_000L

    @Test
    fun `a paired phone is told the crawl is standing aside, and nothing once it runs`() {
        val dir = tmp.newFolder()
        val store = HubStore(dir)
        val tokens = HubTokens(dir)
        val index = ChannelIndex(File(dir, "search-index"))
        val src = "UCaaaaaaaaaaaaaaaaaaaaaa"
        store.edit("test", at) {
            Whitelist(
                listOf(WhitelistEntry(src, "https://www.youtube.com/channel/$src", null, SourceKind.CHANNEL)),
                emptySet(), masterDeviceToken = tokens.selfToken().value
            )
        }
        var watching = true
        val crawl = HubCrawl(
            store, index, tokens.selfToken(), crawlOnce = { false },
            dropSource = { index.dropSource(it) }, pacingMs = 0, watching = { watching }
        ) { at }
        val server = HubServer(store, tokens, 0, "test-admin-token", index = index, crawl = crawl) { at }
        val port = server.start()
        try {
            val phone = tokens.approve(tokens.startEnrolment("Mum's phone", at)!!, at, HubTokens.Kind.PARENT)
                .getOrThrow().value
            assertFalse("nothing to say before the crawl has stood aside", status(port, phone).has("crawlWaits"))

            crawl.runOnce()
            crawl.runOnce()
            assertEquals(2, status(port, phone).getInt("crawlWaits"))

            watching = false
            crawl.runOnce()
            assertFalse("it ran, so there is nothing to say", status(port, phone).has("crawlWaits"))
        } finally {
            server.stop()
        }
    }

    private fun status(port: Int, token: String): JSONObject {
        val c = URL("http://127.0.0.1:$port/status").openConnection() as HttpURLConnection
        c.setRequestProperty("X-Token", token)
        assertEquals(200, c.responseCode)
        val text = c.inputStream.bufferedReader().readText()
        c.disconnect()
        return JSONObject(text)
    }
}
