package io.yosemitekids.app

import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.PairingToken
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.Whitelist
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bytes a device-keyed config is, pinned before the keys took a type
 * (ROADMAP 10.3) and never edited after.
 *
 * Everything here still compiles if a key's stringification changes: the
 * fingerprint appends `"$t=$p;"`, `toJson` hands the map to org.json, the
 * stamper names a unit `"dev|$token"`. With Kotlin's default value-class
 * toString every one of them would write `PairingToken(value=...)`, and every
 * old/new pair of peers would read "out of sync" for ever while agreeing
 * completely. So the two fingerprint literals below were captured on the
 * String-keyed tree, and a change that moves them is a format change.
 */
class IdentityWireTest {

    private val TV = "aa11bb22cc33dd44ee55ff6600778899"
    private val TAB = "99887766ff55ee44dd33cc22bb11aa00"
    private val HUB = ".hub0123456789abcdef0123456789ab"
    private val UNTIL = 1_780_000_000_000L

    private val fixture = Whitelist(
        sources = emptyList(), blockedVideoIds = emptySet(),
        profiles = listOf(Profile(id = "leo", name = "Leo"), Profile(id = "noa", name = "Noa")),
        deviceProfiles = mapOf(PairingToken(TV) to "leo", PairingToken(TAB) to "noa"),
        devicePaused = mapOf(PairingToken(TV) to UNTIL),
        masterDeviceToken = HUB
    )

    @Test
    fun `the fingerprint of a device-mapped config is the bytes it always was`() {
        // The fixture holds no API key, so both forms agree; both are pinned
        // because both travel (/status advertises one, a keyless peer the other).
        assertEquals("7eb1be27", ConfigJson.fingerprint(fixture))
        assertEquals("7eb1be27", ConfigJson.fingerprint(fixture, includeSecrets = false))
    }

    @Test
    fun `toJson writes every device key as the plain token`() {
        val root = JSONObject(ConfigJson.toJson(fixture))
        val profiles = root.getJSONObject("deviceProfiles")
        assertEquals(setOf(TV, TAB), profiles.keySet())
        assertEquals("leo", profiles.getString(TV))
        assertEquals(UNTIL, root.getJSONObject("devicePaused").getLong(TV))
        assertEquals(HUB, root.getString("master"))
    }

    @Test
    fun `a key another build wrote round-trips untouched`() {
        // Not hex, so no build of this app minted it - and it must survive
        // anyway: a key is wrapped as written, and only the wire parses.
        val raw = JSONObject(ConfigJson.toJson(Whitelist(sources = emptyList(), blockedVideoIds = emptySet())))
            .put("deviceProfiles", JSONObject().put("legacy-key-not-hex", "leo").put(TV, "noa"))
            .put("devicePaused", JSONObject().put("legacy-key-not-hex", UNTIL))
            .toString()
        val once = ConfigJson.fromJson(raw)
        val back = JSONObject(ConfigJson.toJson(once))
        val sent = JSONObject(raw)
        assertTrue(back.getJSONObject("deviceProfiles").similar(sent.getJSONObject("deviceProfiles")))
        assertTrue(back.getJSONObject("devicePaused").similar(sent.getJSONObject("devicePaused")))
        assertEquals(
            ConfigJson.fingerprint(once),
            ConfigJson.fingerprint(ConfigJson.fromJson(ConfigJson.toJson(once)))
        )
    }

    @Test
    fun `the stamper names a device unit by the plain token`() {
        val base = fixture.copy(deviceProfiles = emptyMap(), devicePaused = emptyMap())
        val next = base.copy(
            deviceProfiles = mapOf(PairingToken(TV) to "leo"),
            devicePaused = mapOf(PairingToken(TV) to UNTIL)
        )
        val at = ConfigStamp.stamped(base, base, next, now = UNTIL - 1_000L, who = "Dad", by = "0a0a0a0a")
            .config.sync.at
        assertTrue(at.keys.toString(), "dev|$TV" in at.keys)
        assertTrue(at.keys.toString(), "dev.pause|$TV" in at.keys)
    }
}
