package io.yosemitekids.app

import io.yosemitekids.app.data.LanServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which routes a device answers before it has checked a token is a value, and
 * this states it.
 *
 * Until ROADMAP 10.8 the three open routes were open because they sat above the
 * token check in LanServer.handle, and nothing said which three: a branch
 * written a few lines too high was an unauthenticated route that read like any
 * other. Now every route is a [LanServer.Route] that says whether it is open,
 * handle() applies the one gate between the open ones and the rest, and the
 * compiler holds every entry to an arm in serve(). The server itself needs a
 * ConfigStore, and so Android; the table does not.
 */
class LanRouteTest {

    private val routes = LanServer.Route.entries

    @Test
    fun onlyTheNudgeAndThePairingDoorAnswerBeforeTheToken() {
        // The nudge carries nothing and grants nothing; the pairing door's two
        // halves ask and check, and approval is what grants. Anything added
        // here is a route every device on the LAN can call with no credential.
        assertEquals(
            setOf("POST /sync-now", "POST /pair-request", "GET /pair-status"),
            routes.filter { it.open }.map { "${it.method} ${it.path}" }.toSet()
        )
    }

    @Test
    fun everyRouteIsOneMethodAndOnePathAndNoTwoCollide() {
        for (r in routes) {
            assertTrue("${r.name}: ${r.method}", r.method in setOf("GET", "POST"))
            // No space and no '?', so "$method $path" splits back one way and a
            // path is never confused with a query.
            assertTrue("${r.name}: ${r.path}", Regex("^/[a-z0-9._-]+$").matches(r.path))
        }
        assertEquals(routes.size, routes.map { "${it.method} ${it.path}" }.distinct().size)
    }

    @Test
    fun aRouteIsFoundByExactlyItsMethodAndItsPath() {
        for (r in routes) assertSame(r, LanServer.Route.of(r.method, r.path))
        // A method that does not match is not the route: a GET to the nudge's
        // path is not the nudge, so it meets the gate and then a 404, as it
        // always did.
        assertNull(LanServer.Route.of("POST", "/status"))
        assertNull(LanServer.Route.of("GET", "/sync-now"))
        // Case-sensitive, as the `==` it replaced was.
        assertNull(LanServer.Route.of("get", "/status"))
        assertNull(LanServer.Route.of("GET", "/STATUS"))
        // The path is the target up to its '?': nothing trailing is forgiven.
        assertNull(LanServer.Route.of("GET", "/status/"))
        assertNull(LanServer.Route.of("GET", ""))
        assertNull(LanServer.Route.of("GET /status", ""))
    }
}
