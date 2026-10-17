package io.yosemitekids.hub

import io.yosemitekids.app.data.QueueStore
import io.yosemitekids.app.data.SavedListStore
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.WatchStateWire
import java.io.File

/**
 * A browser's Favorites, Watch later and Up next.
 *
 * ### Not a new store
 *
 * Every rule here is `SavedListStore` and `QueueStore` from `:crawl` — the
 * same classes the phone uses, including the tombstone merge and its floor.
 * This class is a *locator*: which folder a given child's lists live in. The
 * alternative was a hub-shaped copy of the merge, and that merge is the one
 * piece of logic in this project whose failure is silent, permanent and
 * unreproducible. There is now exactly one of it, and a convergence test in
 * `:crawl` holds it.
 *
 * ### A peer on WatchSync's wire
 *
 * Kept under the hub's data directory and **not** pushed into the family
 * config: a kid's lists are device state, not family policy. But they travel.
 * A phone's favourites reach a television because both run `WatchSync`, and
 * the hub answers the same `/watchstate` through `HubWatchState`, which reads
 * and merges these folders through [export] and [merge]. So a browser's heart
 * meets a television's in `SavedListStore.merge`, the one merge (guard 102),
 * rather than in a bespoke kid-origin write that satisfies every existing
 * guard while quietly creating a split. Up next does not ride: it is a
 * [QueueStore], "tonight, on this screen", and [Which.ofStore] never names it.
 *
 * ### The kid id is a directory name
 *
 * Profile ids are eight hex characters (`Profile.newId`), so they cannot
 * traverse — but this never takes one from a request anyway. Every caller
 * derives it from the claim cookie, which is the same rule `/media` follows
 * and guard 60 enforces.
 */
class HubSavedLists(
    dataDir: File,
    /**
     * The stamps a browser's add and remove carry. A parameter so a test can
     * decide that a browser's un-heart came after a device's add, the reason
     * [SavedListStore] takes one.
     */
    private val now: () -> Long = System::currentTimeMillis
) {

    private val root = File(dataDir, "kid-lists").apply { mkdirs() }

    /**
     * The three lists a child can put a video into.
     *
     * The wire names ARE the `KidSurface` ids, so the manifest, the hub and
     * the page share one vocabulary. They did not at first - this enum said
     * `watchlater` where the manifest said `watch-later` - and guard 62 caught
     * it, which is the whole reason that clause reads the page for the id.
     */
    enum class Which(val wire: String) {
        FAVORITES("favorites"),
        WATCH_LATER("watch-later"),
        QUEUE("up-next"),
        /** Favourite channels: rows shaped like a video whose url is the channel's (SavedListStore.CHANNELS). */
        CHANNELS("channels");

        companion object {
            fun of(wire: String?): Which? = entries.firstOrNull { it.wire == wire }

            /**
             * The list a `SavedListStore` name on the watch-state wire lands in.
             * Never [QUEUE]: Up next is not on the wire.
             */
            fun ofStore(listName: String): Which? = when (listName) {
                SavedListStore.FAVORITES -> FAVORITES
                SavedListStore.WATCH_LATER -> WATCH_LATER
                SavedListStore.CHANNELS -> CHANNELS
                else -> null
            }
        }
    }

    private fun dirFor(kid: String): File = File(root, kid).apply { mkdirs() }

    private fun saved(kid: String, which: Which): SavedListStore {
        val name = when (which) {
            Which.FAVORITES -> SavedListStore.FAVORITES
            Which.WATCH_LATER -> SavedListStore.WATCH_LATER
            Which.CHANNELS -> SavedListStore.CHANNELS
            Which.QUEUE -> error("the queue is a QueueStore; see queue()")
        }
        val (file, removed) = SavedListStore.filesIn(dirFor(kid), name)
        return SavedListStore(file, removed, now)
    }

    private fun queue(kid: String): QueueStore =
        QueueStore(QueueStore.fileIn(dirFor(kid)))

    /** The urls in one list, for marking cards the page already drew. */
    fun urls(kid: String, which: Which): Set<String> = when (which) {
        Which.QUEUE -> queue(kid).urls()
        else -> saved(kid, which).urls()
    }

    /** Everything in one list, newest first — Up next in play order. */
    fun videos(kid: String, which: Which): List<Video> = when (which) {
        Which.QUEUE -> queue(kid).load()
        else -> saved(kid, which).load()
    }

    /**
     * Put a video in a list, or take it out. Returns whether it is in the list
     * afterwards.
     *
     * The answer is read back from the store rather than assumed from the
     * request, because the queue can **refuse**: it is capped, and an add at
     * the cap returns false. A page that flipped its own heart on the tap
     * would show a video as queued that is not.
     */
    fun set(kid: String, which: Which, video: Video, on: Boolean): Boolean {
        when (which) {
            Which.QUEUE -> {
                val q = queue(kid)
                if (on) q.add(video) else q.remove(video.url)
            }
            else -> {
                val s = saved(kid, which)
                if (on) s.add(video) else s.remove(video.url)
            }
        }
        return video.url in urls(kid, which)
    }

    /** One list as the watch-state wire carries it: rows, tombstones and the floor. */
    fun export(kid: String, which: Which): WatchStateWire.SavedList {
        val s = saved(kid, which)
        return WatchStateWire.SavedList(s.loadEntries(), s.removedMap())
    }

    /**
     * A peer's copy of one list, through `SavedListStore.merge`: per video the
     * latest add or remove wins, and the tombstones and the floor travel.
     */
    fun merge(kid: String, which: Which, list: WatchStateWire.SavedList) =
        saved(kid, which).merge(list.entries, list.removed)

    /** Forget one child's lists — what the console's "clear" will call. */
    fun clear(kid: String) {
        dirFor(kid).deleteRecursively()
    }
}
