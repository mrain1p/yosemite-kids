package io.yosemitekids.app

import com.sun.net.httpserver.HttpServer
import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.Video
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** A model that takes no temperature still screens, and is only asked about it once. */
class TemperatureRefusalTest {

    private fun screenTwice(refusal: String): Pair<List<Boolean>, Int> {
        val sent = CopyOnWriteArrayList<Boolean>()
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        s.createContext("/") { ex ->
            val body = JSONObject(ex.requestBody.readBytes().decodeToString())
            sent += body.has("temperature")
            val (code, reply) = if (body.has("temperature")) 400 to refusal
            else 200 to """{"choices":[{"message":{"content":"[]"}}]}"""
            val bytes = reply.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        s.start()
        var failed = 0
        try {
            val cfg = AiConfig(baseUrl = "http://127.0.0.1:${s.address.port}", apiKey = "", model = "m-${refusal.hashCode()}")
            val video = Video("https://www.youtube.com/watch?v=abcdefghijk", "T", "C", null, 60)
            repeat(2) { runCatching { runBlocking { AiScreener.screen(cfg, listOf(video)) } }.onFailure { failed++ } }
        } finally {
            s.stop(0)
        }
        return sent to failed
    }

    @Test fun `refused once, then left out for good`() {
        val (sent, _) = screenTwice("""{"error":"temperature is not supported"}""")
        assertEquals(listOf(true, false, false), sent)
    }

    @Test fun `any other refusal is a refusal`() {
        val (sent, failed) = screenTwice("""{"error":"no such model"}""")
        assertTrue(sent.all { it })
        assertEquals(2, failed)
    }
}
