package io.yosemitekids.hub

import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SavedListStore
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.WatchStateWire
import io.yosemitekids.app.data.WatchStateWire.KidState
import io.yosemitekids.app.data.WatchStateWire.Progress
import io.yosemitekids.app.data.WatchStateWire.SavedList
import io.yosemitekids.app.data.Whitelist
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The hub as a peer on the watch-state wire: a television's heart reaches the
 * browser and a browser's un-heart reaches the television, through the one
 * merge, with the stamps deciding and never the order things arrived in.
 */
class HubWatchStateTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val ada = "ada00001"
    private val sam = "sam00001"
    private var at = 1_780_000_000_000L

    private lateinit var dir: File
    private lateinit var lists: HubSavedLists
    private lateinit var history: HubKidHistory
    private lateinit var peer: HubWatchState

    @Before
    fun setUp() {
        dir = tmp.newFolder()
        val store = HubStore(dir)
        store.edit("test", at) {
            Whitelist(
                sources = emptyList(), blockedVideoIds = emptySet(),
                profiles = listOf(Profile(id = ada, name = "Ada"), Profile(id = sam, name = "Sam"))
            )
        }
        lists = HubSavedLists(dir) { at }
        history = HubKidHistory(dir) { at }
        peer = HubWatchState(store, lists, history)
    }

    private fun url(id: String) = Video.watchUrl(id)
    private fun video(id: String) = Video(url(id), "Device title $id", "Nature", null, 540)

    private fun hearts(vararg adds: Pair<String, Long>, removed: Map<String, Long> = emptyMap()) = KidState(
        history = emptyMap(),
        lists = mapOf(
            SavedListStore.FAVORITES to SavedList(adds.map { SavedListStore.Entry(video(it.first), it.second) }, removed)
        )
    )

    private fun payload(kid: String?, state: KidState): String =
        if (kid == null) WatchStateWire.encode(emptyMap(), state)
        else WatchStateWire.encode(mapOf(kid to state), state)

    @Test
    fun aTelevisionsHeartReachesTheBrowser() {
        assertTrue(peer.mergeJson(payload(ada, hearts("share00000b" to at))))
        assertEquals(setOf(url("share00000b")), lists.urls(ada, HubSavedLists.Which.FAVORITES))
        // And it goes back out in the hub's own export, under the kid.
        val out = WatchStateWire.decode(peer.exportJson())!!
        assertEquals(1, out.getValue(ada).lists.getValue(SavedListStore.FAVORITES).entries.size)
    }

    @Test
    fun aBrowserUnheartBeatsAnOlderDeviceAdd() {
        val add = payload(ada, hearts("share00000b" to at))
        peer.mergeJson(add)
        at += 1_000
        lists.set(ada, HubSavedLists.Which.FAVORITES, video("share00000b"), on = false)
        val exported = WatchStateWire.decode(peer.exportJson())!!.getValue(ada).lists.getValue(SavedListStore.FAVORITES)
        assertTrue(exported.entries.isEmpty())
        assertEquals(at, exported.removed[url("share00000b")])
        // The television sends its stale add again on its next sweep: still gone.
        peer.mergeJson(add)
        assertTrue(lists.urls(ada, HubSavedLists.Which.FAVORITES).isEmpty())
    }

    @Test
    fun aDeviceTombstoneRemovesABrowserHeart() {
        lists.set(ada, HubSavedLists.Which.FAVORITES, video("share00000b"), on = true)
        peer.mergeJson(payload(ada, hearts(removed = mapOf(url("share00000b") to at + 5))))
        assertTrue(lists.urls(ada, HubSavedLists.Which.FAVORITES).isEmpty())
    }

    @Test
    fun theFloorTravels() {
        lists.set(ada, HubSavedLists.Which.FAVORITES, video("share00000b"), on = true)
        peer.mergeJson(payload(ada, hearts(removed = mapOf(SavedListStore.FLOOR_KEY to at + 1))))
        assertTrue(lists.urls(ada, HubSavedLists.Which.FAVORITES).isEmpty())
    }

    @Test
    fun unknownKidsMakeNoFolder() {
        assertTrue(peer.mergeJson(payload("deadbeef", hearts("share00000b" to at))))
        assertFalse(File(dir, "kid-lists/deadbeef").exists())
        assertFalse("not a payload is a 400, not a merge", peer.mergeJson("<html>"))
    }

    @Test
    fun aPreProfilePayloadLandsOnTheFirstKid() {
        peer.mergeJson(payload(null, hearts("share00000b" to at)))
        assertEquals(setOf(url("share00000b")), lists.urls(ada, HubSavedLists.Which.FAVORITES))
        assertTrue(lists.urls(sam, HubSavedLists.Which.FAVORITES).isEmpty())
    }

    @Test
    fun upNextNeverTravels() {
        lists.set(ada, HubSavedLists.Which.QUEUE, video("queued00001"), on = true)
        val json = peer.exportJson()
        assertFalse(json.contains(url("queued00001")))
        assertFalse(JSONObject(json).getJSONObject("profilesState").getJSONObject(ada).has("queue"))
        // And a payload cannot reach it either: the queue is still the browser's.
        peer.mergeJson(payload(ada, hearts("share00000b" to at)))
        assertEquals(setOf(url("queued00001")), lists.urls(ada, HubSavedLists.Which.QUEUE))
    }

    @Test
    fun historyNewerWinsAndIsCapped() {
        history.save(ada, url("aaaaaaaaaaa"), positionMs = 100_000, durationMs = 600_000)
        val incoming = (1..400).associate { i ->
            "https://www.youtube.com/watch?v=row$i" to Progress(1_000, 600_000, at - 10_000 + i)
        } + mapOf(
            // Older than the browser's own row: the browser's position stands.
            url("aaaaaaaaaaa") to Progress(500_000, 600_000, at - 1),
            // A sideloaded file names something on a phone; never stored here.
            "yosemitekids://local/abc" to Progress(1, 600_000, at + 1)
        )
        // Straight into the store, past the wire's own bound: a device on a
        // build from before WatchStateWire sends its whole history, and the
        // hub's cap is what holds then.
        history.merge(ada, incoming)
        val kept = history.export(ada)
        assertEquals(WatchStateWire.HISTORY_PER_KID, kept.size)
        assertEquals(100_000L, kept.getValue(url("aaaaaaaaaaa")).positionMs)
        assertFalse(kept.keys.any { it.startsWith("yosemitekids://") })
    }

    @Test
    fun everyWireListHasAHubList() {
        // A store the wire grows and Which does not map would be dropped
        // without a word by ofStore.
        WatchStateWire.LISTS.forEach { (name, _) ->
            assertTrue(name, HubSavedLists.Which.ofStore(name) != null)
        }
    }
}
