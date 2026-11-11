package io.yosemitekids.hub

import io.yosemitekids.app.data.WatchStateWire

/**
 * The hub's half of `/watchstate`: a browser's lists and history, traded with
 * a phone or a television exactly as two devices trade theirs.
 *
 * ### A peer, not a bespoke write
 *
 * `KidSurface` prescribed this shape when the browser's favourites were
 * hub-local: the hub answers the route devices already speak, through the
 * wire they already use ([WatchStateWire]), so a television's heart and a
 * browser's meet in `SavedListStore.merge` (inside [HubSavedLists.merge]) and
 * a half-watched video in [WatchStateWire.newer]. A kid-origin route that
 * pushed the browser's lists somewhere would have satisfied every guard and
 * still been a second merge. The hub never initiates: a device pulls and
 * pushes on its own sweep, so this box holds no credential on anything.
 *
 * ### What never rides
 *
 * Up next is a `QueueStore`, "tonight, on this screen", and is not on the
 * wire at all. A kid's recent searches stay with the face that made them:
 * eight strings with no stamps have no merge that keeps a child's x real.
 *
 * ### Kid ids come from the family, never from the request
 *
 * A payload's ids name folders under `kid-lists/`, so only an id the family's
 * config holds is merged; anything else is dropped without a folder being
 * made. A pre-profile payload (the null kid) lands on the first kid, which is
 * `WatchSync`'s own rule: the first kid owns the unsuffixed stores.
 */
class HubWatchState(
    private val store: HubStore,
    private val lists: HubSavedLists,
    private val history: HubKidHistory
) {

    /** The family's kid ids, in order; none at all for a hub with no config yet. */
    private fun kids(): List<String> =
        runCatching { store.load().profiles.map { it.id } }.getOrDefault(emptyList())

    private fun stateOf(kid: String): WatchStateWire.KidState =
        WatchStateWire.KidState(
            history = history.export(kid),
            lists = WatchStateWire.LISTS.mapNotNull { (name, _) ->
                HubSavedLists.Which.ofStore(name)?.let { name to lists.export(kid, it) }
            }.toMap()
        )

    /**
     * Every kid's state, the first kid's also at the top level for an older
     * peer. [kids] defaults to the family's; `GET /api/backup` passes the ids
     * of the document it hands out, which on a hub that cannot read its own
     * file is an older version's.
     */
    fun exportJson(kids: List<String> = kids()): String {
        val byKid = kids.associateWith { stateOf(it) }
        return WatchStateWire.encode(byKid, legacy = byKid.values.firstOrNull())
    }

    /**
     * Merge a device's payload. False only when it is not a payload at all,
     * which the route answers with a 400; a payload naming no kid this family
     * has is merged as nothing, which is still an answer.
     */
    fun mergeJson(json: String): Boolean = merge(json) != null

    /**
     * [mergeJson], answering which of the family's kids the payload brought
     * anything for, in the family's order: a restore of a backup file names
     * them to the parent. Null when it is not a payload.
     */
    fun merge(json: String): List<String>? {
        val byKid = WatchStateWire.decode(json) ?: return null
        val known = kids()
        val touched = mutableSetOf<String>()
        for ((kid, state) in byKid) {
            val target = kid ?: known.firstOrNull() ?: continue
            if (target !in known) continue
            for ((name, list) in state.lists) {
                val which = HubSavedLists.Which.ofStore(name) ?: continue
                lists.merge(target, which, list)
                if (list.entries.isNotEmpty()) touched += target
            }
            history.merge(target, state.history)
            if (state.history.isNotEmpty()) touched += target
        }
        return known.filter { it in touched }
    }
}
