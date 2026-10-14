package io.yosemitekids.hub

import java.io.File

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.CrawlWords
import io.yosemitekids.app.data.BuildSkew
import io.yosemitekids.app.data.EnrolmentToken

import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigMerge
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.PAUSE_UNTIL_RESUMED
import io.yosemitekids.app.data.KidRefs
import io.yosemitekids.app.data.Page
import io.yosemitekids.app.data.SettingsLines
import io.yosemitekids.app.data.SettingsSurface
import io.yosemitekids.app.data.Where
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.HttpURLConnection
import java.net.URL

/**
 * The admin GUI: its session gate, its throttle, and what an edit made in a
 * browser actually becomes on disk.
 *
 * The last of those is the one worth having. A hub edit that is not stamped
 * carries no causality and loses to the first peer that syncs, so a parent
 * changing something on the NAS would watch it silently revert — a failure
 * that looks like the hub being broken and is invisible in any test that only
 * checks the file afterwards.
 */
class HubWebTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val admin = "test-admin-token"
    private var clock = 1_780_000_000_000L

    private lateinit var store: HubStore
    private lateinit var tokens: HubTokens
    private lateinit var server: HubServer
    private var port = 0

    @Before
    fun setUp() {
        val dir = tmp.newFolder("hub")
        store = HubStore(dir)
        tokens = HubTokens(dir)
        server = HubServer(store, tokens, 0, admin, "/data") { clock }
        port = server.start()
    }

    @After
    fun tearDown() = server.stop()

    // --- the session gate -----------------------------------------------

    @Test
    fun theApiSaysNothingWithoutASession() {
        val (code, _) = call("/api/state")
        assertEquals("family data must not be readable without signing in", 401, code)
    }

    @Test
    fun thePageItselfIsServedToAnyone() {
        // It contains no family data — every byte of that arrives later over
        // /api, behind the session. Gating the shell would only mean a parent
        // gets a 401 instead of a sign-in box.
        val (code, body) = call("/")
        assertEquals(200, code)
        assertTrue(body.contains("Yosemite Kids hub"))
    }

    @Test
    fun signingInWithTheAdminTokenOpensASession() {
        val session = signIn()
        assertNotNull(session)
        assertEquals(200, call("/api/state", cookie = session).first)
    }

    @Test
    fun aWrongTokenOpensNothing() {
        val (code, _) = post("/login", JSONObject().put("token", "not-it").toString())
        assertEquals(401, code)
    }

    @Test
    fun signingOutClosesTheSession() {
        val session = signIn()!!
        assertEquals(200, post("/logout", "{}", cookie = session).first)
        assertEquals(401, call("/api/state", cookie = session).first)
    }

    @Test
    fun aSessionDoesNotOutliveItsTtl() {
        val session = signIn()!!
        clock += HubSessions.SESSION_TTL_MS + 1
        assertEquals(401, call("/api/state", cookie = session).first)
    }

    @Test
    fun guessingTheAdminTokenIsThrottled() {
        // The login form is what makes the admin token guessable at all: before
        // the GUI it could only be presented programmatically. Refusing beats
        // slowing — a parent mistyping twice is unaffected, and something trying
        // thousands is stopped rather than merely inconvenienced.
        repeat(HubSessions.MAX_ATTEMPTS) {
            assertEquals(401, post("/login", JSONObject().put("token", "wrong$it").toString()).first)
        }
        assertEquals(429, post("/login", JSONObject().put("token", "wrong").toString()).first)

        // The lockout is a wait, not a wall: once the window has passed a
        // guess is a plain refusal again.
        //
        // This used to assert that the real token was refused during the
        // lockout as well. It no longer is, deliberately — the admin token is
        // the RECOVERY credential, 96 bits of hex that a rate limit does not
        // protect, and refusing it meant anyone who merely wanted a family
        // shut out of their own hub had only to keep failing. A password,
        // right or wrong, still waits:
        // HubServerTest.theRecoveryTokenIsTheWayBackInWhileTheLockoutHolds.
        clock += HubSessions.LOCKOUT_WINDOW_MS + 1
        assertEquals(401, post("/login", JSONObject().put("token", "still wrong").toString()).first)
        assertEquals(200, post("/login", JSONObject().put("token", admin).toString()).first)
    }

    @Test
    fun aCrossSiteRequestIsRefusedEvenWithAValidSession() {
        // The session is a header and no cookie rides anywhere, so a page on
        // another site cannot present it by accident - but a page that
        // somehow held it still must not be able to use it from elsewhere.
        // Same reasoning as /pair-request in the app.
        //
        // Over a raw socket because HttpURLConnection silently drops Origin —
        // it is on the JDK list of restricted headers. Sent through that, this
        // test passed while proving nothing, which is worse than not having it.
        val session = signIn()!!
        val status = rawRequest(
            "GET /api/state HTTP/1.1",
            "Host: 127.0.0.1:$port",
            "Origin: http://evil.example",
            "${HubServer.SESSION_HEADER}: $session"
        )
        assertEquals(403, status)
    }

    @Test
    fun aSameOriginRequestOverTheSameSocketIsAllowed() {
        // The control. Without it the test above would also pass if the server
        // simply refused everything that arrived over a raw socket.
        val session = signIn()!!
        val status = rawRequest(
            "GET /api/state HTTP/1.1",
            "Host: 127.0.0.1:$port",
            "Origin: http://127.0.0.1:$port",
            "${HubServer.SESSION_HEADER}: $session"
        )
        assertEquals(200, status)
    }

    // --- editing ---------------------------------------------------------

    @Test
    fun aChannelAddedInTheBrowserIsStamped() {
        // THE property. An unstamped edit has no causality, so the next merge
        // with any peer discards it and the parent watches their change revert.
        val session = signIn()!!
        assertEquals(200, post("/api/channels", JSONObject().put("add", "@Numberphile").toString(), session).first)

        val config = store.load()
        assertEquals(listOf("@Numberphile"), config.sources.map { it.id })
        assertTrue(
            "the new channel must carry a stamp",
            config.sync.at.keys.any { it.contains("@Numberphile") }
        )
    }

    @Test
    fun aHubEditSurvivesAMergeWithAPeerThatNeverSawIt() {
        // The same property, proved the way it actually matters: against the
        // merge, not against the file.
        val session = signIn()!!
        post("/api/channels", JSONObject().put("add", "@Numberphile").toString(), session)
        val afterEdit = store.raw()!!

        // A peer whose document predates the edit entirely.
        val stalePeer = ConfigJson.toJson(store.load().copy(sources = emptyList(), sync = io.yosemitekids.app.data.SyncMeta.EMPTY))
        val merged = ConfigMerge.merge(afterEdit, stalePeer).merged ?: afterEdit

        assertEquals(
            "the hub's own edit must not lose to a peer that never had it",
            listOf("@Numberphile"),
            ConfigJson.fromJson(merged).sources.map { it.id }
        )
    }

    @Test
    fun removingAChannelInTheBrowserRemovesIt() {
        val session = signIn()!!
        post("/api/channels", JSONObject().put("add", "@One").toString(), session)
        post("/api/channels", JSONObject().put("add", "@Two").toString(), session)
        assertEquals(200, post("/api/channels", JSONObject().put("remove", "@One").toString(), session).first)

        assertEquals(listOf("@Two"), store.load().sources.map { it.id })
    }

    @Test
    fun textThatIsNotAChannelIsReportedRatherThanSilentlyAdded() {
        val session = signIn()!!
        val (code, body) = post("/api/channels", JSONObject().put("add", "hello there").toString(), session)
        assertEquals(200, code)
        assertEquals(0, JSONObject(body).getInt("added"))
        assertTrue(store.load().sources.isEmpty())
    }

    // --- who a paste is for (SourceDoor, guard 86) --------------------------

    private fun paste(text: String, session: String, vararg kids: String): JSONObject {
        val body = JSONObject().put("add", text).put("kids", org.json.JSONArray().also { a -> kids.forEach { a.put(it) } })
        val (code, reply) = post("/api/channels", body.toString(), session)
        assertEquals(200, code)
        return JSONObject(reply)
    }

    @Test
    fun aConsolePasteForOneKidLandsForThatKidOnly() {
        val session = signIn()!!
        seedFamily()
        paste("@One", session, "11111111")
        assertEquals(setOf("11111111"), store.load().sources.single { it.id == "@One" }.profileIds)
    }

    @Test
    fun aPasteNamingEveryKidLandsForEveryoneKidsAddedLaterIncluded() {
        val session = signIn()!!
        seedFamily()
        paste("@One", session, "11111111", "22222222")
        assertTrue(store.load().sources.single { it.id == "@One" }.profileIds.isEmpty())
    }

    @Test
    fun aPasteNamingNoKidThatExistsAddsNothingAndSaysWhy() {
        // A kid removed while the form was open: refused, never widened to
        // everyone - and the paste's blocked videos wait with it.
        val session = signIn()!!
        seedFamily()
        val before = store.load()
        val reply = paste("@One\nhttps://www.youtube.com/watch?v=dQw4w9WgXcQ", session, "33333333")
        assertEquals(0, reply.getInt("added"))
        assertEquals("NO_SUCH_KID", reply.getString("why"))
        assertEquals(before.sources, store.load().sources)
        assertEquals(before.blockedVideoIds, store.load().blockedVideoIds)
    }

    @Test
    fun aPasteWithNoKidsFieldLandsForEveryoneAsAPageCachedBeforeTheQuestionSendsIt() {
        val session = signIn()!!
        seedFamily()
        assertEquals(200, post("/api/channels", JSONObject().put("add", "@One").toString(), session).first)
        assertTrue(store.load().sources.single { it.id == "@One" }.profileIds.isEmpty())
    }

    // --- devices ---------------------------------------------------------

    @Test
    fun theBrowserNeverSeesADeviceToken() {
        // A page has no use for a bearer credential it can only hand back, and
        // rendering one puts it in a screenshot, a scroll-back and a support
        // email. It gets a short reference and revokes by that.
        val session = signIn()!!
        val code = tokens.startEnrolment("A phone", clock)!!
        val token = tokens.approve(code, clock).getOrThrow()

        val body = call("/api/state", cookie = session).second
        assertFalse("a device token must never reach the page", body.contains(token.value))
        assertTrue(body.contains(HubWeb.deviceRef(token)))
    }

    @Test
    fun theConsoleCannotApproveACodeButCanRemoveADevice() {
        val session = signIn()!!
        val code = tokens.startEnrolment("A phone", clock)!!

        // A token minted here would be handed to no device: the phone that
        // asked approves its own code where the password is typed. An older
        // cached console still posting one gets a refusal, not an orphan row.
        assertNotEquals(200, post("/api/devices", JSONObject().put("approve", code).toString(), session).first)
        assertTrue(tokens.devices().isEmpty())

        tokens.approve(code, clock)
        val ref = HubWeb.deviceRef(tokens.devices().single().token)
        assertEquals(200, post("/api/devices", JSONObject().put("revoke", ref).toString(), session).first)
        assertTrue(tokens.devices().isEmpty())
    }

    @Test
    fun stateSaysEachEnrolmentsKindAndThatTheRecoveryTokenIsPinned() {
        val session = signIn()!!
        tokens.approve(tokens.startEnrolment("Mum's phone", clock)!!, clock, HubTokens.Kind.PARENT)
        tokens.approve(tokens.startEnrolment("Living Room TV", clock)!!, clock)
        tokens.startEnrolment("Something knocking", clock)

        val state = JSONObject(call("/api/state", session).second)
        val kinds = state.getJSONArray("devices").let { a -> (0 until a.length()).associate { a.getJSONObject(it).getString("name") to a.getJSONObject(it).getString("kind") } }
        assertEquals(mapOf("Mum's phone" to "parent", "Living Room TV" to "device"), kinds)
        // This server is built with an environment token, so it is pinned.
        assertTrue(state.getJSONObject("hub").getBoolean("recoveryPinned"))
        val pending = state.getJSONArray("pending").getJSONObject(0)
        assertEquals("Something knocking", pending.getString("name"))
        assertFalse("the page lists who asked, never half a credential", pending.has("code"))
    }

    // --- parity ----------------------------------------------------------

    @Test
    fun theHubServesExactlyThePagesThePhoneNavigates() {
        // Also a build guard, deliberately. The guard catches it before a
        // commit; this catches it in a build where the guard was not run, and
        // states the rule where a reader of :hub will meet it.
        val phonePages = Page.values().map { HubWeb.pageIdOf(it) }.toSet()
        assertEquals(phonePages, HubWeb.pages.map { it.id }.toSet())
    }

    @Test
    fun pageTitlesComeFromTheManifest() {
        // One spelling for both faces: the listing page was "How videos are
        // listed" in seven places, and outlived what it named. The ids stay
        // literal for guard 3 and the roadmap's anchor.
        HubWeb.pages.forEach { p -> assertEquals(Page.valueOf(p.id.uppercase()).title, p.title) }
        assertEquals("Home screen & lists", HubWeb.pages.single { it.id == "listing" }.title)
    }

    @Test
    fun everyGroupMarkedReadyOnTheHubBelongsToAPageTheHubServes() {
        val served = HubWeb.pages.map { it.id }.toSet()
        SettingsSurface.sections
            .filter { it.where != Where.PHONE && it.hubReady }
            .forEach {
                assertTrue(
                    "${it.id} is ready on the hub but its page is not served",
                    HubWeb.pageIdOf(it.page) in served
                )
            }
    }

    @Test
    fun whatIsStillMissingIsNamedForTheParentRatherThanCounted() {
        // The page tells a parent which settings they still need a phone for,
        // on the page where they went looking. "Six outstanding" would not
        // help anyone decide anything.
        val session = signIn()!!
        val hub = JSONObject(call("/api/state", cookie = session).second).getJSONObject("hub")
        val outstanding = hub.getJSONArray("outstanding")
        assertEquals(SettingsSurface.outstandingOnHub().size, outstanding.length())
        if (outstanding.length() > 0) {
            val first = outstanding.getJSONObject(0)
            assertTrue(first.getString("title").isNotBlank())
            assertTrue("and says which page it lives on", first.getString("page").isNotBlank())
        }
    }

    @Test
    fun theBrowserIsShippedExactlyTheControlsTheManifestDeclaresForThisFace() {
        // The bridge guard 26(b) rests on. It proves a control is generically
        // rendered *or* hand-built by reading index.html; that only means
        // anything if the page is handed the same list this manifest declares
        // — one short and a control renders nowhere with nothing failing.
        val session = signIn()!!
        val shipped = JSONObject(call("/api/state", cookie = session).second)
            .getJSONArray("controls")
        val ids = (0 until shipped.length()).map { shipped.getJSONObject(it).getString("id") }
        assertEquals(SettingsSurface.hubControls().map { it.id }, ids)

        (0 until shipped.length()).forEach { i ->
            val c = shipped.getJSONObject(i)
            assertTrue("${c.getString("id")} has no label", c.getString("label").isNotBlank())
            assertTrue("${c.getString("id")} has no group", c.getString("group").isNotBlank())
            assertEquals(
                "${c.getString("id")} is titled in its group's own words",
                SettingsSurface.section(c.getString("group")).title, c.getString("groupTitle")
            )
            assertTrue("${c.getString("id")} has no page", c.getString("page").isNotBlank())
        }
        // The API key is the case that matters, and what travels is the
        // DECLARATION, never the value. It has to be CUSTOM: the generic
        // renderer reads a control's value straight out of `config`, so a
        // TEXT control here would be a field asking to be filled in with a
        // credential the page must never hold.
        val key = (0 until shipped.length()).map { shipped.getJSONObject(it) }
            .single { it.getString("id") == "ai-api-key" }
        assertEquals("CUSTOM", key.getString("kind"))
        assertFalse(
            "the config shipped to the browser names an apiKey field at all",
            JSONObject(call("/api/state", cookie = session).second)
                .getJSONObject("config").getJSONObject("ai").has("apiKey")
        )
    }

    @Test
    fun aControlCanClearItsValueFromTheBrowser() {
        // "Off", "Auto" and "All" are the key's ABSENCE, not a JSON null:
        // ConfigJson asks has() before getInt in half a dozen places. A page
        // that could set a rule and never clear it is worse than no page.
        val session = signIn()!!
        assertEquals(200, post("/api/config", JSONObject().put("pageSize", 20).toString(), session).first)
        assertEquals(20, store.load().pageSize)

        assertEquals(
            200,
            post("/api/config", JSONObject().put("pageSize", JSONObject.NULL).toString(), session).first
        )
        assertEquals(null, store.load().pageSize)
    }

    @Test
    fun aRuleClearedFromTheBrowserComesBackAsNoRule() {
        val session = signIn()!!
        val limits = JSONObject().put("session", 30).put("minVideoMinutes", 4)
        post("/api/config", JSONObject().put("limits", limits).toString(), session)
        assertEquals(4, store.load().limits.minVideoMinutes)

        // The browser rebuilds the object without the key, which is what the
        // generic renderer does for an emptied number field.
        post("/api/config", JSONObject().put("limits", JSONObject().put("session", 30)).toString(), session)
        assertEquals(null, store.load().limits.minVideoMinutes)
        assertEquals(30, store.load().limits.sessionMinutes)
    }

    @Test
    fun aPauseFurtherOutThanTheBoundIsRefusedAndANormalOneIsNot() {
        // The hub reads no calendar: "until midnight" is computed in the
        // parent's browser and arrives as an instant, so the hub bounds what it
        // will accept rather than trusting it.
        val session = signIn()!!
        val tooFar = clock + 10L * 24 * 60 * 60 * 1000
        post(
            "/api/config",
            JSONObject().put("limits", JSONObject().put("pausedUntil", tooFar)).toString(),
            session
        )
        assertEquals(null, store.load().limits.pausedUntilMillis)

        val tonight = clock + 6L * 60 * 60 * 1000
        post(
            "/api/config",
            JSONObject().put("limits", JSONObject().put("pausedUntil", tonight)).toString(),
            session
        )
        assertEquals(tonight, store.load().limits.pausedUntilMillis)
    }

    @Test
    fun aPauseAlreadyInTheConfigIsNotJudgedByThisContainersClock() {
        // The bound applies to what the browser just changed, never to the
        // whole document. A phone sets a pause against its own clock, and a
        // blanket clamp would mean an unrelated edit made on the NAS silently
        // un-paused a family.
        val session = signIn()!!
        val far = clock + 10L * 24 * 60 * 60 * 1000
        store.edit("test", clock) { it.copy(limits = it.limits.copy(pausedUntilMillis = far)) }

        post("/api/config", JSONObject().put("sponsorSkip", false).toString(), session)
        assertEquals(far, store.load().limits.pausedUntilMillis)
    }

    // --- the open-ended pause, through a browser ---------------------------

    /** Ada, paused until a grown-up turns it back on, in a family paused the same way. */
    private fun seedOpenPause() {
        store.edit("test", clock) {
            it.copy(
                limits = it.limits.copy(pausedUntilMillis = PAUSE_UNTIL_RESUMED),
                profiles = listOf(
                    io.yosemitekids.app.data.Profile(
                        id = "11111111", name = "Ada",
                        limits = io.yosemitekids.app.data.Limits(pausedUntilMillis = PAUSE_UNTIL_RESUMED)
                    )
                )
            )
        }
    }

    @Test
    fun aConsoleEditKeepsAnOpenEndedPause() {
        // What a console from before pausedOpen sends back: the limits it was
        // handed, with Long.MAX_VALUE as JavaScript prints it. org.json reads
        // that as a BigInteger whose long value wraps negative, which read as
        // a lapsed pause: a rename lifted the pause, stamped the lift and
        // pushed it to every device.
        seedOpenPause()
        val stamp = store.load().sync.at[ConfigStamp.kidPause("11111111")]
        val session = signIn()!!
        val js = "9223372036854776000"
        val body = """{"limits":{"pausedUntil":$js},""" +
            """"profiles":[{"id":"11111111","name":"Ada Lovelace","limits":{"pausedUntil":$js}}]}"""
        assertEquals(200, post("/api/config", body, session).first)

        val after = store.load()
        assertEquals("the rename lands", "Ada Lovelace", after.profiles.single().name)
        assertEquals(PAUSE_UNTIL_RESUMED, after.profiles.single().limits.pausedUntilMillis)
        assertEquals(PAUSE_UNTIL_RESUMED, after.limits.pausedUntilMillis)
        assertEquals(
            "a pause nobody touched is not stamped as an edit",
            stamp, after.sync.at[ConfigStamp.kidPause("11111111")]
        )
    }

    @Test
    fun theConsoleSeesAnOpenPauseByName() {
        seedOpenPause()
        val tonight = clock + 3_600_000
        store.edit("test", clock) { it.copy(limits = it.limits.copy(pausedUntilMillis = tonight)) }

        val config = JSONObject(HubWeb.state(store, tokens, "/data", clock)).getJSONObject("config")
        val ada = config.getJSONArray("profiles").getJSONObject(0).getJSONObject("limits")
        assertTrue("the open-ended pause travels by name", ada.optBoolean("pausedOpen"))
        assertFalse("never as a number a browser would round", ada.has("pausedUntil"))
        val family = config.getJSONObject("limits")
        assertEquals("a timed pause keeps its number", tonight, family.getLong("pausedUntil"))
        assertFalse(family.has("pausedOpen"))
    }

    @Test
    fun aPatchNamingAnOpenPauseKeepsTheSentinel() {
        seedOpenPause()
        val before = store.load().sync.at
        val session = signIn()!!
        // As the console sends a kid back: the profile it was handed, which
        // names the pause rather than numbering it.
        fun named(): String {
            val kids = JSONObject(ConfigJson.toJson(store.load())).getJSONArray("profiles")
            kids.getJSONObject(0).getJSONObject("limits").apply { remove("pausedUntil"); put("pausedOpen", true) }
            return JSONObject().put("profiles", kids).toString()
        }
        assertEquals(200, post("/api/config", named(), session).first)
        assertEquals(PAUSE_UNTIL_RESUMED, store.load().profiles.single().limits.pausedUntilMillis)
        assertEquals("an edit that changed nothing stamps nothing", before, store.load().sync.at)

        // And from no pause at all, the name sets it.
        store.edit("test", clock) {
            it.copy(profiles = it.profiles.map { p -> p.copy(limits = p.limits.copy(pausedUntilMillis = null)) })
        }
        post("/api/config", named(), session)
        assertEquals(PAUSE_UNTIL_RESUMED, store.load().profiles.single().limits.pausedUntilMillis)
    }

    // --- the parent's sentences, from :core --------------------------------

    @Test
    fun stateShipsTheRootLinesFromCore() {
        seedOpenPause()
        store.edit("test", clock) {
            it.copy(
                limits = it.limits.copy(pausedUntilMillis = null),
                autoplayNext = false, qualityTv = 1080, blockedVideoIds = setOf("v1", "v2")
            )
        }
        val s = JSONObject(HubWeb.state(store, tokens, "/data", clock))
        val lines = s.getJSONObject("lines")
        val config = store.load()
        assertEquals(SettingsLines.playback(false, 1080, null), lines.getString("playback"))
        assertEquals(SettingsLines.screening(config.ai.enabled, 0, 2), lines.getString("screening"))
        assertEquals(SettingsLines.screeningTile(config.ai.enabled), lines.getJSONObject("screeningTile").getString("text"))
        assertEquals(
            SettingsLines.listing(0, config.showVideoAge, config.channelLayout, config.channelOrder),
            lines.getString("listing")
        )
        val ada = lines.getJSONObject("pause").getJSONObject("kids").getJSONObject("11111111")
        assertEquals(SettingsLines.pauseState(PAUSE_UNTIL_RESUMED, clock), ada.getString("state"))
        assertEquals("Turn off Ada's watching", ada.getString("heading"))
        assertFalse("no family pause, no state to draw", lines.getJSONObject("pause").getJSONObject("family").has("state"))
        assertEquals(SettingsLines.words(), s.getJSONObject("words").toMap())
        assertEquals(SettingsLines.rates, (0 until s.getJSONArray("rates").length()).map { s.getJSONArray("rates").getJSONObject(it).getInt("value") })
    }

    @Test
    fun aRateOffCoresListIsRefusedByName() {
        seedFamily()
        val session = signIn()!!
        val edit = JSONObject().put("id", "UCaaa").put("multiplier", 200)
        val (code, body) = post("/api/channels", JSONObject().put("edit", edit).toString(), session)
        assertEquals(200, code)
        assertEquals("BAD_RATE", JSONObject(body).optString("why"))
        assertEquals("the stored rate stays", 100, store.load().sources.single { it.id == "UCaaa" }.timeMultiplierPercent)
    }

    @Test
    fun anAgeOffTheRangeKeepsTheStoredOne() {
        seedFamily()
        store.edit("test", clock) { it.copy(profiles = it.profiles.map { p -> p.copy(age = 6) }) }
        val session = signIn()!!
        fun withAge(age: Any?): String {
            val kids = JSONObject(ConfigJson.toJson(store.load())).getJSONArray("profiles")
            kids.getJSONObject(0).put("age", age ?: JSONObject.NULL)
            return JSONObject().put("profiles", kids).toString()
        }
        post("/api/config", withAge(40), session)
        assertEquals(6, store.load().profiles.first().age)
        post("/api/config", withAge(9), session)
        assertEquals(9, store.load().profiles.first().age)
        post("/api/config", withAge(null), session)
        assertEquals("null is not set, and never fails the document", null, store.load().profiles.first().age)
    }

    // --- the console's pause, by name --------------------------------------

    @Test
    fun thePauseRouteTakesTheOpenEndedPauseByName() {
        seedFamily()
        val session = signIn()!!
        fun pause(body: JSONObject): JSONObject {
            val (code, reply) = post("/api/pause", body.toString(), session)
            assertEquals(200, code)
            return JSONObject(reply)
        }
        fun leo() = store.load().profile("11111111")!!.limits.pausedUntilMillis

        val open = pause(JSONObject().put("kid", "11111111").put("open", true))
        assertTrue(open.getBoolean("paused"))
        assertEquals("OK", open.getString("why"))
        assertEquals("the sentinel, which no browser could have sent as a number", PAUSE_UNTIL_RESUMED, leo())
        assertEquals("the family is untouched", null, store.load().limits.pausedUntilMillis)

        pause(JSONObject().put("kid", "11111111").put("resume", true))
        assertEquals(null, leo())

        val tonight = clock + 3_600_000L
        pause(JSONObject().put("until", tonight))
        assertEquals("no kid named is everyone", tonight, store.load().limits.pausedUntilMillis)
    }

    @Test
    fun thePauseRouteRefusesByNameAndNeverResumesByAccident() {
        seedFamily()
        val session = signIn()!!
        HubWeb.pauseKid(store, "test", clock, "11111111", PAUSE_UNTIL_RESUMED)
        val before = store.load()
        fun pause(body: JSONObject) = JSONObject(post("/api/pause", body.toString(), session).second)

        assertEquals("NO_SUCH_KID", pause(JSONObject().put("kid", "99999999").put("open", true)).getString("why"))
        // A garbled instant is out of bounds, not "off": a page that meant
        // to pause must not lift the pause a phone set.
        assertEquals("BAD_UNTIL", pause(JSONObject().put("kid", "11111111").put("until", 0)).getString("why"))
        assertEquals("BAD_UNTIL", pause(JSONObject().put("kid", "11111111").put("until", clock + 3 * 86_400_000L)).getString("why"))
        assertEquals("nothing moved, and nothing was stamped", before, store.load())
        assertEquals("a body naming no pause at all is refused", 400, post("/api/pause", "{\"kid\":\"11111111\"}", session).first)
    }

    // --- editing plain config ---------------------------------------------

    @Test
    fun aTogglePatchedFromTheBrowserIsStampedAndSurvivesAMerge() {
        val session = signIn()!!
        assertEquals(200, post("/api/config", JSONObject().put("sponsorSkip", false).toString(), session).first)

        val after = store.load()
        assertFalse(after.sponsorSkip)
        // Against the merge, not against the file: an unstamped edit looks
        // fine on disk and loses on the next sync.
        val stale = ConfigJson.toJson(after.copy(sponsorSkip = true, sync = io.yosemitekids.app.data.SyncMeta.EMPTY))
        val merged = ConfigMerge.merge(store.raw(), stale).merged ?: store.raw()!!
        assertFalse(ConfigJson.fromJson(merged).sponsorSkip)
    }

    @Test
    fun aBrowserCannotSetTheApiKeyHoweverItAsks() {
        // The hub strips secrets on the way to disk, so a key set here would
        // appear to work, ride out to every device in the next push, and then
        // be gone after a restart.
        val session = signIn()!!
        val ai = JSONObject().put("enabled", true).put("model", "m").put("apiKey", "sk-nope")
        post("/api/config", JSONObject().put("ai", ai).toString(), session)

        assertEquals("m", store.load().ai.model)
        assertFalse(java.io.File(tmp.root, "hub/config.json").readText().contains("sk-nope"))
    }

    // --- the pinned hero --------------------------------------------------
    //
    // The browser sends one kid's row as ids in the parent's order and the
    // hub mints every rank through Pins.withRow in :core. That division is
    // the whole point: the cap, the RANK_STEP spacing and the fail-closed
    // filter exist once, for both faces, and a page cannot acquire an opinion
    // about any of them.

    /** Three channels and two kids, as a family that has curated anything holds them. */
    private fun seedFamily() {
        store.edit("test", clock) {
            it.copy(
                sources = listOf(
                    io.yosemitekids.app.data.WhitelistEntry(
                        "UCaaa", "https://www.youtube.com/channel/UCaaa", "Bluey",
                        io.yosemitekids.app.data.SourceKind.CHANNEL
                    ),
                    io.yosemitekids.app.data.WhitelistEntry(
                        "UCbbb", "https://www.youtube.com/channel/UCbbb", "Numberblocks",
                        io.yosemitekids.app.data.SourceKind.CHANNEL
                    ),
                    io.yosemitekids.app.data.WhitelistEntry(
                        "UCccc", "https://www.youtube.com/channel/UCccc", "Sibling only",
                        io.yosemitekids.app.data.SourceKind.CHANNEL,
                        profileIds = setOf("22222222")
                    ),
                    io.yosemitekids.app.data.WhitelistEntry(
                        "UCddd", "https://www.youtube.com/channel/UCddd", "Alphablocks",
                        io.yosemitekids.app.data.SourceKind.CHANNEL
                    ),
                    io.yosemitekids.app.data.WhitelistEntry(
                        "UCeee", "https://www.youtube.com/channel/UCeee", "Hey Duggee",
                        io.yosemitekids.app.data.SourceKind.CHANNEL
                    )
                ),
                profiles = listOf(
                    io.yosemitekids.app.data.Profile(id = "11111111", name = "Leo"),
                    io.yosemitekids.app.data.Profile(id = "22222222", name = "Mia")
                )
            )
        }
    }

    /** A `home` patch shaped exactly as index.html sends one: ids in order, rank as position. */
    private fun pinBody(kid: String?, vararg srcIds: String): String {
        val arr = org.json.JSONArray()
        srcIds.forEachIndexed { i, id ->
            arr.put(JSONObject().put("src", id).put("rank", i).also { o -> kid?.let { o.put("kid", it) } })
        }
        return JSONObject().put("home", JSONObject().put("pins", arr)).toString()
    }

    @Test
    fun theBrowsersRanksAreIgnoredAndTheHubMintsItsOwn() {
        // The page sends positions. If the hub stored them, the next insert
        // between two cards would have nowhere to land and a reorder would
        // renumber the row — stamping every card instead of the one that
        // moved, which is exactly what Pin.rank exists to avoid.
        val session = signIn()!!
        seedFamily()
        assertEquals(200, post("/api/config", pinBody("11111111", "UCaaa", "UCbbb"), session).first)

        val pins = io.yosemitekids.app.data.Pins.rowOf(store.load().pins, "11111111")
        assertEquals(listOf("UCaaa", "UCbbb"), pins.map { it.sourceId })
        assertEquals(
            listOf(io.yosemitekids.app.data.Pins.RANK_STEP, 2 * io.yosemitekids.app.data.Pins.RANK_STEP),
            pins.map { it.rank }
        )
    }

    @Test
    fun aReorderFromTheBrowserStampsOnlyTheCardsThatHadToMove() {
        // Three cards, the last one dragged to the front. That is one card's
        // worth of change and it must cost one unit's worth of stamp — the
        // whole reason Pin.rank is a value rather than an array position. A
        // renumbering editor would stamp all three, and the merge would then
        // have to arbitrate two parents' edits where there was one.
        val session = signIn()!!
        seedFamily()
        post("/api/config", pinBody("11111111", "UCaaa", "UCbbb", "UCddd"), session)
        val was = store.load().sync.at.filterKeys { it.startsWith("home.pin|") }
        assertEquals(3, was.size)

        clock += 60_000
        post("/api/config", pinBody("11111111", "UCddd", "UCaaa", "UCbbb"), session)
        val now = store.load().sync.at.filterKeys { it.startsWith("home.pin|") }

        assertEquals(
            "one card moved, so one stamp moved",
            1,
            now.count { (k, v) -> v != was[k] }
        )
        assertTrue(
            "and it is the card the parent dragged",
            now.getValue("home.pin|11111111|UCddd") > was.getValue("home.pin|11111111|UCddd")
        )
    }

    @Test
    fun aCardLeftOutOfTheObjectIsAnUnpinAndTheRestOfTheRowsHaveToBeCopiedAcross() {
        // The hazard of patching `home` at all, stated as a test: the patch
        // replaces the whole object, so a card missing from a browser's copy
        // is an unpin — of that kid's card, and of every other kid's row too
        // if the page forgets to copy them. That is why index.html re-reads
        // `home` immediately before every edit and rebuilds the whole array
        // from what the hub is holding *now*, never from what it drew.
        val session = signIn()!!
        seedFamily()
        post("/api/config", pinBody("11111111", "UCaaa", "UCbbb"), session)

        // As the page sends it: Mia's new card, with Leo's two carried over.
        val withBoth = org.json.JSONArray()
            .put(JSONObject().put("kid", "11111111").put("src", "UCaaa").put("rank", 0))
            .put(JSONObject().put("kid", "11111111").put("src", "UCbbb").put("rank", 1))
            .put(JSONObject().put("kid", "22222222").put("src", "UCccc").put("rank", 0))
        post("/api/config", JSONObject().put("home", JSONObject().put("pins", withBoth)).toString(), session)
        assertEquals(3, store.load().pins.size)

        // Now Leo loses one card, and only that one.
        val minusOne = org.json.JSONArray()
            .put(JSONObject().put("kid", "11111111").put("src", "UCaaa").put("rank", 0))
            .put(JSONObject().put("kid", "22222222").put("src", "UCccc").put("rank", 0))
        post("/api/config", JSONObject().put("home", JSONObject().put("pins", minusOne)).toString(), session)

        val after = store.load()
        assertEquals(listOf("UCaaa"), io.yosemitekids.app.data.Pins.rowOf(after.pins, "11111111").map { it.sourceId })
        assertEquals(listOf("UCccc"), io.yosemitekids.app.data.Pins.rowOf(after.pins, "22222222").map { it.sourceId })
        // …and the unpin is a tombstone, not an absence, so a stale peer
        // cannot hand the card back on its next sweep.
        assertTrue(after.sync.gone.containsKey("home.pin|11111111|UCbbb"))
    }

    @Test
    fun aChannelRestrictedToASiblingCannotBePinnedFromTheBrowser() {
        // The page filters its own list, but the page is not what makes this
        // true: resolvePins fails closed at draw time, so a card like this
        // would save, sync, and never appear.
        val session = signIn()!!
        seedFamily()
        assertEquals(200, post("/api/config", pinBody("11111111", "UCaaa", "UCccc"), session).first)
        assertEquals(
            listOf("UCaaa"),
            io.yosemitekids.app.data.Pins.rowOf(store.load().pins, "11111111").map { it.sourceId }
        )
    }

    @Test
    fun aHomePatchCannotAddARowForAChannelTheKidCannotSee() {
        // The pins' rule, one field along: HomeRows.withOrder refuses a row
        // for a channel restricted to a sibling, so it cannot save and sync
        // and then fail to draw on every face.
        val session = signIn()!!
        seedFamily()
        val rows = org.json.JSONArray()
            .put(JSONObject().put("kid", "11111111").put("id", "channel:UCaaa").put("rank", 0))
            .put(JSONObject().put("kid", "11111111").put("id", "channel:UCccc").put("rank", 1))
        assertEquals(200, post("/api/config", JSONObject().put("home", JSONObject().put("rows", rows)).toString(), session).first)
        val leo = io.yosemitekids.app.data.HomeRows.rowsOf(store.load().homeRows, "11111111").map { it.id }
        assertTrue("channel:UCaaa" in leo)
        assertFalse("a sibling's channel is not stored as a row", "channel:UCccc" in leo)
    }

    @Test
    fun aRowFromTheBrowserStopsAtTheCapAndAnUnrelatedPatchDoesNotTrimALongerOne() {
        val session = signIn()!!
        seedFamily()
        post("/api/config", pinBody("11111111", "UCaaa", "UCbbb", "UCddd", "UCeee"), session)
        assertEquals(
            listOf("UCaaa", "UCbbb", "UCddd"),
            io.yosemitekids.app.data.Pins.rowOf(store.load().pins, "11111111").map { it.sourceId }
        )

        // A row longer than the cap, as a build that allows four would leave
        // it. An edit to something else entirely must not be what trims it.
        store.edit("test", clock) {
            it.copy(
                pins = listOf(
                    io.yosemitekids.app.data.Pin("11111111", "UCaaa", 100),
                    io.yosemitekids.app.data.Pin("11111111", "UCbbb", 200),
                    io.yosemitekids.app.data.Pin("11111111", "UCddd", 300),
                    io.yosemitekids.app.data.Pin("11111111", "UCeee", 400)
                )
            )
        }
        post("/api/config", JSONObject().put("sponsorSkip", false).toString(), session)
        assertEquals(4, store.load().pins.size)
    }

    // --- kid ids ----------------------------------------------------------

    @Test
    fun aKidAddedInTheBrowserTakesItsIdFromTheHub() {
        // The GUI used to mint the id itself, as the low eight hex of
        // Date.now(): sequential, guessable, and the same on two faces that
        // added a kid in the same millisecond. An id is a merge key, so a
        // collision does not fail — it merges two children into one profile
        // with one set of rules.
        val session = signIn()!!
        val kid = JSONObject().put("name", "Leo").put("age", 6)
        val body = JSONObject().put("profiles", org.json.JSONArray().put(kid)).toString()
        assertEquals(200, post("/api/config", body, session).first)

        val stored = store.load().profiles.single()
        assertEquals("Leo", stored.name)
        assertTrue(
            "a kid id must be Profile.newId()'s shape: eight lowercase hex",
            Regex("^[0-9a-f]{8}$").matches(stored.id)
        )
        // And it is the key the rest of the document is filed under.
        assertTrue(store.load().sync.at.keys.any { it.endsWith(stored.id) })
    }

    @Test
    fun theFirstKidAddedInTheBrowserTakesTheHouseRules() {
        // Once a kid exists limitsFor reads the kid's rules, never the
        // family's, so a first kid added with no limits used to strand the
        // house rules and watch unlimited. FirstKid.seated, the phone's rule.
        store.edit("test", clock) {
            it.copy(limits = io.yosemitekids.app.data.Limits(weekdayMinutes = 60, pausedUntilMillis = clock + 60_000))
        }
        val session = signIn()!!
        val kid = JSONObject().put("name", "Leo").put("age", 6)
        assertEquals(200, post("/api/config", JSONObject().put("profiles", org.json.JSONArray().put(kid)).toString(), session).first)

        val after = store.load()
        assertEquals(io.yosemitekids.app.data.Limits(weekdayMinutes = 60), after.profiles.single().limits)
        assertEquals("the family keeps only its pause",
            io.yosemitekids.app.data.Limits(pausedUntilMillis = clock + 60_000), after.limits)
    }

    @Test
    fun aLaterKidAddedInTheBrowserStartsWithTheFirstKidsRules() {
        store.edit("test", clock) {
            it.copy(profiles = listOf(io.yosemitekids.app.data.Profile(
                id = "11111111", name = "Leo",
                limits = io.yosemitekids.app.data.Limits(
                    weekdayMinutes = 45, breakMinutes = 20,
                    pausedUntilMillis = clock + 60_000, breakPassUntilMillis = clock + 30_000
                )
            )))
        }
        val session = signIn()!!
        // As the page sends it: the kids it was given, and the new one with no id and no limits.
        val kids = JSONObject(ConfigJson.toJson(store.load())).getJSONArray("profiles")
            .put(JSONObject().put("name", "Mia").put("age", 4))
        assertEquals(200, post("/api/config", JSONObject().put("profiles", kids).toString(), session).first)

        val after = store.load()
        assertEquals("never Leo's pause or break pass",
            io.yosemitekids.app.data.Limits(weekdayMinutes = 45, breakMinutes = 20),
            after.profiles.single { it.name == "Mia" }.limits)
        assertEquals(45, after.profiles.single { it.name == "Leo" }.limits.weekdayMinutes)
        assertEquals(clock + 60_000, after.profiles.single { it.name == "Leo" }.limits.pausedUntilMillis)
    }

    @Test
    fun anExistingKidsIdIsNeverRewritten() {
        // Moving one would orphan every stamp, overlay, grant and device
        // assignment filed under it — including the clock-minted ids families
        // already have.
        val session = signIn()!!
        val kid = JSONObject().put("id", "1a2b3c4d").put("name", "Noa")
        post("/api/config", JSONObject().put("profiles", org.json.JSONArray().put(kid)).toString(), session)
        assertEquals("1a2b3c4d", store.load().profiles.single().id)

        post(
            "/api/config",
            JSONObject().put(
                "profiles",
                org.json.JSONArray().put(JSONObject().put("id", "1a2b3c4d").put("name", "Noa B"))
            ).toString(),
            session
        )
        val after = store.load().profiles.single()
        assertEquals("1a2b3c4d", after.id)
        assertEquals("Noa B", after.name)
    }

    @Test
    fun twoKidsCannotShareAnId() {
        val session = signIn()!!
        val kids = org.json.JSONArray()
            .put(JSONObject().put("id", "deadbeef").put("name", "Leo"))
            .put(JSONObject().put("id", "deadbeef").put("name", "Noa"))
        assertEquals(200, post("/api/config", JSONObject().put("profiles", kids).toString(), session).first)

        val ids = store.load().profiles.map { it.id }
        assertEquals("both kids must survive", 2, ids.size)
        assertEquals("with ids of their own", 2, ids.toSet().size)
    }

    @Test
    fun aPatchNamingNothingSettableIsRefused() {
        val session = signIn()!!
        // sync is the merge's own bookkeeping and only the stamper may write it.
        val (code, _) = post("/api/config", JSONObject().put("sync", JSONObject()).toString(), session)
        assertEquals(400, code)
    }

    @Test
    fun aChannelsPerKidVisibilityCanBeSetFromTheBrowser() {
        // A kid the family has: a channel restricted to an id nobody holds is
        // reserved by the stamper now, not stored as sent.
        seedFamily()
        val session = signIn()!!
        post("/api/channels", JSONObject().put("add", "@One").toString(), session)
        val edit = JSONObject().put("id", "@One").put("multiplier", 50)
            .put("kids", org.json.JSONArray().put("11111111"))
        assertEquals(200, post("/api/channels", JSONObject().put("edit", edit).toString(), session).first)

        val e = store.load().sources.single { it.id == "@One" }
        assertEquals(50, e.timeMultiplierPercent)
        assertEquals(setOf("11111111"), e.profileIds)
    }

    @Test
    fun removingAKidInTheBrowserReservesTheirChannels() {
        // The console sends the kid list without Mia and nothing else. Her
        // channel used to keep her stale id - hidden by accident - and is
        // now reserved by the stamper in the same write, as on the phone.
        seedFamily()
        val session = signIn()!!
        val leo = JSONObject().put("id", "11111111").put("name", "Leo")
        assertEquals(
            200,
            post("/api/config", JSONObject().put("profiles", org.json.JSONArray().put(leo)).toString(), session).first
        )

        val sibling = store.load().sources.single { it.id == "UCccc" }
        assertEquals("reserved, not everyone and not a stale id", setOf(KidRefs.PROFILE_NONE), sibling.profileIds)

        val reserved = JSONObject(call("/api/state", cookie = session).second).getJSONObject("reserved")
        assertEquals(listOf("UCccc"), (0 until reserved.getJSONArray("ids").length()).map { reserved.getJSONArray("ids").getString(it) })
        assertEquals(SettingsSurface.RESERVED_THIS, reserved.getString("one"))
        assertEquals(SettingsSurface.KID_REMOVAL_NOTE, reserved.getString("removal"))
    }

    @Test
    fun pickingAKidForAReservedChannelInTheBrowserDropsTheSentinel() {
        // What the page sends for a reserved row: the list it was drawn from,
        // the sentinel, plus the kid that was tapped.
        seedFamily()
        val session = signIn()!!
        val edit = JSONObject().put("id", "UCaaa")
            .put("kids", org.json.JSONArray().put(KidRefs.PROFILE_NONE).put("11111111"))
        assertEquals(200, post("/api/channels", JSONObject().put("edit", edit).toString(), session).first)
        assertEquals(setOf("11111111"), store.load().sources.single { it.id == "UCaaa" }.profileIds)
    }

    @Test
    fun aStaleKidSentFromAnOldTabIsReservedNotKept() {
        seedFamily()
        val session = signIn()!!
        val edit = JSONObject().put("id", "UCaaa").put("kids", org.json.JSONArray().put("deadbeef"))
        assertEquals(200, post("/api/channels", JSONObject().put("edit", edit).toString(), session).first)
        assertEquals(setOf(KidRefs.PROFILE_NONE), store.load().sources.single { it.id == "UCaaa" }.profileIds)
    }

    // --- versions ----------------------------------------------------------

    @Test
    fun aRestoreIsAStampedEditThatBeatsAPeerRatherThanAFileCopy() {
        // THE property of the whole feature. A byte-restore carries the old
        // stamps, so every peer that edited since wins its unit straight back
        // and the parent watches the rollback undo itself.
        val session = signIn()!!
        post("/api/channels", JSONObject().put("add", "@Keep").toString(), session)
        val before = store.load()

        // A version exists once the settings change again, past the window.
        clock += HubVersions.COALESCE_MS + 1
        post("/api/channels", JSONObject().put("add", "@Mistake").toString(), session)
        assertEquals(setOf("@Keep", "@Mistake"), store.load().sources.map { it.id }.toSet())

        val versions = JSONObject(call("/api/state", cookie = session).second).getJSONArray("versions")
        assertTrue("a version should have been kept", versions.length() > 0)
        val id = versions.getJSONObject(0).getString("id")

        clock += HubVersions.COALESCE_MS + 1
        assertEquals(200, post("/api/versions", JSONObject().put("restore", id).toString(), session).first)
        assertEquals(setOf("@Keep"), store.load().sources.map { it.id }.toSet())

        // And it holds against a peer that still has the mistake.
        val peerStillHasIt = ConfigJson.toJson(before.copy(sources = before.sources))
        val merged = ConfigMerge.merge(store.raw(), peerStillHasIt).merged ?: store.raw()!!
        assertFalse(
            "the restore must not be undone by a peer",
            ConfigJson.fromJson(merged).sources.any { it.id == "@Mistake" }
        )
    }

    @Test
    fun versionsAreKeptOnlyWhenTheSettingsActuallyChange() {
        // toJson re-stamps updatedAt on every serialization, so byte-difference
        // is always true and would burn the ring on sync noise alone.
        val session = signIn()!!
        post("/api/channels", JSONObject().put("add", "@One").toString(), session)
        val first = JSONObject(call("/api/state", cookie = session).second).getJSONArray("versions").length()

        clock += HubVersions.COALESCE_MS + 1
        // Re-adding the same channel changes nothing.
        post("/api/channels", JSONObject().put("add", "@One").toString(), session)
        val second = JSONObject(call("/api/state", cookie = session).second).getJSONArray("versions").length()
        assertEquals(first, second)
    }

    @Test
    fun aRestoreOfSomethingThatIsNotAVersionIsRefused() {
        val session = signIn()!!
        val (code, body) = post("/api/versions", JSONObject().put("restore", "../config.json").toString(), session)
        assertEquals(200, code)
        assertFalse(JSONObject(body).getBoolean("restored"))
    }
    // --- plumbing --------------------------------------------------------

    /**
     * A request built by hand, for headers the JDK client refuses to send.
     * Returns the status code.
     */
    private fun rawRequest(requestLine: String, vararg headers: String): Int =
        java.net.Socket("127.0.0.1", port).use { socket ->
            val out = socket.getOutputStream()
            val request = (listOf(requestLine) + headers + listOf("Connection: close", "", ""))
                .joinToString("\r\n")
            out.write(request.toByteArray())
            out.flush()
            val first = socket.getInputStream().bufferedReader().readLine().orEmpty()
            first.split(" ").getOrNull(1)?.toIntOrNull() ?: -1
        }

    /** Returns the session /login hands back in its body, or null if the login was refused. */
    private fun signIn(): String? {
        val url = URL("http://127.0.0.1:$port/login")
        val c = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        c.outputStream.use { it.write(JSONObject().put("token", admin).toString().toByteArray()) }
        if (c.responseCode != 200) return null
        return JSONObject(c.inputStream.bufferedReader().readText()).optString("session").ifEmpty { null }
    }

    private fun call(path: String, cookie: String? = null) =
        request(path, "GET", null, cookie)

    private fun post(path: String, body: String, cookie: String? = null) =
        request(path, "POST", body, cookie)

    private fun request(
        path: String,
        method: String,
        body: String?,
        cookie: String?
    ): Pair<Int, String> {
        val c = (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            cookie?.let { setRequestProperty(HubServer.SESSION_HEADER, it) }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        body?.let { b -> c.outputStream.use { it.write(b.toByteArray()) } }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        return code to text
    }

    // --- a hub older than a device that calls it ------------------------

    private fun enrolled(name: String, build: String?) = HubTokens.Device(
        token = EnrolmentToken("a".repeat(32)), name = name, enrolledAt = clock, build = build
    )

    @Test
    fun theNewestDeviceAboveTheHubIsNamed() {
        val behind = HubWeb.behindJson(
            "1.15.0",
            listOf(enrolled("TV", "1.16.0"), enrolled("Phone", "1.16.2"), enrolled("Old", "1.14.0"), enrolled("Never", null))
        ) as JSONObject
        assertEquals("Phone", behind.getString("peer"))
        assertEquals("1.16.2", behind.getString("peerVersion"))
        // The phone's sentence, from the same place, with the console's names.
        assertEquals(BuildSkew.hubBehind("This hub", "1.15.0", "Phone", "1.16.2"), behind.getString("say"))
        assertEquals(BuildSkew.UPDATE_HUB, behind.getString("update"))
    }

    @Test
    fun noDeviceAboveTheHubMeansNull() {
        assertEquals(
            JSONObject.NULL,
            HubWeb.behindJson("1.15.0", listOf(enrolled("Same", "1.15.0"), enrolled("Old", "1.14.0"), enrolled("Never", null)))
        )
        assertEquals(JSONObject.NULL, HubWeb.behindJson("1.15.0", emptyList()))
    }

    @Test
    fun theStateCarriesTheWarningEndToEnd() {
        val token = tokens.approve(tokens.startEnrolment("Kitchen TV", clock)!!, clock).getOrThrow()
        tokens.noteSeen(token, "10.0.0.2", 8765, null, clock, build = "999.0.0")
        val session = signIn()!!
        val state = JSONObject(call("/api/state", cookie = session).second)
        val behind = state.getJSONObject("hub").getJSONObject("behind")
        assertEquals("Kitchen TV", behind.getString("peer"))
        assertEquals("999.0.0", behind.getString("peerVersion"))
        assertEquals("999.0.0", state.getJSONArray("devices").getJSONObject(0).getString("build"))

        // On this hub's own build there is nothing to say.
        tokens.noteSeen(token, "10.0.0.2", 8765, null, clock, build = HubBuild.VERSION)
        val after = JSONObject(call("/api/state", cookie = session).second)
        assertTrue(after.getJSONObject("hub").isNull("behind"))
    }

    // --- the catalogue card, on Content screening -----------------------

    @Test
    fun theStateCarriesTheCatalogueBlockAndItsSentences() {
        // A hub built without a catalogue says null, which the page renders
        // as no card; with one, the numbers and the hub's own sentences.
        assertTrue(JSONObject(HubWeb.state(store, tokens, "/data", clock)).isNull("catalogue"))
        val dir = tmp.newFolder("catalogue")
        val index = ChannelIndex(File(dir, "search-index"))
        val screening = io.yosemitekids.app.data.ScreeningStore(File(dir, "screening.json"))
        val c = HubCatalogue(index, screening, notes = { emptyMap() }) { clock }
        val block = JSONObject(HubWeb.state(store, tokens, "/data", clock, index, screening, catalogue = c))
            .getJSONObject("catalogue")
        for (key in listOf("on", "indexed", "waiting", "full", "setAside", "ceiling", "batch", "gapMinutes", "lines", "title", "hint")) {
            assertTrue("catalogue.$key", block.has(key))
        }
        assertEquals(io.yosemitekids.app.data.CatalogueQueue.CEILING, block.getInt("ceiling"))
        assertEquals(io.yosemitekids.app.data.CatalogueQueue.BATCH, block.getInt("batch"))
        assertEquals(15, block.getInt("gapMinutes"))
        assertEquals(io.yosemitekids.app.data.CatalogueWords.OFF, block.getJSONArray("lines").getString(0))
    }

    // --- the search index, on the console's Search index card ----------

    @Test
    fun theStateTellsTheDevicesPageWhoBuildsTheIndexAndHowFarItIs() {
        val dir = tmp.newFolder("index")
        val index = ChannelIndex(File(dir, "search-index"))
        val master = HubMaster(store, tokens, probe = { true }) { clock }
        val crawl = HubCrawl(store, index, tokens.selfToken(), crawlOnce = { false }, dropSource = {}) { clock }

        // Nothing enrolled, nothing pulled: the hub reports itself idle.
        var ix = JSONObject(HubWeb.state(store, tokens, "/data", clock, index, master = master, crawl = crawl)).getJSONObject("index")
        assertEquals(0, ix.getInt("sources"))
        assertFalse(ix.getBoolean("armed"))
        assertFalse(ix.getBoolean("masterIsMe"))
        assertTrue(ix.isNull("lastRun"))

        // A device pulls, the tick claims, a crawl pass stamps a run.
        val token = tokens.approve(tokens.startEnrolment("TV", clock)!!, clock).getOrThrow()
        tokens.notePull(token, clock)
        master.tick()
        crawl.runOnce()
        ix = JSONObject(HubWeb.state(store, tokens, "/data", clock, index, master = master, crawl = crawl)).getJSONObject("index")
        assertTrue(ix.getBoolean("armed"))
        assertTrue(ix.getBoolean("masterIsMe"))
        assertTrue(ix.getBoolean("masterIsHub"))
        // The REF, not the token. A pairing token is a bearer credential for
        // every device route on the LAN, and this one used to go out whole to
        // every signed-in tab; the page only ever tested it for truthiness.
        // HubWeb.withoutCredentials is the rest of that argument.
        assertEquals(HubWeb.deviceRef(tokens.selfToken().value), ix.getString("master"))
        assertFalse("and not the token itself", ix.getString("master") == tokens.selfToken().value)
        assertEquals(clock, ix.getLong("lastPullAt"))
        assertEquals(0, ix.getJSONObject("lastRun").getInt("pages"))
        assertTrue(ix.getString("election").contains("builds the search index"))
        // The page renders these words; the state must not be blank on the day it matters.
        assertTrue(ix.getString("crawl").isNotBlank())
        assertEquals(0, ix.getInt("standingAside"))
        assertTrue("no sentence while the crawl is not standing aside", ix.isNull("standingAsideLine"))
    }

    @Test
    fun theIndexCardSaysHowManyTicksTheCrawlHasStoodAside() {
        val dir = tmp.newFolder("index")
        val index = ChannelIndex(File(dir, "search-index"))
        val master = HubMaster(store, tokens, probe = { true }) { clock }
        val crawl = HubCrawl(
            store, index, tokens.selfToken(), crawlOnce = { false }, dropSource = {}, watching = { true }
        ) { clock }
        val token = tokens.approve(tokens.startEnrolment("TV", clock)!!, clock).getOrThrow()
        tokens.notePull(token, clock)
        master.tick()
        repeat(2) { crawl.runOnce() }
        val ix = JSONObject(HubWeb.state(store, tokens, "/data", clock, index, master = master, crawl = crawl)).getJSONObject("index")
        assertEquals(2, ix.getInt("standingAside"))
        assertEquals("the card's bound comes from the crawl, not a copy", HubCrawl.STAND_ASIDE_TICKS, ix.getInt("standAsideLimit"))
        assertTrue(ix.getString("crawl"), ix.getString("crawl").contains("standing aside for a watching child, 2 turns in a row"))
        assertEquals(
            "the card's sentence is the one the phone's hub row says, not the page's own",
            CrawlWords.standingAside(2).replaceFirstChar { it.uppercase() }, ix.getString("standingAsideLine")
        )
    }
}
