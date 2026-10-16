package io.yosemitekids.app

import io.yosemitekids.app.data.SavedListStore
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.WatchStateWire
import io.yosemitekids.app.data.WatchStateWire.KidState
import io.yosemitekids.app.data.WatchStateWire.Progress
import io.yosemitekids.app.data.WatchStateWire.SavedList
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `/watchstate` payload, which a phone, a television and now the hub all
 * speak. These are the properties a peer on an older build relies on: the
 * shape round-trips, the first kid still rides at the top level, and a
 * payload from before profiles still lands somewhere.
 */
class WatchStateWireTest {

    private fun video(id: String) = Video(Video.watchUrl(id), "Title $id", "Channel", null, 300)

    private fun state(vararg ids: String, at: Long = 10L) = KidState(
        history = ids.associate { Video.watchUrl(it) to Progress(1_000, 300_000, at) },
        lists = mapOf(
            SavedListStore.FAVORITES to SavedList(
                ids.map { SavedListStore.Entry(video(it), at) },
                mapOf(Video.watchUrl("gone0000001") to at + 1, SavedListStore.FLOOR_KEY to 5L)
            ),
            SavedListStore.WATCH_LATER to SavedList(listOf(SavedListStore.Entry(video("later000001"), at)), emptyMap()),
            SavedListStore.CHANNELS to SavedList(emptyList(), mapOf("https://www.youtube.com/channel/UCx" to at))
        )
    )

    @Test
    fun roundTripsEveryList() {
        val kid = state("aaaaaaaaaaa", "bbbbbbbbbbb")
        val back = WatchStateWire.decode(WatchStateWire.encode(mapOf("kid00001" to kid), kid))!!
        val got = back.getValue("kid00001")
        assertEquals(kid.history, got.history)
        for (name in listOf(SavedListStore.FAVORITES, SavedListStore.WATCH_LATER, SavedListStore.CHANNELS)) {
            assertEquals(name, kid.lists.getValue(name).entries, got.lists.getValue(name).entries)
            assertEquals(name, kid.lists.getValue(name).removed, got.lists.getValue(name).removed)
        }
        // The floor is bookkeeping a peer needs as much as the tombstones.
        assertEquals(5L, got.lists.getValue(SavedListStore.FAVORITES).removed[SavedListStore.FLOOR_KEY])
    }

    @Test
    fun legacyKeysCarryTheFirstKid() {
        val a = state("aaaaaaaaaaa")
        val b = state("bbbbbbbbbbb")
        val json = WatchStateWire.encode(linkedMapOf("a" to a, "b" to b), legacy = a)
        // A build from before profiles reads the top level: the first kid's hearts.
        val top = JSONObject(json).getJSONArray("watchlist")
        assertEquals(1, top.length())
        assertEquals(Video.watchUrl("aaaaaaaaaaa"), top.getJSONObject(0).getString("u"))
        assertEquals(setOf<String?>("a", "b"), WatchStateWire.decode(json)!!.keys)
    }

    @Test
    fun aPreProfilePayloadDecodesUnderTheNullKid() {
        val json = WatchStateWire.encode(emptyMap(), legacy = state("aaaaaaaaaaa"))
        val back = WatchStateWire.decode(json)!!
        assertEquals(setOf<String?>(null), back.keys)
        assertEquals(1, back.getValue(null).lists.getValue(SavedListStore.FAVORITES).entries.size)
        assertNull("not a payload at all is null, never an empty merge", WatchStateWire.decode("<html>"))
    }

    @Test
    fun historyIsTheNewest300() {
        val rows = (1..400).associate { i -> "https://example.test/$i" to Progress(1, 2, i.toLong()) }
        val kept = WatchStateWire.newest(rows)
        assertEquals(WatchStateWire.HISTORY_PER_KID, kept.size)
        assertEquals(101L, kept.values.minOf { it.at })
        // And the encoder applies it, so no peer sends more than the hub keeps.
        val json = WatchStateWire.encode(emptyMap(), KidState(rows, emptyMap()))
        assertEquals(WatchStateWire.HISTORY_PER_KID, JSONObject(json).getJSONObject("history").length())
    }

    @Test
    fun newerIsStrictlyLater() {
        assertFalse(WatchStateWire.newer(5, 5))
        assertTrue(WatchStateWire.newer(null, 1))
        assertTrue(WatchStateWire.newer(5, 6))
        assertFalse(WatchStateWire.newer(6, 5))
    }

    @Test
    fun upNextIsNotOnTheWire() {
        // Up next is "tonight, on this screen": a queue that travelled would
        // play a sibling's evening on the television.
        assertEquals(
            listOf(SavedListStore.FAVORITES, SavedListStore.WATCH_LATER, SavedListStore.CHANNELS),
            WatchStateWire.LISTS.map { it.first }
        )
    }

    @Test
    fun oneBadRowDoesNotCostTheRest() {
        val json = JSONObject()
            .put("watchlist", org.json.JSONArray()
                .put(JSONObject().put("t", "no url"))
                .put(JSONObject().put("u", Video.watchUrl("aaaaaaaaaaa")).put("t", "kept").put("a", 9)))
            .toString()
        val entries = WatchStateWire.decode(json)!!.getValue(null).lists.getValue(SavedListStore.FAVORITES).entries
        assertEquals(listOf(Video.watchUrl("aaaaaaaaaaa")), entries.map { it.video.url })
    }
}
