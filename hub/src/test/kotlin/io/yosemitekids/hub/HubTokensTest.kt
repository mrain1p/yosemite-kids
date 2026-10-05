package io.yosemitekids.hub

import java.io.File
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import io.yosemitekids.app.data.EnrolmentToken
import io.yosemitekids.app.data.HubSelfToken
import io.yosemitekids.app.data.MasterToken
import io.yosemitekids.app.data.PairingToken
import org.json.JSONObject

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The enrolment code.
 *
 * This is the only credential between a stranger and a family's whole
 * configuration, and it is the one part of the hub that will eventually face
 * the open internet. So it is tested for what it must *refuse*, not for what
 * it allows.
 */
class HubTokensTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val T = 1_780_000_000_000L
    private val TV = "aa11bb22cc33dd44ee55ff6600778899"

    private fun tokens() = HubTokens(tmp.newFolder())

    @Test
    fun anApprovedCodeYieldsAWorkingToken() {
        val t = tokens()
        val code = t.startEnrolment("Living Room TV", T)!!
        val token = t.approve(code, T).getOrThrow()

        assertTrue(t.isEnrolled(token))
        assertEquals("Living Room TV", t.nameOf(token))
    }

    @Test
    fun aCodeWorksOnlyOnce() {
        // Otherwise a code read off a TV screen — by anyone who walked past —
        // stays valid for as long as it is remembered.
        val t = tokens()
        val code = t.startEnrolment("TV", T)!!
        t.approve(code, T).getOrThrow()

        assertTrue("a spent code must not enrol a second device", t.approve(code, T).isFailure)
        assertEquals(1, t.devices().size)
    }

    @Test
    fun aCodeExpires() {
        val t = tokens()
        val code = t.startEnrolment("TV", T)!!
        val late = T + HubTokens.CODE_TTL_MS + 1

        assertTrue(t.approve(code, late).isFailure)
        assertTrue(t.devices().isEmpty())
    }

    @Test
    fun anExpiredCodeIsNotEvenListedAsPending() {
        val t = tokens()
        t.startEnrolment("TV", T)!!
        assertEquals(1, t.pending(T).size)
        assertTrue(t.pending(T + HubTokens.CODE_TTL_MS + 1).isEmpty())
    }

    @Test
    fun guessingBurnsTheCode() {
        // The limit is what makes an eight-character code enough. Without it,
        // an attacker on the network simply enumerates.
        val t = tokens()
        val code = t.startEnrolment("TV", T)!!

        repeat(HubTokens.MAX_TRIES) { t.approve("WRONGWRO", T) }

        assertTrue("the real code must be dead after too many guesses", t.approve(code, T).isFailure)
        assertTrue(t.devices().isEmpty())
    }

    @Test
    fun aWrongGuessCountsAgainstEveryOutstandingCode() {
        // Per-code counting would hand an attacker MAX_TRIES guesses for every
        // enrolment left open, and opening enrolments is unauthenticated.
        val t = tokens()
        val a = t.startEnrolment("TV", T)!!
        val b = t.startEnrolment("Tablet", T)!!

        repeat(HubTokens.MAX_TRIES) { t.approve("NOPENOPE", T) }

        assertTrue(t.approve(a, T).isFailure)
        assertTrue(t.approve(b, T).isFailure)
    }

    @Test
    fun theRefusalSaysWhichKindItWas() {
        val t = tokens()
        t.startEnrolment("TV", T)!!
        val e = t.approve("BADCODE1", T).exceptionOrNull() as EnrolmentRefused
        assertEquals(HubTokens.Refusal.UNKNOWN_CODE, e.reason)
    }

    @Test
    fun codesAvoidCharactersPeopleMistype() {
        // Someone reads this off a TV across a room and types it on a phone.
        // O/0 and I/1/L are the whole reason a code gets typed twice.
        val t = tokens()
        // A TTL apart each, so every draw finds an empty queue: these two
        // tests are about the generator, and forty at one instant would hit
        // MAX_PENDING and be testing the cap instead.
        repeat(40) { i ->
            val code = t.startEnrolment("TV", T + i * HubTokens.CODE_TTL_MS)!!
            assertFalse("code '$code' contains a look-alike character", code.any { it in "O0I1L" })
        }
    }

    @Test
    fun codesAreNotPredictable() {
        val t = tokens()
        val seen = (1..50).map { t.startEnrolment("TV", T + it * HubTokens.CODE_TTL_MS)!! }.toSet()
        assertEquals("every code must be distinct", 50, seen.size)
    }

    @Test
    fun revokingRemovesAccess() {
        val t = tokens()
        val token = t.approve(t.startEnrolment("TV", T)!!, T).getOrThrow()
        assertTrue(t.revoke(token))
        assertFalse(t.isEnrolled(token))
        assertFalse("nothing left to remove", t.revoke(token))
    }

    @Test
    fun `revokeSelf removes that enrolment and nothing else`() {
        val t = tokens()
        val a = t.approve(t.startEnrolment("Mum's phone", T)!!, T).getOrThrow()
        val b = t.approve(t.startEnrolment("Living Room TV", T)!!, T).getOrThrow()
        assertTrue(t.revokeSelf(a))
        assertEquals(listOf(b), t.devices().map { it.token })
        assertFalse("a replay removes nothing", t.revokeSelf(a))
        assertFalse("no credential, no removal", t.revokeSelf(null))
        assertEquals(listOf(b), t.devices().map { it.token })
    }

    @Test
    fun `a device calling from one address is seen to the hour without a write per call`() {
        val dir = tmp.newFolder()
        val t = HubTokens(dir)
        val token = t.approve(t.startEnrolment("TV", T)!!, T).getOrThrow()
        val file = File(dir, "devices.json")
        t.noteSeen(token, "10.0.0.5", 8765, PairingToken(TV), T)
        assertEquals(T, t.devices().single().lastSeenAt)

        // Half an hour later, same address: the console's "last here" can be
        // an hour stale, and devices.json is not rewritten on every sync.
        val bytes = file.readBytes()
        t.noteSeen(token, "10.0.0.5", 8765, PairingToken(TV), T + 30 * 60 * 1000L)
        assertEquals(T, t.devices().single().lastSeenAt)
        assertTrue("no write within the hour", bytes.contentEquals(file.readBytes()))

        // It used to stay at T for as long as the address held, so a TV on a
        // DHCP reservation read "last here three weeks ago" and counted as quiet.
        val later = T + 61 * 60 * 1000L
        t.noteSeen(token, "10.0.0.5", 8765, PairingToken(TV), later)
        assertEquals(later, t.devices().single().lastSeenAt)
    }

    @Test
    fun aDeviceSaysWhichBuildItIsAndTheHubKeepsIt() {
        val t = tokens()
        val token = t.approve(t.startEnrolment("TV", T)!!, T).getOrThrow()
        t.noteSeen(token, "10.0.0.2", 8765, PairingToken(TV), T, build = "1.16.0")
        assertEquals("1.16.0", t.devices().single().build)
        // The latest, not the first: unlike the identity, a build moves once
        // a release, and the console compares the one it runs now.
        t.noteSeen(token, "10.0.0.2", 8765, PairingToken(TV), T, build = "1.16.1")
        assertEquals("1.16.1", t.devices().single().build)
    }

    @Test
    fun aBuildThatIsNotAVersionIsIgnored() {
        // It comes off the wire and lands on the console, so it is kept only
        // in a version's shape, and a refused one leaves the last good one.
        val t = tokens()
        val token = t.approve(t.startEnrolment("TV", T)!!, T).getOrThrow()
        t.noteSeen(token, "10.0.0.2", 8765, PairingToken(TV), T, build = "<script>")
        assertNull(t.devices().single().build)
        t.noteSeen(token, "10.0.0.2", 8765, PairingToken(TV), T, build = "1.".repeat(20))
        assertNull("forty characters is not a version", t.devices().single().build)
        t.noteSeen(token, "10.0.0.2", 8765, PairingToken(TV), T, build = "1.16.0")
        t.noteSeen(token, "10.0.0.2", 8765, PairingToken(TV), T, build = "1.16.0 ; rm")
        assertEquals("1.16.0", t.devices().single().build)
    }

    @Test
    fun anUnchangedBuildDoesNotRewriteTheFile() {
        val dir = tmp.newFolder()
        val t = HubTokens(dir)
        val token = t.approve(t.startEnrolment("TV", T)!!, T).getOrThrow()
        t.noteSeen(token, "10.0.0.2", 8765, PairingToken(TV), T, build = "1.16.0")
        val file = File(dir, "devices.json")
        val bytes = file.readBytes()
        t.noteSeen(token, "10.0.0.2", 8765, PairingToken(TV), T + 60_000L, build = "1.16.0")
        assertTrue("a sync that names the same build writes nothing", bytes.contentEquals(file.readBytes()))
    }

    @Test
    fun anEmptyOrUnknownTokenIsNeverEnrolled() {
        val t = tokens()
        t.approve(t.startEnrolment("TV", T)!!, T).getOrThrow()

        assertFalse(t.isEnrolled(null))
        assertFalse(t.isEnrolled(EnrolmentToken.parse("")))
        assertFalse(t.isEnrolled(EnrolmentToken.parse("   ")))
        assertFalse(t.isEnrolled(EnrolmentToken("0".repeat(32))))
    }

    @Test
    fun devicesSurviveARestart() {
        // Same folder, new instance — a container restart must not unpair the
        // house.
        val dir = tmp.newFolder()
        val token = HubTokens(dir).let { it.approve(it.startEnrolment("TV", T)!!, T).getOrThrow() }
        assertTrue(HubTokens(dir).isEnrolled(token))
    }

    @Test
    fun theQueueOfWaitingCodesIsBounded() {
        // /enrol is unauthenticated by necessity, so "abandoned attempts are
        // swept ten minutes later" bounds this file over time and not at any
        // one moment — and the moment is what matters when the volume is a
        // NAS share and every call rewrites the file.
        val t = tokens()
        repeat(HubTokens.MAX_PENDING) { assertNotNull("join $it", t.startEnrolment("TV", T)) }
        assertNull(
            "past the cap the hub refuses rather than growing devices.json",
            t.startEnrolment("TV", T)
        )

        // A queue, not a wall: the cap is counted after the expiry sweep, so
        // a hub that was flooded takes enrolments again once the codes lapse
        // rather than staying shut because of rows nobody can use.
        val later = T + HubTokens.CODE_TTL_MS + 1
        assertNotNull(t.startEnrolment("TV", later))
        assertEquals(1, t.pending(later).size)
    }

    @Test
    fun aRefusedEnrolmentAddsNothingToTheFile() {
        val t = tokens()
        repeat(HubTokens.MAX_PENDING) { t.startEnrolment("TV", T) }
        repeat(20) { t.startEnrolment("TV", T) }
        assertEquals(
            "a refusal must not append, or the cap bounds nothing",
            HubTokens.MAX_PENDING, t.pending(T).size
        )
    }

    @Test
    fun abandonedEnrolmentsDoNotAccumulate() {
        val t = tokens()
        repeat(5) { t.startEnrolment("TV", T)!! }
        // A later attempt prunes what has expired rather than letting the file
        // grow forever from codes nobody ever typed.
        t.startEnrolment("TV", T + HubTokens.CODE_TTL_MS + 1)!!
        assertEquals(1, t.pending(T + HubTokens.CODE_TTL_MS + 1).size)
    }

    @Test
    fun twoTokensAreNeverTheSame() {
        val t = tokens()
        val a = t.approve(t.startEnrolment("A", T)!!, T).getOrThrow()
        val b = t.approve(t.startEnrolment("B", T)!!, T).getOrThrow()
        assertNotEquals(a, b)
    }

    // --- identity and arming ---------------------------------------------

    @Test
    fun theSelfTokenIsMintedOnceAndLooksLikeAHub() {
        val dir = tmp.newFolder()
        val a = HubTokens(dir).selfToken()
        assertEquals(32, a.value.length)
        assertTrue(MasterToken.isHub(a.value))
        assertTrue(a.value.drop(MasterToken.HUB_PREFIX.length).all { it in "0123456789abcdef" })
        assertEquals("the same hub keeps its identity across restarts", a, HubTokens(dir).selfToken())
        assertNotEquals("two hubs differ", a, tokens().selfToken())
    }

    @Test
    fun devicesJsonStillHoldsPlainStrings() {
        // The types stop at this file's edge: devices.json is read by every
        // hub image, older and newer, so what is written is the plain token.
        val dir = tmp.newFolder()
        val t = HubTokens(dir)
        val token = t.approve(t.startEnrolment("TV", T)!!, T).getOrThrow()
        t.noteSeen(token, "10.0.0.5", 8765, PairingToken(TV), T)
        val self = t.selfToken()

        val root = JSONObject(File(dir, "devices.json").readText())
        val row = root.getJSONArray("devices").getJSONObject(0)
        assertEquals(token.value, row.getString("token"))
        assertTrue(Regex("^[0-9a-f]{32}$").matches(row.getString("token")))
        assertEquals(TV, row.getString("deviceId"))
        assertEquals(self.value, root.getString("self"))
    }

    @Test
    fun aFileAnOlderHubWroteReadsBackTyped() {
        val dir = tmp.newFolder()
        val e = "0123456789abcdef0123456789abcdef"
        val h = ".hub0123456789abcdef0123456789ab"
        File(dir, "devices.json").writeText(
            """{"devices":[{"token":"$e","name":"TV","enrolledAt":1,"deviceId":"$TV"}],"self":"$h"}"""
        )
        val t = HubTokens(dir)
        val d = t.devices().single()
        assertEquals(EnrolmentToken(e), d.token)
        assertEquals(PairingToken(TV), d.deviceId)
        assertEquals("not re-minted", HubSelfToken(h), t.selfToken())
    }

    @Test
    fun aPullIsRememberedPerEnrolledDeviceAndWrittenSparingly() {
        val t = tokens()
        val token = t.approve(t.startEnrolment("TV", T)!!, T).getOrThrow()
        assertFalse(t.armed(T))
        t.notePull(EnrolmentToken("not-enrolled"), T)
        assertFalse("an unknown token arms nothing", t.armed(T))
        t.notePull(token, T)
        assertTrue(t.armed(T))
        assertEquals(T, t.devices().single().pulledAt)
        // Within the hour the file is left alone.
        t.notePull(token, T + 10 * 60 * 1000L)
        assertEquals(T, t.devices().single().pulledAt)
        t.notePull(token, T + HubTokens.PULL_WRITE_INTERVAL_MS)
        assertEquals(T + HubTokens.PULL_WRITE_INTERVAL_MS, t.devices().single().pulledAt)
    }

    // --- the admin password ----------------------------------------------

    @Test
    fun `a password and the recovery token both open the door, and nothing else does`() {
        val t = tokens()
        assertFalse(t.hasPassword())
        val recovery = t.adminToken(null)

        // Before one is set, only the token works — an existing household
        // must keep running untouched.
        assertEquals(HubTokens.Secret.RECOVERY, t.verifyAdminSecret(recovery, null))
        assertEquals(HubTokens.Secret.NO, t.verifyAdminSecret("a good password", null))

        val rotated = t.setPassword(recovery, "a good password", T, null).getOrThrow()
        assertTrue(t.hasPassword())
        assertEquals(HubTokens.Secret.PASSWORD, t.verifyAdminSecret("a good password", null))
        assertEquals(HubTokens.Secret.NO, t.verifyAdminSecret("a good passwerd", null))
        assertEquals(HubTokens.Secret.NO, t.verifyAdminSecret("", null))
        assertEquals(HubTokens.Secret.NO, t.verifyAdminSecret(null, null))

        // The first set rotates the recovery token and hands it back once:
        // the old one is in a container log that docker logs replays, so
        // leaving it live would make the password decoration.
        assertNotNull(rotated)
        assertNotEquals(recovery, rotated)
        assertEquals(HubTokens.Secret.NO, t.verifyAdminSecret(recovery, null))
        assertEquals(HubTokens.Secret.RECOVERY, t.verifyAdminSecret(rotated, null))
    }

    @Test
    fun `the plaintext password is nowhere in the file`() {
        val dir = tmp.newFolder()
        val t = HubTokens(dir)
        t.setPassword(t.adminToken(null), "unmistakable-plaintext", T, null).getOrThrow()
        val text = File(dir, "devices.json").readText()
        assertFalse(text, text.contains("unmistakable-plaintext"))
        assertTrue("but the record itself must be there", text.contains("PBKDF2WithHmacSHA256"))
    }

    @Test
    fun `changing the password leaves every enrolled device alone`() {
        // The property a future "simplification" would break by deriving
        // device tokens from the admin secret. An assertion, not a comment.
        val t = tokens()
        val tv = t.approve(t.startEnrolment("Living Room TV", T)!!, T).getOrThrow()
        val phone = t.approve(t.startEnrolment("Dad's phone", T)!!, T).getOrThrow()
        t.setPassword(t.adminToken(null), "the first password", T, null).getOrThrow()
        t.setPassword("the first password", "the second password", T, null).getOrThrow()

        assertTrue(t.isEnrolled(tv))
        assertTrue(t.isEnrolled(phone))
        assertEquals("Living Room TV", t.nameOf(tv))
        assertEquals("Dad's phone", t.nameOf(phone))
    }

    @Test
    fun `a later change rotates nothing, and the token can be rotated on demand`() {
        val t = tokens()
        val first = t.setPassword(t.adminToken(null), "the first password", T, null).getOrThrow()
        // Silently invalidating a token a parent wrote down is itself a lockout.
        val second = t.setPassword("the first password", "the second password", T, null).getOrThrow()
        assertNull(second)
        assertEquals(HubTokens.Secret.RECOVERY, t.verifyAdminSecret(first, null))

        val rotated = t.rotateRecoveryToken()
        assertNotEquals(first, rotated)
        assertEquals(HubTokens.Secret.NO, t.verifyAdminSecret(first, null))
        assertEquals(HubTokens.Secret.RECOVERY, t.verifyAdminSecret(rotated, null))
    }

    @Test
    fun `a change needs the current secret, and a weak new one is refused`() {
        val t = tokens()
        t.setPassword(t.adminToken(null), "the first password", T, null).getOrThrow()
        assertTrue(t.setPassword("not the password", "a new password", T, null).isFailure)
        assertTrue(t.setPassword("short", "a new password", T, null).isFailure)
        assertTrue("too short to store", t.setPassword("the first password", "abc", T, null).isFailure)
        // None of that changed anything.
        assertEquals(HubTokens.Secret.PASSWORD, t.verifyAdminSecret("the first password", null))
    }

    @Test
    fun `while the password path is locked out the recovery token still works`() {
        // What stops an attacker who only wants the family locked out from
        // failing ten times every window: 96 bits gain nothing from a rate
        // limit, so the token is exempt and the password is not.
        val t = tokens()
        val recovery = t.setPassword(t.adminToken(null), "a good password", T, null).getOrThrow()!!
        assertEquals(
            HubTokens.Secret.NO,
            t.verifyAdminSecret("a good password", null, allowPassword = false)
        )
        assertEquals(
            HubTokens.Secret.RECOVERY,
            t.verifyAdminSecret(recovery, null, allowPassword = false)
        )
    }

    @Test
    fun `the environment token overrides the stored one and is never locked out`() {
        // A parent with the compose file is never locked out of their own box.
        val t = tokens()
        val stored = t.adminToken(null)
        t.setPassword(stored, "a good password", T, null).getOrThrow()
        assertEquals(HubTokens.Secret.RECOVERY, t.verifyAdminSecret("from-the-compose-file", "from-the-compose-file"))
        assertEquals(
            HubTokens.Secret.RECOVERY,
            t.verifyAdminSecret("from-the-compose-file", "from-the-compose-file", allowPassword = false)
        )
        // And the stored one is not also accepted while the environment names another.
        assertEquals(HubTokens.Secret.NO, t.verifyAdminSecret(stored, "from-the-compose-file"))
    }

    @Test
    fun `the first password under a pinned token mints nothing`() {
        // A token minted here could never sign in while the environment
        // overrides it, so showing it once would hand over a dead credential.
        val t = tokens()
        val stored = t.adminToken(null)
        assertNull(t.setPassword("from-the-compose-file", "a good password", T, "from-the-compose-file").getOrThrow())
        assertEquals("the stored token is left as it was", HubTokens.Secret.RECOVERY, t.verifyAdminSecret(stored, null))
    }
}
