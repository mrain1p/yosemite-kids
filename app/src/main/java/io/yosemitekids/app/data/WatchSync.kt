package io.yosemitekids.app.data

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cross-device sync of watch progress and the kid's saved lists (Favorites,
 * Watch later and favourite channels). Merge is symmetric last-write-wins,
 * so any exchange order converges.
 *
 * The payload is [WatchStateWire]'s, and this file only maps it onto this
 * device's stores: the hub answers the same route through the same wire
 * (`HubWatchState`), so a browser's hearts and this device's meet in
 * `SavedListStore.merge` and nowhere else. With kid profiles each kid travels
 * keyed by profile id, because device-local store suffixes differ per device
 * (the first kid owns the legacy stores); the first kid's state also rides at
 * the top level, which keeps a mid-update fleet syncing that kid.
 */
object WatchSync {

    /**
     * Set while this device's open-app sweep (`MainViewModel.syncWatchState`)
     * is trading with every peer, the hub included. [exchange] stands aside
     * while it is: the same bytes to the same hub twice in one moment buys
     * nothing, and the open app's sweep is the one a child is waiting on.
     */
    internal val phoneSweep = AtomicBoolean(false)

    fun exportJson(context: Context): String {
        val app = context.applicationContext
        val profiles = ConfigStore(app).load().profiles
        val ns = ProfileNamespace(app)
        val legacy = exportOne(app, if (profiles.isEmpty()) "" else ns.suffixFor(profiles.first().id))
        val byKid = profiles.associate { p -> p.id to exportOne(app, ns.suffixFor(p.id)) }
        return WatchStateWire.encode(byKid, legacy)
    }

    private fun exportOne(app: Context, suffix: String): WatchStateWire.KidState =
        WatchStateWire.KidState(
            history = WatchStateWire.newest(
                WatchHistoryStore(app, suffix).all().mapValues { (_, p) ->
                    WatchStateWire.Progress(p.positionMs, p.durationMs, p.lastWatchedAt)
                }
            ),
            lists = WatchStateWire.LISTS.associate { (listName, _) ->
                val store = SavedListStore(app, suffix, listName)
                listName to WatchStateWire.SavedList(store.loadEntries(), store.removedMap())
            }
        )

    /** Merge a peer's payload into this device's stores. */
    fun mergeJson(context: Context, json: String): Boolean = runCatching {
        val app = context.applicationContext
        val byKid = WatchStateWire.decode(json) ?: return false
        val ns = ProfileNamespace(app)
        byKid.forEach { (pid, state) ->
            // A pre-profile peer (the null kid): its whole state belongs to
            // the legacy stores, which the first kid owns on this device.
            mergeOne(app, if (pid == null) "" else ns.suffixFor(pid), state)
        }
        true
    }.getOrDefault(false)

    private fun mergeOne(app: Context, suffix: String, state: WatchStateWire.KidState) {
        WatchHistoryStore(app, suffix).mergeAll(
            state.history.mapValues { (_, p) -> WatchProgress(p.positionMs, p.durationMs, p.at) }
        )
        state.lists.forEach { (listName, list) ->
            SavedListStore(app, suffix, listName).merge(list.entries, list.removed)
        }
    }

    /**
     * Trade watch state with [hub]: pull and merge theirs, push ours back.
     *
     * The television's own path to the hub (ConfigSync's sweep calls it). A
     * phone trades with every peer from `MainViewModel.syncWatchState` while
     * it is open; a television has no such sweep, so without this a browser's
     * hearts reached it only when a phone happened to be open in the room.
     *
     * Quiet on purpose. A hub from before it answered `/watchstate` replies
     * 404 on every sweep, and that is an older hub, not a fault: no Diag line
     * (these calls do not go through LanClient's refusal log), and nothing is
     * pushed to a hub that did not answer the pull. Returns whether it did.
     */
    suspend fun exchange(context: Context, hub: PairedDevice): Boolean {
        if (phoneSweep.get()) return false
        val app = context.applicationContext
        val theirs = LanClient.fetchWatchState(hub) ?: return false
        val before = exportJson(app)
        mergeJson(app, theirs)
        val after = exportJson(app)
        LanClient.pushWatchState(hub, after)
        // Keep watching and the hearts redraw now, not at the next config
        // change: what arrived is what a child is looking for.
        if (after != before) ConfigEvents.onConfigChanged?.invoke()
        return true
    }
}
