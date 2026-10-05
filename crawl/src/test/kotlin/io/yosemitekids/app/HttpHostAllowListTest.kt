package io.yosemitekids.app

import com.sun.net.httpserver.HttpServer
import io.yosemitekids.app.data.Http
import io.yosemitekids.app.data.OkHttpDownloader
import io.yosemitekids.app.data.WarmPace
import io.yosemitekids.app.data.YouTubeRepository
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The hub's outbound allow-list, which guard 7 relies on: once armed, the
 * shared client refuses any host that is not YouTube's, at every hop of a
 * call. The request as asked and a redirect to a name are refused before
 * DNS; a redirect to a bare address before any byte of its request. The hub
 * arms it at startup; the app never does.
 */
class HttpHostAllowListTest {

    private var server: HttpServer? = null
    private val hits = ConcurrentHashMap<String, AtomicInteger>()

    @After
    fun disarm() {
        Http.restrictTo(null)
        server?.stop(0)
    }

    /**
     * A loopback server whose `/go` answers 302 to [target] (given the port)
     * and whose `/landed` answers 200, counting what each path was asked.
     */
    private fun redirectingTo(target: (Int) -> String): Int {
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val port = s.address.port
        s.createContext("/") { ex ->
            val path = ex.requestURI.path
            hits.computeIfAbsent(path) { AtomicInteger() }.incrementAndGet()
            if (path == "/go") {
                ex.responseHeaders.add("Location", target(port))
                ex.sendResponseHeaders(302, -1)
            } else {
                val body = "landed".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            ex.close()
        }
        s.start()
        server = s
        return port
    }

    private fun asked(path: String): Int = hits[path]?.get() ?: 0

    private fun get(url: String): String =
        Http.client.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() }

    @Test
    fun anArmedClientRefusesAHostOffTheList() {
        Http.restrictTo(Http.HUB_HOSTS)
        try {
            Http.client.newCall(Request.Builder().url("http://example.invalid/").build()).execute().close()
            fail("a host off the allow-list must be refused")
        } catch (e: IOException) {
            assertTrue(e.message, e.message.orEmpty().contains("allow-list"))
        }
    }

    @Test
    fun aRedirectToAnAddressOffTheListIsRefusedBeforeItsRequestIsSent() {
        // localhost is allowed, 127.0.0.1 is not: the same server under a
        // name on the list and an address off it. An address needs no lookup,
        // so only the network-side check stands between the redirect and it.
        val port = redirectingTo { "http://127.0.0.1:$it/landed" }
        Http.restrictTo(setOf("localhost"))
        try {
            get("http://localhost:$port/go")
            fail("a redirect off the allow-list must be refused")
        } catch (e: IOException) {
            assertTrue(e.message, e.message.orEmpty().contains("allow-list"))
        }
        assertEquals("not one byte of the refused hop's request", 0, asked("/landed"))
        assertEquals("and the allowed first hop is not asked again", 1, asked("/go"))

        // Disarmed, the same redirect is followed: the refusal was the list.
        Http.restrictTo(null)
        assertEquals("landed", get("http://localhost:$port/go"))
        assertEquals(1, asked("/landed"))
    }

    @Test
    fun aRedirectToANameOffTheListIsRefusedBeforeTheLookup() {
        val port = redirectingTo { "http://localhost:$it/landed" }
        Http.restrictTo(setOf("127.0.0.1"))
        try {
            get("http://127.0.0.1:$port/go")
            fail("a redirect off the allow-list must be refused")
        } catch (e: IOException) {
            assertTrue(e.message, e.message.orEmpty().contains("allow-list"))
        }
        assertEquals(0, asked("/landed"))
        assertEquals(1, asked("/go"))
    }

    @Test
    fun theResolverRefusesANameOffTheList() {
        // localhost resolves on every machine, so a resolver that passed it
        // through would answer rather than throw.
        Http.restrictTo(Http.HUB_HOSTS)
        try {
            Http.client.dns.lookup("localhost")
            fail("the resolver must refuse a name off the allow-list")
        } catch (e: java.net.UnknownHostException) {
            assertTrue(e.message, e.message.orEmpty().contains("allow-list"))
        }
        Http.restrictTo(null)
        assertTrue(Http.client.dns.lookup("localhost").isNotEmpty())
    }

    /**
     * YouTube's captcha page lives on www.google.com, which the list refuses.
     * Followed, that redirect ended in a 429 the downloader called a bot wall,
     * and a wall stops the walk and waits before asking once more. Refused, it
     * must read the same, or the hub would ask YouTube more often when it is
     * being told to stop than it did before the list checked redirects.
     */
    @Test
    fun aRedirectRefusedUnderTheExtractorReadsAsABotWall() {
        val port = redirectingTo { "http://localhost:$it/sorry" }
        Http.restrictTo(setOf("127.0.0.1"))
        val e = try {
            OkHttpDownloader().execute(
                org.schabi.newpipe.extractor.downloader.Request("GET", "http://127.0.0.1:$port/go", emptyMap(), null, null, false)
            )
            fail("a redirect off the allow-list must be refused")
            return
        } catch (e: ReCaptchaException) {
            e
        }
        assertTrue(e.message, e.message.orEmpty().contains("allow-list"))
        assertTrue("the refusal rides along as the cause", e.cause is Http.Refused)
        assertTrue("the walk stops", WarmPace.walled(e))
        assertArrayEquals("one long pause, as for a 429", longArrayOf(4_000), YouTubeRepository.retryDelaysFor(e))
        assertEquals(1, asked("/go"))

        // The request as asked being refused is not YouTube's doing, and says so.
        try {
            OkHttpDownloader().execute(
                org.schabi.newpipe.extractor.downloader.Request("GET", "http://localhost:$port/go", emptyMap(), null, null, false)
            )
            fail("a host off the allow-list must be refused")
        } catch (e: Http.Refused) {
            assertEquals("localhost", e.host)
        }
    }

    @Test
    fun theListNamesYouTubeAndItsCdnsAndNothingElse() {
        val allowed = Http.HUB_HOSTS
        assertTrue(allowed.contains("youtube.com"))
        assertTrue(allowed.contains("googlevideo.com"))
        assertTrue(allowed.none { it.contains("/") || it.startsWith("http") })
        assertTrue("every entry is a bare registrable domain", allowed.all { Regex("[a-z0-9.-]+[.][a-z]+").matches(it) })
    }

    @Test
    fun subdomainsOfAnAllowedHostAreAllowedAndLookalikesAreNot() {
        assertTrue(Http.hostAllowed("www.youtube.com", Http.HUB_HOSTS))
        assertTrue(Http.hostAllowed("rr3---sn-abc.googlevideo.com", Http.HUB_HOSTS))
        assertTrue(!Http.hostAllowed("youtube.com.evil.example", Http.HUB_HOSTS))
        assertTrue(!Http.hostAllowed("notyoutube.com", Http.HUB_HOSTS))
    }
}
