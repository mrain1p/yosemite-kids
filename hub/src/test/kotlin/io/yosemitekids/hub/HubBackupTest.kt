package io.yosemitekids.hub

import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.BackupFile
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.WatchStateWire
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Taking the family off the box, and putting it back.
 *
 * Two properties, and neither is obvious from reading the route.
 *
 * The first is that a backup carries no credential. The hub is meant never to
 * hold one, and it does not — `HubStore.commit` strips the API key on every
 * write — but a route that serves a document is exactly where that stops
 * being true, quietly, on the day someone builds the file from the in-memory
 * config instead of the bytes on disk. So this checks the served file at
 * every depth rather than trusting the layer below.
 *
 * The second is that a restore is a **stamped edit and never a byte copy**.
 * `HubVersions`' own KDoc lists the four arguments with the merge a byte
 * restore loses; the visible one is that the snapshot carries the OLD stamps,
 * so the first peer that has edited since wins its units straight back and
 * the parent watches the rollback undo itself with nothing reporting it.
 * `aRestoreStandsUpToThePeerThatEditedSinceTheBackup` is that failure written
 * down: it pushes the co-parent's unchanged document back afterwards, which
 * is what a Push button and a fifteen-minute worker actually do.
 */
class HubBackupTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val admin = "test-admin-token"

    /** A fixed instant, so every stamp in this file is a value it can name. */
    private var clock = 1_780_000_000_000L

    private lateinit var store: HubStore
    private lateinit var tokens: HubTokens
    private lateinit var server: HubServer
    private var port = 0

    private val scishow = WhitelistEntry("UC1", "https://youtube.com/channel/UC1", "SciShow Kids", SourceKind.CHANNEL)
    private val numberblocks = WhitelistEntry("UC2", "https://youtube.com/channel/UC2", "Numberblocks", SourceKind.CHANNEL)
    private val storybots = WhitelistEntry("UC3", "https://youtube.com/channel/UC3", "StoryBots", SourceKind.CHANNEL)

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

    // --- what a backup may carry ------------------------------------------

    @Test
    fun aDownloadedBackupCarriesNoApiKeyAtAnyDepth() {
        // The key reaches this hub on every sweep: ConfigSync pushes
        // `rawJson()`, secrets included, to every peer including this one.
        // What must never happen is it leaving again through a route that
        // reads like a convenience.
        val secret = "sk-or-v1-this-must-never-leave-the-hub"
        store.merge(
            ConfigJson.toJson(
                Whitelist(listOf(scishow), emptySet(), ai = AiConfig(enabled = true, apiKey = secret)),
                includeSecrets = true
            ),
            "a phone",
            clock
        )

        val (code, body) = get("/api/backup", signIn()!!)
        assertEquals(200, code)
        assertFalse(
            "the served backup contains the API key itself",
            body.contains(secret)
        )
        assertTrue(
            "the backup names an apiKey field somewhere: $body",
            keysNamed(JSONObject(body), "apiKey").isEmpty()
        )
        // And the file really is the family's settings, or the assertion above
        // would pass on an empty document.
        val inside = BackupFile.configIn(body) ?: error("the file is not a backup at all")
        assertEquals(listOf("UC1"), ConfigJson.fromJson(inside).sources.map { it.id })
    }

    @Test
    fun theBackupIsAFileTheOtherFaceWouldTake() {
        // The day this file is wanted is the day the NAS is gone, and a phone
        // is what is left. Same envelope, same schema.
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        val (_, body) = get("/api/backup", signIn()!!)
        val root = JSONObject(body)
        assertEquals(BackupFile.KIND, root.getString("kind"))
        assertEquals(BackupFile.SCHEMA, root.getInt("schema"))
        assertTrue("a backup must carry the sync block, or a restore cannot tell a deletion from an absence",
            root.getJSONObject("config").has("sync"))
    }

    @Test
    fun thereIsNothingToBackUpBeforeThereIsAConfig() {
        // Deliberately a 404 rather than an empty document: an empty config is
        // a perfectly valid one meaning "no channels, no kids, no rules", so
        // handing one out would be handing a parent a file that wipes their
        // family when they restore it.
        assertEquals(404, get("/api/backup", signIn()!!).first)
    }

    // --- what a restore is ------------------------------------------------

    @Test
    fun aRestoreStandsUpToThePeerThatEditedSinceTheBackup() {
        val session = signIn()!!
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow, numberblocks)) }
        val backup = get("/api/backup", session).second

        // A co-parent's phone, editing the document it last synced: it drops
        // Numberblocks and adds StoryBots, an hour after the backup.
        clock += 60 * 60 * 1000
        val coParent = pushFromCoParent { it.copy(sources = listOf(scishow, storybots)) }
        assertEquals(
            listOf("UC1", "UC3"),
            store.load().sources.map { it.id }
        )

        clock += 60 * 60 * 1000
        assertRestored(post("/api/restore", backup, session))
        assertEquals(
            "the restore did not put the backup's channels back",
            listOf("UC1", "UC2"), store.load().sources.map { it.id }
        )

        // The whole point. The co-parent's phone has not synced since, so it
        // pushes the same document again — and again, which is what a Push
        // button and the fifteen-minute worker actually do. A byte restore
        // carries the snapshot's OLD stamps, so this is where the rollback
        // would silently undo itself.
        repeat(3) { store.merge(coParent, "Dad's phone", clock) }
        assertEquals(
            "a peer that edited before the restore won its unit straight back — the restore was not stamped above it",
            listOf("UC1", "UC2"), store.load().sources.map { it.id }
        )
    }

    @Test
    fun aRestoreKeepsTheBookkeepingTheHubLearnedAfterTheBackup() {
        val session = signIn()!!
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow, numberblocks)) }
        val backup = get("/api/backup", session).second

        clock += 60 * 60 * 1000
        pushFromCoParent { it.copy(sources = listOf(scishow)) }
        val tombstoned = store.load().sync.gone.keys.filter { it.startsWith("src|UC2") }
        assertTrue("the co-parent's removal left no tombstone; the test proves nothing", tombstoned.isNotEmpty())

        clock += 60 * 60 * 1000
        assertRestored(post("/api/restore", backup, session))

        val after = store.load()
        // The bytes of the backup carry the sync block from BEFORE the
        // removal. Writing them would have discarded every tombstone this hub
        // has learned since — on a parental-controls app, "press Restore and
        // every channel anyone ever removed comes back" is the worst outcome
        // available.
        assertTrue(
            "the restore discarded a tombstone the hub had learned since the backup",
            after.sync.gone.keys.containsAll(tombstoned)
        )
        // And the co-parent's line is still in the feed a parent reads, for
        // the same reason: bookkeeping comes from the live document.
        assertTrue(
            "the change feed was replaced by the backup's own: ${after.sync.log.map { it.who + " " + it.text }}",
            after.sync.log.any { it.who == "Dad's phone" }
        )
    }

    @Test
    fun aFileThatIsNotABackupChangesNothing() {
        val session = signIn()!!
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        val before = ConfigJson.fingerprint(store.load())

        listOf(
            JSONObject().toString(),
            JSONObject().put("kind", "some-other-app").put("config", JSONObject()).toString(),
            JSONObject().put("hello", "world").toString(),
            JSONObject().put("kind", BackupFile.KIND).put("schema", 99)
                .put("config", JSONObject().put("entries", JSONArray()).put("limits", JSONObject()))
                .toString()
        ).forEach { junk ->
            val (code, body) = post("/api/restore", junk, session)
            assertEquals(200, code)
            assertFalse("\"${junk.take(40)}\" was restored", JSONObject(body).getBoolean("restored"))
        }
        assertEquals(
            "something that is not a backup moved the family's settings",
            before, ConfigJson.fingerprint(store.load())
        )
    }

    // --- a restore over a file this hub cannot read ------------------------
    //
    // The way out of a damaged config.json, so it cannot be refused the way
    // every other save is; and it has no live document to take its
    // bookkeeping from, so it is stamped against the newest version the ring
    // can still read. These cases say what that can and cannot keep.

    /**
     * Further apart than the ring's coalesce window. The ring keeps what a
     * commit displaced and folds a burst into its first slot, so edits closer
     * together than this leave one version, and the stand-in would be a
     * different document from the one these tests mean.
     */
    private val apart = HubVersions.COALESCE_MS + 1

    // --- a backup from a hub that cannot read its file ---------------------
    //
    // The day config.json will not parse is the day a parent most needs a
    // file to take away. The route used to parse the damaged bytes, throw and
    // answer 500; it now hands out the stand-in a restore would be stamped
    // against, and says when that version was taken.

    @Test
    fun aDamagedHubHandsOutTheNewestVersionItCanRead() {
        val session = signIn()!!
        // The key arrives the way it really does, on a phone's push, so the
        // version the ring keeps is the one a credential could have ridden in.
        val secret = "sk-or-v1-this-must-never-leave-the-hub"
        store.merge(
            ConfigJson.toJson(
                Whitelist(listOf(scishow), emptySet(), ai = AiConfig(enabled = true, apiKey = secret)),
                includeSecrets = true
            ),
            "a phone",
            clock
        )
        clock += apart
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow, numberblocks)) }
        val slot = slots().single()
        damage("{ one typo away")

        val (code, body) = get("/api/backup", session)
        assertEquals("a damaged hub handed out no file: $body", 200, code)
        val root = JSONObject(body)
        assertEquals(BackupFile.KIND, root.getString("kind"))
        assertEquals(BackupFile.SCHEMA, root.getInt("schema"))
        val inside = BackupFile.configIn(body) ?: error("the file is not a backup at all")
        assertEquals(
            "the file must hold the newest version that reads, the one the ring kept",
            listOf("UC1"), ConfigJson.fromJson(inside).sources.map { it.id }
        )
        assertEquals(
            "versionAt must say when that version was taken",
            slot.name.removePrefix("v-").removeSuffix(".json").toLong(), root.getLong(BackupFile.VERSION_AT)
        )
        assertFalse("the stand-in carries the API key itself", body.contains(secret))
        assertTrue("the stand-in names an apiKey field: $body", keysNamed(root, "apiKey").isEmpty())
    }

    @Test
    fun aDamagedHubWithNothingReadableAnswers503WithAReason() {
        val session = signIn()!!
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        File(store.dataDir, "versions").deleteRecursively()
        damage()

        val (code, body) = get("/api/backup", session)
        assertEquals("nothing reads, so there is nothing honest to hand out: $body", 503, code)
        val reply = JSONObject(body)
        assertEquals("config-unreadable", reply.getString("error"))
        assertEquals("NO_READABLE_VERSION", reply.getString("why"))

        // A slot that will not parse is no stand-in either.
        File(store.dataDir, "versions").apply { mkdirs() }.resolve("v-5.json").writeText("{ also broken")
        assertEquals(503, get("/api/backup", session).first)
    }

    @Test
    fun aHealthyBackupNamesNoVersion() {
        val session = signIn()!!
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        clock += apart
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow, numberblocks)) }
        assertEquals("a version exists, so the healthy path is choosing the live file", 1, slots().size)

        val (code, body) = get("/api/backup", session)
        assertEquals(200, code)
        assertFalse("a live file is not a stand-in: $body", JSONObject(body).has(BackupFile.VERSION_AT))
        val inside = BackupFile.configIn(body) ?: error("the file is not a backup at all")
        assertEquals(listOf("UC1", "UC2"), ConfigJson.fromJson(inside).sources.map { it.id })
    }

    @Test
    fun aRestoreOverAnUnreadableFileRollsBackOnlyWhatTheHubCanStillRead() {
        val session = signIn()!!
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        val backup = get("/api/backup", session).second
        clock += apart
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow, numberblocks)) }
        clock += apart
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow, numberblocks, storybots)) }
        assertEquals("two displaced versions, or the stand-in is not the one this test means", 2, slots().size)
        // What a phone that synced last holds: all three.
        val phone = store.raw()!!
        damage()

        clock += apart
        val (code, body) = post("/api/restore", backup, session)
        assertEquals(200, code)
        assertTrue(JSONObject(body).getBoolean("restored"))
        assertTrue(JSONObject(body).getBoolean("repaired"))
        val after = store.load()
        assertEquals(listOf("UC1"), after.sources.map { it.id })
        assertTrue(
            "the newest readable version held Numberblocks, so the rollback removes it, with a tombstone",
            ConfigStamp.src("UC2") in after.sync.gone
        )
        assertFalse(
            "StoryBots came after that version: this hub has no record of it, so nothing to remove",
            ConfigStamp.src("UC3") in after.sync.gone
        )

        // And that is the limit the console states. The phone pushes what it
        // holds: the removal made against the stand-in stands, and what came
        // after the stand-in comes back from the device.
        store.merge(phone, "Dad's phone", clock)
        assertEquals(listOf("UC1", "UC3"), store.load().sources.map { it.id }.sorted())
    }

    @Test
    fun withNothingReadableToStandInARestoreRejoinsTheFamily() {
        val session = signIn()!!
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        val backup = get("/api/backup", session).second
        val stampedAt = store.load().sync.at.getValue(ConfigStamp.src("UC1"))
        clock += apart
        val coParent = pushFromCoParent { it.copy(sources = listOf(scishow, numberblocks)) }
        File(store.dataDir, "versions").deleteRecursively()
        damage()

        clock += apart
        val (_, body) = post("/api/restore", backup, session)
        assertTrue(JSONObject(body).getBoolean("repaired"))
        val after = store.load()
        assertEquals(listOf("UC1"), after.sources.map { it.id })
        // A fresh stamp would claim to come after edits this hub never saw,
        // and would tombstone Numberblocks on the strength of an absence.
        assertEquals("the backup's own stamp, not a re-minted one", stampedAt, after.sync.at[ConfigStamp.src("UC1")])
        assertTrue("nothing tombstoned: ${after.sync.gone}", after.sync.gone.isEmpty())

        store.merge(coParent, "Dad's phone", clock)
        assertEquals(listOf("UC1", "UC2"), store.load().sources.map { it.id }.sorted())
    }

    /**
     * A backup from before the sync block, restored with nothing readable to
     * stand in: the file's own bookkeeping is none at all. The sync skill's
     * fourth prohibition is the line this must not cross - no tombstone from
     * an absence in a document with no sync block - and its sixth section's
     * promise is the other half: a legacy peer never loses content to a merge.
     */
    @Test
    fun aLegacyBackupRestoredOverAnUnreadableFileTombstonesNothingAndLosesNothing() {
        val session = signIn()!!
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        clock += apart
        val phone = pushFromCoParent { it.copy(sources = listOf(scishow, numberblocks)) }
        val legacy = ConfigJson.toJson(Whitelist(listOf(scishow, storybots), emptySet()))
        assertFalse("the fixture must carry no sync block", JSONObject(legacy).has("sync"))
        File(store.dataDir, "versions").deleteRecursively()
        damage()

        clock += apart
        val (_, body) = post("/api/restore", BackupFile.wrap(legacy, clock, "phone"), session)
        assertTrue(JSONObject(body).getBoolean("repaired"))
        val after = store.load()
        assertEquals(listOf("UC1", "UC3"), after.sources.map { it.id })
        assertTrue("a document with no sync block derived a tombstone: ${after.sync.gone}", after.sync.gone.isEmpty())
        assertTrue("something was minted against a backup that had no stamps: ${after.sync.at}", after.sync.at.isEmpty())

        // The phone that kept syncing pushes what it holds, and every channel
        // either side knew of is still there.
        store.merge(phone, "Dad's phone", clock)
        assertEquals(listOf("UC1", "UC2", "UC3"), store.load().sources.map { it.id }.sorted())
    }

    @Test
    fun theUnreadableBytesAreKeptBesideTheRestore() {
        val session = signIn()!!
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        val backup = get("/api/backup", session).second
        val damaged = "{ one typo away from a family"
        damage(damaged)

        clock += apart
        assertRestored(post("/api/restore", backup, session))
        assertEquals(damaged, File(store.dataDir, "config.json.unreadable").readText())
        assertTrue(
            "the ring keeps what parses, and nothing else",
            slots().none { it.readText() == damaged }
        )
    }

    @Test
    fun onlyARestoreMayEditOverAnUnreadableFile() {
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        damage()
        clock += apart
        val edit = runCatching { store.edit("The hub", clock) { it.copy(sources = emptyList()) } }
        assertTrue("an ordinary edit wrote over a file it could not read", edit.isFailure)
        assertEquals("{ this is not json", File(store.dataDir, "config.json").readText())
        assertFalse(
            "nothing was repaired, so nothing is set aside",
            File(store.dataDir, "config.json.unreadable").exists()
        )
    }

    /**
     * The other way out, and the one a parent reaches without meaning to: a
     * phone saving any setting pushes to every paired device, the hub
     * included, and the merge adopts the phone's document whole over text it
     * cannot read. That is a fair way to heal - but the damaged bytes, often
     * a hand edit one typo from readable, must be kept as a restore keeps
     * them, because the ring keeps only what parses.
     */
    @Test
    fun aPushOverAnUnreadableFileKeepsTheBytes() {
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        val phone = store.raw()!!
        val damaged = "{ one typo away from a family"
        damage(damaged)

        clock += apart
        val outcome = store.merge(phone, "Dad's phone", clock)
        assertTrue("the push heals the file", outcome!!.changed)
        assertEquals(listOf("UC1"), store.load().sources.map { it.id })
        assertEquals(damaged, File(store.dataDir, "config.json.unreadable").readText())
        assertTrue("the ring keeps what parses, and nothing else", slots().none { it.readText() == damaged })
    }

    @Test
    fun aPushOverAReadableFileSetsNothingAside() {
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        clock += apart
        pushFromCoParent { it.copy(sources = listOf(scishow, numberblocks)) }
        assertFalse(File(store.dataDir, "config.json.unreadable").exists())
    }

    @Test
    fun neitherRouteAnswersWithoutASession() {
        store.edit("The hub", clock) { it.copy(sources = listOf(scishow)) }
        assertEquals(401, get("/api/backup", null).first)
        assertEquals(401, post("/api/restore", "{}", null).first)
        assertEquals(listOf("UC1"), store.load().sources.map { it.id })
    }

    // --- the kids' half: what a browser holds -----------------------------
    //
    // The file carries every kid's lists and history on the wire the devices
    // trade (BackupFile.WATCH_STATE, HubWatchState), and each kid's searches
    // as the hub's one extra field. A restore merges the first through the
    // merge a sync runs, and fills the second only where this hub has none.

    private val ada = "ada00001"
    private fun clip(id: String) = Video(Video.watchUrl(id), "Clip $id", "Nature", null, 120)

    private fun withAda() = store.edit("The hub", clock) {
        it.copy(sources = listOf(scishow), profiles = listOf(Profile(id = ada, name = "Ada")))
    }

    private fun lists() = HubSavedLists(store.dataDir) { clock }
    private fun history() = HubKidHistory(store.dataDir) { clock }
    private fun searches() = HubKidSearches(store.dataDir)

    @Test
    fun theBackupCarriesEachKidsListsHistoryAndSearchesAndNoUpNext() {
        withAda()
        val lists = lists()
        clock += 1; lists.set(ada, HubSavedLists.Which.FAVORITES, clip("fav00000001"), true)
        clock += 1; lists.set(ada, HubSavedLists.Which.WATCH_LATER, clip("later000002"), true)
        clock += 1; lists.set(ada, HubSavedLists.Which.WATCH_LATER, clip("later000002"), false)
        clock += 1; lists.set(ada, HubSavedLists.Which.QUEUE, clip("queue000003"), true)
        history().save(ada, clip("seen0000004").url, 30_000, 120_000)
        searches().add(ada, "otter")
        lists.set("gone0001", HubSavedLists.Which.FAVORITES, clip("orphan00005"), true)

        val (code, body) = get("/api/backup", signIn()!!)
        assertEquals(200, code)
        val state = WatchStateWire.decode(BackupFile.watchStateIn(body)!!)!!
        assertEquals("only the family's kids", setOf<String?>(ada), state.keys)
        val kid = state.getValue(ada)
        assertEquals(listOf(clip("fav00000001").url), kid.lists.getValue("watchlist").entries.map { it.video.url })
        assertTrue("an un-queued later is carried as its tombstone",
            clip("later000002").url in kid.lists.getValue("watchlater").removed)
        assertEquals(setOf(clip("seen0000004").url), kid.history.keys)
        assertFalse("Up next never rides", body.contains("queue000003"))
        assertFalse("a kid not in the family is not handed out", body.contains("orphan00005"))
        assertEquals(listOf("otter"), BackupFile.searchesIn(body)!!.getJSONArray(ada).let { a -> (0 until a.length()).map { a.getString(it) } })
    }

    @Test
    fun aRestoreBringsBackAClearedBrowserAndNamesTheKid() {
        withAda()
        clock += 1; lists().set(ada, HubSavedLists.Which.FAVORITES, clip("fav00000001"), true)
        history().save(ada, clip("seen0000004").url, 30_000, 120_000)
        searches().add(ada, "otter")
        val session = signIn()!!
        val file = get("/api/backup", session).second

        lists().clear(ada)
        history().clear(ada)
        searches().clear(ada)
        val reply = post("/api/restore", file, session)
        assertRestored(reply)

        assertEquals(listOf(clip("fav00000001").url), lists().videos(ada, HubSavedLists.Which.FAVORITES).map { it.url })
        assertTrue(history().pointsFor(ada).isNotEmpty())
        assertEquals(listOf("otter"), searches().recent(ada))
        val said = JSONObject(reply.second).getJSONObject(BackupFile.WATCH_STATE)
        assertEquals(ada, said.getJSONArray("kids").getString(0))
        assertEquals(ada, said.getJSONArray("searches").getString(0))
    }

    @Test
    fun aRestoreNeverBringsBackWhatWasRemovedSince() {
        withAda()
        clock += 1; lists().set(ada, HubSavedLists.Which.FAVORITES, clip("fav00000001"), true)
        val session = signIn()!!
        val file = get("/api/backup", session).second
        clock += 1; lists().set(ada, HubSavedLists.Which.FAVORITES, clip("fav00000001"), false)

        assertRestored(post("/api/restore", file, session))
        assertTrue("the newer tombstone wins", lists().videos(ada, HubSavedLists.Which.FAVORITES).isEmpty())
    }

    @Test
    fun searchesFillOnlyAKidWithNone() {
        withAda()
        searches().add(ada, "otter")
        val session = signIn()!!
        val file = get("/api/backup", session).second
        searches().clear(ada)
        searches().add(ada, "dinos")

        assertRestored(post("/api/restore", file, session))
        assertEquals("a list the child is using is left as it is", listOf("dinos"), searches().recent(ada))

        searches().clear(ada)
        assertRestored(post("/api/restore", file, session))
        assertEquals(listOf("otter"), searches().recent(ada))
    }

    @Test
    fun aKidTheFamilyDoesNotHaveIsNeverWritten() {
        withAda()
        val session = signIn()!!
        val config = JSONObject(BackupFile.configIn(get("/api/backup", session).second)!!)
        val stranger = WatchStateWire.KidState(
            history = emptyMap(),
            lists = mapOf("watchlist" to WatchStateWire.SavedList(
                listOf(io.yosemitekids.app.data.SavedListStore.Entry(clip("fav00000001"), clock)), emptyMap()))
        )
        val file = JSONObject(BackupFile.wrap(config.toString(), clock, "hub",
            watchState = WatchStateWire.encode(mapOf("dead1234" to stranger, "../x" to stranger), legacy = null),
            searches = JSONObject().put("dead1234", JSONArray().put("otter"))))

        val reply = post("/api/restore", file.toString(), session)
        assertRestored(reply)
        assertFalse(File(store.dataDir, "kid-lists/dead1234").exists())
        assertFalse(File(store.dataDir, "x").exists())
        assertTrue(searches().recent("dead1234").isEmpty())
        assertFalse("nobody got anything back", JSONObject(reply.second).has(BackupFile.WATCH_STATE))
    }

    @Test
    fun aPhonesFileRestoresItsSettingsAndItsKidsLists() {
        withAda()
        val session = signIn()!!
        val config = BackupFile.configIn(get("/api/backup", session).second)!!
        val phoneKid = WatchStateWire.KidState(
            history = emptyMap(),
            lists = mapOf("watchlist" to WatchStateWire.SavedList(
                listOf(io.yosemitekids.app.data.SavedListStore.Entry(clip("fav00000001"), clock)), emptyMap()))
        )
        val file = JSONObject(BackupFile.wrap(config, clock, "phone",
            watchState = WatchStateWire.encode(mapOf(ada to phoneKid), legacy = phoneKid)))
            .put("verdicts", JSONObject().put("x", JSONObject()))

        assertRestored(post("/api/restore", file.toString(), session))
        assertEquals(listOf(clip("fav00000001").url), lists().videos(ada, HubSavedLists.Which.FAVORITES).map { it.url })
    }

    // --- plumbing ---------------------------------------------------------

    /**
     * A co-parent's phone editing what it last synced and pushing it. Returns
     * the pushed document, so a test can send the *same* one again — a phone
     * that has not re-synced holds exactly this.
     */
    private fun pushFromCoParent(edit: (Whitelist) -> Whitelist): String {
        val base = store.load()
        val stamped = ConfigStamp.stamped(base, base, edit(base), clock, "Dad's phone", "dad12345")
        val document = ConfigJson.toJson(stamped.config)
        store.merge(document, "Dad's phone", clock)
        return document
    }

    private fun damage(text: String = "{ this is not json") =
        File(store.dataDir, "config.json").writeText(text)

    private fun slots(): List<File> =
        File(store.dataDir, "versions").listFiles()?.filter { it.name.startsWith("v-") }.orEmpty()

    /** Every path at which a key of this name appears, however deeply nested. */
    private fun keysNamed(node: Any?, name: String, path: String = "$"): List<String> = when (node) {
        is JSONObject -> node.keys().asSequence().toList().flatMap { k ->
            (if (k == name) listOf("$path.$k") else emptyList()) + keysNamed(node.get(k), name, "$path.$k")
        }
        is JSONArray -> (0 until node.length()).flatMap { keysNamed(node.get(it), name, "$path[$it]") }
        else -> emptyList()
    }

    private fun assertRestored(result: Pair<Int, String>) {
        assertEquals(200, result.first)
        assertTrue("refused: ${result.second}", JSONObject(result.second).getBoolean("restored"))
    }

    private fun signIn(): String? {
        val c = (URL("http://127.0.0.1:$port/login").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        c.outputStream.use { it.write(JSONObject().put("secret", admin).toString().toByteArray()) }
        if (c.responseCode != 200) return null
        return JSONObject(c.inputStream.bufferedReader().readText()).optString("session").ifEmpty { null }
    }

    private fun get(path: String, cookie: String?): Pair<Int, String> {
        val c = (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).apply {
            cookie?.let { setRequestProperty(HubServer.SESSION_HEADER, it) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        return code to text
    }

    private fun post(path: String, body: String, cookie: String?): Pair<Int, String> {
        val c = (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            cookie?.let { setRequestProperty(HubServer.SESSION_HEADER, it) }
        }
        c.outputStream.use { it.write(body.toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)
            ?.bufferedReader()?.readText().orEmpty()
        return code to text
    }
}
