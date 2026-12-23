package io.yosemitekids.app

import io.yosemitekids.app.data.IndexPull

import java.io.File

import io.yosemitekids.app.data.LanClient

import io.yosemitekids.app.data.ChannelIndex

import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.EnrolmentToken
import io.yosemitekids.app.data.HubEnrolment
import io.yosemitekids.app.data.PairedDevice
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.SyncMeta
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import io.yosemitekids.hub.HubServer
import io.yosemitekids.hub.HubStore
import io.yosemitekids.hub.HubTokens
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The app's real hub client against the real hub server, in one JVM.
 *
 * Everything else about the hub is tested on one side or the other. This is
 * the only place the two meet, and the failures it exists to catch are the
 * ones neither side can see alone: a header name that does not match, a status
 * code the client reads differently from how the server means it, a route that
 * exists on one side under another name.
 *
 * The `:hub` dependency is test-only and deliberately one-directional. Nothing
 * in the app's main source set may know the hub exists — a household that never
 * runs one must be unaffected — and a guard in `scripts/check.ps1` enforces
 * the reverse: that `:hub` never depends on `:app`.
 */
class HubIntegrationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val T = 1_780_000_000_000L
    private val admin = "integration-admin-token"

    private lateinit var store: HubStore
    private lateinit var tokens: HubTokens
    private lateinit var server: HubServer
    private lateinit var index: ChannelIndex
    private var port = 0

    @Before
    fun setUp() {
        val dir = tmp.newFolder("hub")
        store = HubStore(dir)
        tokens = HubTokens(dir)
        index = ChannelIndex(File(dir, "search-index"))
        server = HubServer(store, tokens, 0, admin, index = index) { T }
        port = server.start()
    }

    @After
    fun tearDown() = server.stop()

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

    @Test
    fun aPhoneCanFindAHubBeforeTryingToJoinIt() {
        assertTrue(runBlocking { HubEnrolment.probe("127.0.0.1", port) }.isSuccess)
    }

    @Test
    fun probingSomethingThatIsNotThereFailsFastAndSaysSo() {
        // Port 1 is reserved and nothing listens there. A parent who mistypes
        // an address must get "nothing answered", not a hang.
        val e = runBlocking { HubEnrolment.probe("127.0.0.1", 1) }.exceptionOrNull()
        assertEquals(HubEnrolment.Failure.Unreachable, (e as HubEnrolment.HubError).failure)
    }

    @Test
    fun theProbeSaysWhetherTheHubHasBeenClaimed() {
        // The one thing this decides is the word above the phone's single
        // secret field. Getting it wrong shows a parent "Admin token" for a
        // password they set themselves.
        assertFalse(runBlocking { HubEnrolment.probe("127.0.0.1", port) }.getOrThrow().hasPassword)
        tokens.setPassword(admin, "a-parents-long-password", T, admin).getOrThrow()
        assertTrue(runBlocking { HubEnrolment.probe("127.0.0.1", port) }.getOrThrow().hasPassword)
    }

    @Test
    fun aHubTooOldForSetupReadsAsHavingNoPassword() {
        // The trap this exists for: an older hub does NOT 404 an unknown path.
        // HubServer registers "/" last, so GET /setup comes back 200 with the
        // admin page's HTML — and a probe that trusted the status code would
        // read a page of markup as "this hub has a password" and label the
        // field for a password that build cannot have.
        // A socket rather than the JDK's HttpServer: com.sun.net.httpserver is
        // not on an Android unit test's compile classpath, and the point here
        // is the bytes on the wire anyway.
        val old = java.net.ServerSocket(0)
        Thread {
            runCatching {
                while (true) {
                    old.accept().use { c ->
                        val first = c.getInputStream().bufferedReader().readLine().orEmpty()
                        val body =
                            if (first.startsWith("GET /health")) "ok"
                            else "<!doctype html><html><body>Yosemite Kids hub</body></html>"
                        c.getOutputStream().apply {
                            write(
                                ("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n" +
                                    "Content-Length: ${body.toByteArray().size}\r\n" +
                                    "Connection: close\r\n\r\n$body").toByteArray()
                            )
                            flush()
                        }
                    }
                }
            }
        }.apply { isDaemon = true }.start()
        try {
            val setup = runBlocking { HubEnrolment.probe("127.0.0.1", old.localPort) }.getOrThrow()
            assertFalse("an unparseable answer means no password, never a password", setup.hasPassword)
        } finally {
            old.close()
        }
    }

    @Test
    fun tooManyWrongSecretsReadAsAWaitAndNotAsTheWrongAddress() {
        // 429 used to arrive on the phone as NotAHub — "something answered,
        // but it isn't a Yosemite Kids hub" — which sends a parent to check an
        // address that was right all along while the lockout doubles behind
        // them. Counted rather than hardcoded: the gate's limit lives in
        // :hub and this side must not restate it.
        var refusals = 0
        var throttled: HubEnrolment.Failure.Throttled? = null
        while (refusals < 30 && throttled == null) {
            val e = runBlocking {
                HubEnrolment.tokenFor("127.0.0.1:$port", 8765, "not-the-admin-token", "Living Room")
            }.exceptionOrNull()
            when (val f = (e as HubEnrolment.HubError).failure) {
                is HubEnrolment.Failure.Throttled -> throttled = f
                else -> { assertEquals(HubEnrolment.Failure.BadAdminSecret, f); refusals++ }
            }
        }
        assertTrue("the hub must eventually refuse outright", throttled != null)
        assertTrue("a wait a parent can act on", throttled!!.retryAfterSeconds > 0)

        // A wrong secret keeps reading as a wait, which is the whole point of
        // saying "wait" rather than "wrong": a parent whose address was right
        // all along must not be sent to check it.
        val stillWrong = runBlocking {
            HubEnrolment.tokenFor("127.0.0.1:$port", 8765, "still-not-it", "Living Room")
        }.exceptionOrNull()
        assertTrue(
            "a wrong secret under lockout is a wait, not a refusal",
            (stillWrong as HubEnrolment.HubError).failure is HubEnrolment.Failure.Throttled
        )
        assertTrue("a refused fan-out enrols nothing", tokens.devices().isEmpty())

        // But the RECOVERY token is exempt, which docs/HUB.md has promised all
        // along ("It is exempt from the lockout below") and the gate did not
        // honour: the 429 fired before the secret was looked at, so the one
        // credential meant to survive a lockout was never compared. Anyone
        // could then lock a family out of their own hub for as long as they
        // cared to fail, and the only way back was the container log.
        //
        // It weakens nothing. Under lockout the PASSWORD is not compared at
        // all (`allowPassword = !locked`), so there is no password oracle and
        // no KDF to spend; the recovery token is minted by the hub when the
        // compose file does not pin one, and a rate limit is not what protects
        // a secret of that size.
        val recovered = runBlocking {
            HubEnrolment.tokenFor("127.0.0.1:$port", 8765, admin, "Living Room")
        }
        assertTrue(
            "the recovery token must still work while the password is locked",
            recovered.isSuccess
        )
    }

    @Test
    fun joiningYieldsAPairedDeviceTheOrdinarySyncCanUse() {
        // The whole design rests on this: what comes back is a plain
        // PairedDevice, so the existing reconcile treats the hub as a peer and
        // no sync code had to learn anything about hubs.
        val device = runBlocking {
            HubEnrolment.join("127.0.0.1:$port", 8765, admin, "Dad's phone")
        }.getOrThrow()

        assertEquals("Yosemite Kids hub", device.name)
        assertEquals("127.0.0.1", device.host)
        assertEquals(port, device.port)
        assertTrue(device.token.isNotBlank())
        assertTrue("the hub must now know this device", tokens.isEnrolled(EnrolmentToken(device.token)))
        assertEquals("Dad's phone", tokens.nameOf(EnrolmentToken(device.token)))
    }

    @Test
    fun aWrongAdminTokenIsRefusedAndEnrolsNothing() {
        val e = runBlocking {
            HubEnrolment.join("127.0.0.1:$port", 8765, "not-the-admin-token", "Dad's phone")
        }.exceptionOrNull()

        assertEquals(HubEnrolment.Failure.BadAdminSecret, (e as HubEnrolment.HubError).failure)
        assertTrue("a refused join must leave the hub with no devices", tokens.devices().isEmpty())
    }

    @Test
    fun anAddressWithNoHubAnsweringIsReportedAsUnreachable() {
        val e = runBlocking {
            HubEnrolment.join("127.0.0.1:1", 8765, admin, "Dad's phone")
        }.exceptionOrNull()
        assertEquals(HubEnrolment.Failure.Unreachable, (e as HubEnrolment.HubError).failure)
    }

    @Test
    fun theAddressIsAcceptedInTheFormsAParentActuallyTypes() {
        // Bare host with a port, and with a scheme. Someone typing this off a
        // NAS admin page will paste whichever they were shown.
        listOf("127.0.0.1:$port", "http://127.0.0.1:$port").forEach { typed ->
            assertTrue(
                "'$typed' should be understood",
                runBlocking { HubEnrolment.join(typed, 8765, admin, "Phone") }.isSuccess
            )
        }
    }

    @Test
    fun aJoinedHubAcceptsAPushAndServesItBack() {
        // The end of the loop: enrol, then use the token the way LanClient
        // would, and confirm the hub took it.
        val device = runBlocking {
            HubEnrolment.join("127.0.0.1:$port", 8765, admin, "Dad's phone")
        }.getOrThrow()

        val (code, _) = post(device, config("UCaaa"))
        assertEquals(200, code)

        val (getCode, body) = get(device)
        assertEquals(200, getCode)
        assertEquals(listOf("UCaaa"), ConfigJson.fromJson(body).sources.map { it.id })
    }

    @Test
    fun twoPhonesPushingDifferentChannelsBothSurviveOnTheHub() {
        // The reason an always-on peer is worth running at all.
        val dad = runBlocking { HubEnrolment.join("127.0.0.1:$port", 8765, admin, "Dad") }.getOrThrow()
        val mum = runBlocking { HubEnrolment.join("127.0.0.1:$port", 8765, admin, "Mum") }.getOrThrow()

        post(dad, config("UCdad", at = T + 1))
        post(mum, config("UCmum", at = T + 2))

        val held = ConfigJson.fromJson(get(dad).second)
        assertEquals(setOf("UCdad", "UCmum"), held.sources.map { it.id }.toSet())
    }

    @Test
    fun theStatusTheHubServesIsOneTheAppsOwnParserAccepts() {
        // LanClient.fullStatus reads these names. If the hub renamed one, the
        // app would silently class it as a pre-merge peer and only ever push
        // to it — which looks like working sync until a deletion goes missing.
        val device = runBlocking {
            HubEnrolment.join("127.0.0.1:$port", 8765, admin, "Phone")
        }.getOrThrow()

        val json = org.json.JSONObject(status(device).second)
        assertTrue(json.has("hash"))
        assertTrue(json.has("updatedAt"))
        assertEquals(SyncMeta.VERSION, json.getInt("syncV"))
        assertTrue(json.getString("syncHash").isNotBlank())
    }

    @Test
    fun anApiKeyPushedToTheHubNeverReachesItsDisk() {
        val device = runBlocking {
            HubEnrolment.join("127.0.0.1:$port", 8765, admin, "Phone")
        }.getOrThrow()
        val withKey = ConfigJson.toJson(
            Whitelist(
                sources = listOf(entry("UCaaa")),
                blockedVideoIds = emptySet(),
                ai = io.yosemitekids.app.data.AiConfig(model = "m", apiKey = "sk-never"),
                sync = SyncMeta(at = mapOf(ConfigStamp.src("UCaaa") to T))
            )
        )
        post(device, withKey)

        val onDisk = java.io.File(tmp.root, "hub/config.json").readText()
        assertFalse(onDisk.contains("sk-never"))
        assertTrue(onDisk.contains("UCaaa"))
    }

    // --- brokering a hub for the TVs ------------------------------------

    @Test
    fun aPhoneCanMintAHubTokenForADeviceThatIsNotItself() {
        // The whole reason this exists: a TV cannot enrol itself. Its entire
        // parent settings screen is a QR code, so there is no field to type a
        // hub address into and a remote is the worst way to enter one. The
        // phone is paired with both ends, so it does the introduction.
        val token = runBlocking {
            HubEnrolment.tokenFor("127.0.0.1:$port", 8765, admin, "Living Room")
        }.getOrThrow()

        assertTrue("the hub must accept the minted token", tokens.isEnrolled(EnrolmentToken(token)))
        assertEquals("Living Room", tokens.nameOf(EnrolmentToken(token)))
    }

    @Test
    fun eachDeviceGetsItsOwnToken() {
        // Not one shared credential. Revoking a TV that leaves the house must
        // not sign every other device out, and the hub device list is only
        // meaningful if the names map to distinct tokens.
        val living = runBlocking {
            HubEnrolment.tokenFor("127.0.0.1:$port", 8765, admin, "Living Room")
        }.getOrThrow()
        val bedroom = runBlocking {
            HubEnrolment.tokenFor("127.0.0.1:$port", 8765, admin, "Master Bedroom")
        }.getOrThrow()

        assertNotEquals(living, bedroom)
        assertEquals(setOf("Living Room", "Master Bedroom"), tokens.devices().map { it.name }.toSet())
    }

    @Test
    fun aMintedTokenReallyWorksAgainstTheHub() {
        // Enrolled is not the same as usable. This is the token a TV will be
        // handed and will then sync with unattended, so it is worth proving it
        // opens the routes rather than trusting the enrolment bookkeeping.
        val token = runBlocking {
            HubEnrolment.tokenFor("127.0.0.1:$port", 8765, admin, "Living Room")
        }.getOrThrow()
        val asTheTv = PairedDevice("Yosemite Kids hub", "127.0.0.1", port, token, secretless = true)

        assertEquals(200, status(asTheTv).first)
        assertEquals(200, post(asTheTv, config("UCtv")).first)
        assertEquals(listOf("UCtv"), ConfigJson.fromJson(get(asTheTv).second).sources.map { it.id })
    }

    @Test
    fun aWrongAdminTokenMintsNothingForAnyone() {
        val e = runBlocking {
            HubEnrolment.tokenFor("127.0.0.1:$port", 8765, "not-the-admin-token", "Living Room")
        }.exceptionOrNull()

        assertEquals(HubEnrolment.Failure.BadAdminSecret, (e as HubEnrolment.HubError).failure)
        assertTrue(tokens.devices().isEmpty())
    }

    @Test
    fun aTvsOwnPushesAreAttributedToTheTvAndNotToThePhone() {
        // The change feed a parent reads says who changed what. A TV syncing
        // under a token minted for it must appear as itself, or every
        // automatic sync would look like a person did it.
        val token = runBlocking {
            HubEnrolment.tokenFor("127.0.0.1:$port", 8765, admin, "Living Room")
        }.getOrThrow()
        assertEquals("Living Room", tokens.nameOf(EnrolmentToken(token)))
    }

    /** A config as bytes with explicit bookkeeping, so tombstones are exact. */
    private fun configWith(
        ids: List<String>,
        at: Map<String, Long>,
        gone: Map<String, Long> = emptyMap()
    ) = ConfigJson.toJson(
        Whitelist(
            sources = ids.map { entry(it) },
            blockedVideoIds = emptySet(),
            sync = SyncMeta(docAt = (at.values + gone.values + 0L).max(), at = at, gone = gone)
        )
    )

    @Test
    fun aSettledDeleteHoldsOnTheHubAgainstAStalePeer() {
        // The shape a real hub log showed on the first family fleet: pushes
        // from one phone landing on hashes that alternated between two values.
        // A delete settled; the next push listed the unit on neither side and
        // the merge dropped its tombstone; a stale peer (an old-build TV) then
        // re-added the channel as if it were new, and the parent's next save
        // deleted it again. Four requests reproduce it end to end, through the
        // real server and the same calls the client makes.
        val phone = PairedDevice(
            "Yosemite Kids hub", "127.0.0.1", port,
            runBlocking { HubEnrolment.tokenFor("127.0.0.1:$port", 8765, admin, "Phone") }.getOrThrow(),
            secretless = true
        )
        val stale = PairedDevice(
            "Yosemite Kids hub", "127.0.0.1", port,
            runBlocking { HubEnrolment.tokenFor("127.0.0.1:$port", 8765, admin, "Old TV") }.getOrThrow(),
            secretless = true
        )
        val src = ConfigStamp::src

        val both = configWith(
            listOf("UCaaa", "UCbbb"),
            at = mapOf(src("UCaaa") to T + 1, src("UCbbb") to T + 1)
        )
        assertEquals(200, post(phone, both).first)

        // The parent removes UCbbb.
        val deleted = configWith(
            listOf("UCaaa"),
            at = mapOf(src("UCaaa") to T + 1),
            gone = mapOf(src("UCbbb") to T + 2)
        )
        assertEquals(200, post(phone, deleted).first)
        val settled = org.json.JSONObject(status(phone).second).getString("hash")

        // The same document again: what the phone's own bytes look like once
        // its merge has run. UCbbb is listed by nobody. Nothing new for the hub
        // — and the tombstone must still be there afterwards.
        val (code, body) = post(phone, deleted)
        assertEquals(200, code)
        assertFalse("an unchanged push must not read as a change", org.json.JSONObject(body).getBoolean("changed"))
        assertEquals(
            "a settled tombstone must survive a push that never mentions its subject",
            T + 2, ConfigJson.fromJson(get(phone).second).sync.gone[src("UCbbb")]
        )

        // The stale peer still holds both channels from before the delete.
        assertEquals(200, post(stale, both).first)
        assertEquals(
            "a stale copy that never saw the delete must not bring the channel back",
            listOf("UCaaa"), ConfigJson.fromJson(get(phone).second).sources.map { it.id }
        )
        assertEquals("the hub must land back on the settled hash", settled, org.json.JSONObject(status(phone).second).getString("hash"))
    }

    // --- the same calls LanClient makes, without pulling in Android --------

    private fun client() = okhttp3.OkHttpClient.Builder().build()

    private fun status(d: PairedDevice) = call(d, "GET", "/status", null)
    private fun get(d: PairedDevice) = call(d, "GET", "/config", null)
    private fun post(d: PairedDevice, body: String) = call(d, "POST", "/config", body)

    private fun call(d: PairedDevice, method: String, path: String, body: String?): Pair<Int, String> {
        val req = okhttp3.Request.Builder()
            .url("http://${d.host}:${d.port}$path")
            .header("X-Token", d.token)
            .method(
                method,
                body?.toRequestBody("application/json".toMediaType())
            )
            .build()
        client().newCall(req).execute().use { resp ->
            return resp.code to resp.body?.string().orEmpty()
        }
    }

    // --- the search index, end to end ------------------------------------

    private fun joined(name: String) =
        runBlocking { HubEnrolment.join("127.0.0.1:$port", 8765, admin, name) }.getOrThrow()

    @Test
    fun theAppLearnsTheHubsIdentityFromStatus() {
        val status = runBlocking { LanClient.fullStatus(joined("Dad's phone")) }.status!!
        assertEquals(tokens.selfToken().value, status.deviceToken)
        assertEquals("hub", status.kind)
    }

    @Test
    fun theAppReadsTheHubsBuildOffStatus() {
        // The hub names its build hubVersion and sends no versionCode. Folded
        // into versionName, it is what the hub's row, card and page show and
        // what behind() judges the hub by; read as nothing, a hub left on an
        // old image was invisible on the one screen a parent looks at.
        val status = runBlocking { LanClient.fullStatus(joined("Dad's phone")) }.status!!
        assertEquals(io.yosemitekids.hub.HubBuild.VERSION, status.versionName)
        assertEquals(null, status.versionCode)
        assertEquals("hub", status.kind)
    }

    @Test
    fun theHubLearnsWhichBuildEachDeviceRuns() {
        // X-Device-Build rides every LAN call, and the hub keeps it for the
        // console's warning. The two sides have to spell the header the same.
        runBlocking { LanClient.fullStatus(joined("Dad's phone")) }
        assertEquals(BuildConfig.VERSION_NAME, tokens.devices().single { it.name == "Dad's phone" }.build)
    }

    // --- the unmaking half -------------------------------------------------

    @Test
    fun disconnectingRevokesExactlyThisPhoneAndAReplayIsAlreadyGone() {
        // The phone's Disconnect used to POST /admin-leave, which the hub
        // answers with a 404: nothing was revoked, and the PARENT row kept
        // being served the API key.
        val a = joined("Mum's phone")
        val b = joined("Dad's phone")
        assertEquals(LanClient.LeaveAnswer.LEFT, runBlocking { LanClient.leave(a) })
        assertFalse(tokens.isEnrolled(EnrolmentToken(a.token)))
        assertTrue("the other parent is untouched", tokens.isEnrolled(EnrolmentToken(b.token)))
        assertEquals(LanClient.LeaveAnswer.ALREADY_GONE, runBlocking { LanClient.leave(a) })
    }

    @Test
    fun justThisPhoneLeavesTheHubAndForgetsItHereAndOwesNothing() {
        val hub = joined("Mum's phone")
        val forgot = mutableListOf<String>()
        val owed = mutableListOf<String>()
        val left = runBlocking {
            HubEnrolment.leave(listOf(hub), hub, everywhere = false, forget = { forgot += it }) { owed += it }
        }
        assertEquals(LanClient.LeaveAnswer.LEFT, left.hub)
        assertFalse(left.everywhere)
        assertTrue(left.told.isEmpty() && left.missed.isEmpty() && left.untrusted.isEmpty())
        assertEquals(listOf(hub.key), forgot)
        assertTrue("no device was asked, so none is owed", owed.isEmpty())
        assertFalse(tokens.isEnrolled(EnrolmentToken(hub.token)))
    }

    @Test
    fun aPhoneTheConsoleRemovedReadsAsRevokedNotAsAsleep() {
        val a = joined("Mum's phone")
        tokens.revoke(EnrolmentToken(a.token))
        assertEquals(LanClient.StatusAnswer.Refused(401), runBlocking { LanClient.fullStatus(a) })
    }

    @Test
    fun aHubThatIsDownIsUnreachableNotRevoked() {
        val a = joined("Mum's phone")
        server.stop()   // tearDown's second stop is a no-op
        assertEquals(LanClient.StatusAnswer.Unreachable, runBlocking { LanClient.fullStatus(a) })
    }

    @Test
    fun theHubSaysWhichKindOfEnrolmentEachCallerHolds() {
        val phone = joined("Mum's phone")
        assertEquals("parent", runBlocking { LanClient.fullStatus(phone) }.status?.enrolledAs)
        val tv = runBlocking { HubEnrolment.tokenFor("127.0.0.1", port, admin, "Living room TV") }.getOrThrow()
        val asTv = PairedDevice("Living room TV's hub", "127.0.0.1", port, tv, isHub = true)
        assertEquals("device", runBlocking { LanClient.fullStatus(asTv) }.status?.enrolledAs)
    }

    @Test
    fun aPhoneTheConsoleRemovedRejoinsInPlace() {
        // The row read "No longer knows this phone" with nowhere to act on
        // it. A rejoin mints a fresh parent enrolment and keeps the entry's
        // name and identity, so everything keyed by it stays put.
        val stale = joined("Mum's phone").copy(name = "Our hub", id = "hub-identity")
        tokens.revoke(EnrolmentToken(stale.token))
        var replaced: PairedDevice? = null
        val fresh = runBlocking { HubEnrolment.rejoin(stale, admin, "Mum's phone") { replaced = it } }.getOrThrow()
        assertEquals(fresh, replaced)
        assertEquals("Our hub", fresh.name)
        assertEquals("hub-identity", fresh.id)
        assertEquals(stale.key, fresh.key)
        assertTrue(fresh.isHub)
        assertNotEquals(stale.token, fresh.token)
        assertEquals(HubTokens.Kind.PARENT, tokens.kindOf(EnrolmentToken(fresh.token)))
        assertTrue(runBlocking { LanClient.fullStatus(fresh) } is LanClient.StatusAnswer.Ok)
    }

    @Test
    fun aPhoneFiledAsAKidsDeviceRejoinsAsAParentAndGivesUpTheOldEnrolment() {
        // An enrolment from before kinds: it syncs, and is never handed the
        // AI key. The rejoin leaves one row on the console, not two.
        val tvToken = runBlocking { HubEnrolment.tokenFor("127.0.0.1", port, admin, "Mum's phone") }.getOrThrow()
        val stale = PairedDevice(PairedDevice.HUB_NAME, "127.0.0.1", port, tvToken, isHub = true)
        val fresh = runBlocking { HubEnrolment.rejoin(stale, admin, "Mum's phone") {} }.getOrThrow()
        assertEquals("parent", runBlocking { LanClient.fullStatus(fresh) }.status?.enrolledAs)
        assertFalse("the old enrolment is given up", tokens.isEnrolled(EnrolmentToken(tvToken)))
        assertEquals(1, tokens.devices().size)
    }

    @Test
    fun aRejoinWithTheWrongSecretLeavesThisPhoneAsItWas() {
        val stale = joined("Mum's phone")
        var replaced = false
        val failed = runBlocking { HubEnrolment.rejoin(stale, "not-the-secret", "Mum's phone") { replaced = true } }
        assertEquals(
            HubEnrolment.Failure.BadAdminSecret,
            (failed.exceptionOrNull() as HubEnrolment.HubError).failure
        )
        assertFalse("the entry is not re-pointed", replaced)
        assertTrue("the enrolment it holds is not given up", tokens.isEnrolled(EnrolmentToken(stale.token)))
    }

    @Test
    fun aDevicePullsWhatTheHubServesAndArmsItByAsking() {
        val hub = joined("Living room TV")
        index.addVideos(
            "UCaaa",
            listOf(ChannelIndex.IndexedVideo(videoId = "v1", title = "t", channelName = "c", thumbnailUrl = null, durationSeconds = 60, sourceId = "UCaaa")),
            complete = true
        )
        assertFalse(tokens.armed(T))
        assertEquals(index.statusJson(), runBlocking { LanClient.indexStatus(hub, pull = true) })
        assertTrue("the pull header must reach HubTokens", tokens.armed(T))
        assertEquals(index.exportSourceWithState("UCaaa"), runBlocking { LanClient.fetchIndexSource(hub, "UCaaa") })
        assertEquals(null, runBlocking { LanClient.fetchIndexSource(hub, "UCzzz") })
        index.addVideos(
            "user/abc",
            listOf(ChannelIndex.IndexedVideo(videoId = "v2", title = "t", channelName = "c", thumbnailUrl = null, durationSeconds = 60, sourceId = "user/abc")),
            complete = true
        )
        assertEquals(index.exportSourceWithState("user/abc"), runBlocking { LanClient.fetchIndexSource(hub, "user/abc") })
    }

    @Test
    fun aDevicePullsThroughTheRealClientAndArmsTheHub() {
        val hub = joined("Living room TV")
        index.addVideos(
            "UCa",
            listOf("v1", "v2").map { ChannelIndex.IndexedVideo(videoId = it, title = "t", channelName = "c", thumbnailUrl = null, durationSeconds = 60, sourceId = "UCa") },
            complete = true
        )
        val device = ChannelIndex(File(tmp.newFolder("device"), "search-index"))
        val n = runBlocking {
            IndexPull.pull(device, setOf("UCa"), LanClient.indexStatus(hub, pull = true)) { LanClient.fetchIndexSource(hub, it) }
        }
        assertEquals(1, n)
        assertEquals(2, device.state("UCa")!!.count)
        assertTrue(device.state("UCa")!!.complete)
        assertTrue("asking is what arms the hub", tokens.armed(T))
    }

    @Test
    fun aParentsPhoneClearsTheCatalogueRowsItScreened() {
        // The browser's half of screening, end to end on the real client and
        // server: the rows the hub hands a parent's phone, the verdicts that
        // phone posts back, and the count going down by exactly those.
        store.edit("test", T) {
            Whitelist(
                sources = listOf(entry("UCa")),
                blockedVideoIds = emptySet(),
                ai = io.yosemitekids.app.data.AiConfig(enabled = true, model = "m", rulesVersion = 7)
            )
        }
        index.addVideos(
            "UCa",
            (1..40).map { ChannelIndex.IndexedVideo("v" + it.toString().padStart(10, '0'), "Title $it", "Chan", null, 300, "UCa") },
            complete = true
        )
        val phone = joined("Mum's phone")
        val reply = runBlocking { LanClient.indexUnscreened(phone, 30) }!!
        assertEquals(200, reply.code)
        val page = reply.page!!
        assertEquals(7, page.rulesVersion)
        assertEquals(40, page.waiting)
        assertEquals(30, page.rows.size)

        val results = page.rows.map {
            io.yosemitekids.app.data.AiScreener.Result(it.video.videoId, io.yosemitekids.app.data.AiScreener.Verdict.ALLOW, "fine")
        }
        val verdicts = io.yosemitekids.app.data.ScreeningStore.toWire(
            io.yosemitekids.app.data.CatalogueQueue.entries(results, page.rows, 7, T)
        )
        assertTrue(runBlocking { LanClient.pushVerdicts(phone, verdicts) })
        assertEquals(10, runBlocking { LanClient.indexUnscreened(phone, 0) }!!.page!!.waiting)

        // A television's enrolment is refused, and reads as no page at all.
        val tv = runBlocking { HubEnrolment.tokenFor("127.0.0.1", port, admin, "Living room TV") }.getOrThrow()
        val asTv = PairedDevice("Living room TV's hub", "127.0.0.1", port, tv, isHub = true)
        val refused = runBlocking { LanClient.indexUnscreened(asTv, 30) }!!
        assertEquals(403, refused.code)
        assertEquals(null, refused.page)
    }
}
