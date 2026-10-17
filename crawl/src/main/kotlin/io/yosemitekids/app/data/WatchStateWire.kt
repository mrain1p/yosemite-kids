package io.yosemitekids.app.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * The `/watchstate` payload: a kid's watch progress and saved lists, as every
 * face that trades them spells them.
 *
 * ### Why one object, in `:crawl`
 *
 * A phone and a television have traded this since before profiles, through
 * `WatchSync`. The hub now answers the same route ([io.yosemitekids.hub] has
 * `HubWatchState`), so a browser's hearts and a television's meet in the one
 * merge, `SavedListStore.merge`. Two hand-written parsers of one payload is
 * how a key gets renamed on one side and a heart silently stops travelling,
 * so both ends encode and decode through this file and guard 102 holds the
 * distinctive keys to it. Pure and clockless, like the merge it feeds:
 * `WatchProgress` stays in `:app` (it is a store format there), and only the
 * triple that travels is named here.
 *
 * ### The shape, which is older than this file
 *
 * Each kid's state is keyed by profile id under `profilesState`, because the
 * device-local store suffixes differ per device and the id is the only portable
 * key. The first kid's state is ALSO written at the top level, which is how a
 * build from before profiles still trades that kid instead of nothing; a
 * payload with no `profilesState` decodes as one state under the null kid,
 * and each receiver decides who that is (the first kid, on every face).
 *
 * ### What is deliberately not on it
 *
 * Up next is "tonight, on this screen" ([LISTS] has no queue), and a kid's
 * recent searches have no stamps to merge on, so a child's x on one could not
 * stay deleted. Both stay with the face that made them.
 */
object WatchStateWire {

    /** How far one video got, and when: the newer [at] wins ([newer]). */
    data class Progress(val positionMs: Long, val durationMs: Long, val at: Long)

    /** One saved list as it travels: its rows and its tombstones, the floor row included. */
    data class SavedList(val entries: List<SavedListStore.Entry>, val removed: Map<String, Long>)

    /** One kid's whole travelling state; [lists] is keyed by the `SavedListStore` list name. */
    data class KidState(val history: Map<String, Progress>, val lists: Map<String, SavedList>)

    private const val PROFILES = "profilesState"
    private const val HISTORY = "history"

    /**
     * Store name to (entries key, tombstones key).
     *
     * Favorites keeps the original key names, so a device on an older build
     * still exchanges hearts with one on this; Watch later and favourite
     * channels simply go missing there, which merges as "nothing to add".
     * The queue is absent on purpose (see the class KDoc).
     */
    val LISTS: List<Pair<String, Pair<String, String>>> = listOf(
        SavedListStore.FAVORITES to ("watchlist" to "removed"),
        SavedListStore.WATCH_LATER to ("watchLater" to "watchLaterRemoved"),
        SavedListStore.CHANNELS to ("channels" to "channelsRemoved")
    )

    /**
     * History rows a kid's state carries, newest first.
     *
     * The hub has always kept this many per kid, and a device's history was
     * unbounded on the wire, which put a heavy phone's payload over a
     * television's 1 MB request cap with no message anywhere. Bounding the
     * wire costs a brand-new device old watched marks; merges never delete,
     * so a device keeps everything it already holds.
     */
    const val HISTORY_PER_KID = 300

    /**
     * The hub's cap on one `/watchstate` body. Four kids, each with three full
     * lists of [SavedListStore.MAX_ROWS], their tombstones and [HISTORY_PER_KID]
     * rows, come to about 1 MB; four times that leaves room without letting a
     * LAN caller hand the hub an unbounded body.
     */
    const val MAX_BODY_BYTES = 4 * 1024 * 1024

    /** The one history rule: an incoming row replaces a local one only when strictly later. */
    fun newer(localAt: Long?, incomingAt: Long): Boolean = localAt == null || incomingAt > localAt

    /** The [HISTORY_PER_KID] rows with the highest stamps. */
    fun newest(history: Map<String, Progress>): Map<String, Progress> =
        if (history.size <= HISTORY_PER_KID) history
        else history.entries.sortedByDescending { it.value.at }
            .take(HISTORY_PER_KID)
            .associate { it.key to it.value }

    fun encodeKid(state: KidState): JSONObject {
        val root = JSONObject()
        root.put(HISTORY, JSONObject().apply {
            newest(state.history).forEach { (url, p) ->
                put(url, JSONArray().put(p.positionMs).put(p.durationMs).put(p.at))
            }
        })
        LISTS.forEach { (name, keys) ->
            val list = state.lists[name] ?: SavedList(emptyList(), emptyMap())
            root.put(keys.first, JSONArray().apply {
                list.entries.forEach { e ->
                    put(JSONObject()
                        .put("u", e.video.url)
                        .put("t", e.video.title)
                        .put("c", e.video.channelName)
                        .put("th", e.video.thumbnailUrl.orEmpty())
                        .put("d", e.video.durationSeconds)
                        .put("a", e.addedAt))
                }
            })
            root.put(keys.second, JSONObject().apply {
                list.removed.forEach { (url, at) -> put(url, at) }
            })
        }
        return root
    }

    /**
     * One kid's state from its object. A row with no url is skipped rather
     * than failing the kid: one bad row from a peer must not cost the rest.
     */
    fun decodeKid(root: JSONObject): KidState {
        val historyObj = root.optJSONObject(HISTORY) ?: JSONObject()
        val history = historyObj.keys().asSequence().mapNotNull { url ->
            val arr = historyObj.optJSONArray(url) ?: return@mapNotNull null
            if (arr.length() < 3) return@mapNotNull null
            url to Progress(arr.optLong(0), arr.optLong(1), arr.optLong(2))
        }.toMap()
        val lists = LISTS.associate { (name, keys) ->
            val arr = root.optJSONArray(keys.first) ?: JSONArray()
            val entries = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val url = o.optString("u")
                if (url.isBlank()) return@mapNotNull null
                SavedListStore.Entry(
                    Video(
                        url = url,
                        title = o.optString("t"),
                        channelName = o.optString("c"),
                        thumbnailUrl = o.optString("th").ifEmpty { null },
                        durationSeconds = o.optLong("d")
                    ),
                    // An add with no stamp predates sync: an ancient add, as
                    // SavedListStore reads a five-column row.
                    addedAt = o.optLong("a", 1L)
                )
            }
            val removedObj = root.optJSONObject(keys.second) ?: JSONObject()
            val removed = removedObj.keys().asSequence().associateWith { removedObj.optLong(it) }
            name to SavedList(entries, removed)
        }
        return KidState(history, lists)
    }

    /**
     * The payload: [legacy]'s keys at the top level (the first kid, for a peer
     * from before profiles), and every kid under `profilesState` when there
     * are any.
     */
    fun encode(byKid: Map<String, KidState>, legacy: KidState?): String {
        val root = legacy?.let { encodeKid(it) } ?: JSONObject()
        if (byKid.isNotEmpty()) {
            root.put(PROFILES, JSONObject().apply {
                byKid.forEach { (id, state) -> put(id, encodeKid(state)) }
            })
        }
        return root.toString()
    }

    /**
     * Kid id to state, or null when [json] is not a payload at all. With no
     * `profilesState`, the whole payload is one state under the null kid.
     */
    fun decode(json: String): Map<String?, KidState>? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val perKid = root.optJSONObject(PROFILES)
            ?: return mapOf<String?, KidState>(null to decodeKid(root))
        val out = LinkedHashMap<String?, KidState>()
        perKid.keys().forEach { id ->
            perKid.optJSONObject(id)?.let { out[id] = decodeKid(it) }
        }
        return out
    }
}
