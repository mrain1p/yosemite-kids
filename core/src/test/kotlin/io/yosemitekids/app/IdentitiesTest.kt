package io.yosemitekids.app

import io.yosemitekids.app.data.EnrolmentToken
import io.yosemitekids.app.data.HubSelfToken
import io.yosemitekids.app.data.PairingToken
import io.yosemitekids.app.data.withoutMisfiled
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * The three identities as values: what parses off the wire, what is minted,
 * and what a token looks like when something stringifies it.
 *
 * The last is the one that matters most and looks least like it. A value
 * class's default toString is `PairingToken(value=...)`, and a string
 * template, `JSONObject(map)` and `StringBuilder.append` all still compile
 * when a field changes type - so the wire would move without a single
 * compile error. `IdentityWireTest` pins the bytes of the config; this pins
 * the reason they cannot move.
 */
class IdentitiesTest {

    private val TV = "aa11bb22cc33dd44ee55ff6600778899"
    private val E = "0123456789abcdef0123456789abcdef"
    private val OTHER = "fedcba9876543210fedcba9876543210"

    @Test
    fun `a pairing token off the wire is exactly 32 lowercase hex`() {
        assertEquals(PairingToken(TV), PairingToken.parse(TV))
        listOf(TV.dropLast(1), TV + "0", TV.uppercase(), "", "   ", null, ".hub" + "0".repeat(28))
            .forEach { assertNull("parsed '$it'", PairingToken.parse(it)) }
    }

    @Test
    fun `the hub's self token never parses as a pairing token`() {
        val h = HubSelfToken.mint(Random(7))
        assertNull(PairingToken.parse(h.value))
        assertEquals(h, HubSelfToken.parse(h.value))
        assertNull(HubSelfToken.parse(TV))
    }

    @Test
    fun `minted tokens keep the shapes every build minted`() {
        val r = Random(42)
        repeat(20) {
            assertTrue(Regex("^[0-9a-f]{32}$").matches(PairingToken.mint(r).value))
            assertTrue(Regex("^[0-9a-f]{32}$").matches(EnrolmentToken.mint(r).value))
            val h = HubSelfToken.mint(r).value
            assertTrue(h, Regex("^\\.hub[0-9a-f]{28}$").matches(h))
            assertEquals(32, h.length)
        }
    }

    @Test
    fun `a token in a template is its wire form`() {
        val h = ".hub0123456789abcdef0123456789ab"
        assertEquals(TV, "${PairingToken(TV)}")
        assertEquals(E, "${EnrolmentToken(E)}")
        assertEquals(h, "${HubSelfToken(h)}")
        // org.json stringifies a map's keys with toString: the gotcha that
        // would have rewritten config.json's deviceProfiles under the retype.
        assertEquals(setOf(TV), JSONObject(mapOf(PairingToken(TV) to "leo")).keySet())
    }

    @Test
    fun `a map keyed by pairing token finds an equal token`() {
        assertEquals("leo", mapOf(PairingToken(TV) to "leo")[PairingToken(String(TV.toCharArray()))])
    }

    @Test
    fun `withoutMisfiled removes only what was filed under that enrolment`() {
        val map = mapOf(PairingToken(E) to "leo", PairingToken(TV) to "noa")
        assertEquals(mapOf(PairingToken(TV) to "noa"), map.withoutMisfiled(EnrolmentToken(E)))
        assertEquals(map, map.withoutMisfiled(EnrolmentToken(OTHER)))
    }

    @Test
    fun `an enrolment token off the wire is 32 hex`() {
        listOf(null, "", "   ", "not-a-token").forEach { assertNull("parsed '$it'", EnrolmentToken.parse(it)) }
        assertEquals(EnrolmentToken("0".repeat(32)), EnrolmentToken.parse("0".repeat(32)))
    }
}
