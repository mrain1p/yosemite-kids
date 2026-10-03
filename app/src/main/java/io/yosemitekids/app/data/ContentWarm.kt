package io.yosemitekids.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * Refreshing the video caches with the app closed, the lane both warms share,
 * and the tile the home paints before anything is fetched.
 *
 * Every device fetches for itself — `MainViewModel.warmCaches` walks the
 * stalest channels and merges each one's first page — but the only triggers
 * were app launch, returning to the foreground, opening a channel, and a
 * five-minute poll that runs *only while the app is on Home*. So the real
 * cause of a stale home was never the fetching: it was that the app had to be
 * running to do any. A TV that had been off showed last week's videos until
 * someone opened Yosemite Kids and left it sitting on Home long enough to
 * catch up.
 *
 * This is the same walk, off the ViewModel, so a worker can do it on a
 * schedule, at the same pace ([WarmPace]: twelve channels at most, four
 * seconds apart, none fetched in the last two hours). Deliberately narrower
 * than the foreground version in two ways:
 *
 * **It does not screen.** The foreground warm hands new videos to the AI. Doing
 * that unattended would spend a parent's API balance on a timer, with no one
 * watching and no screen to show for it — and the failure mode of a bug there
 * is a bill. Caching is free and is the slow half anyway; screening still runs
 * when the app opens, against a cache that is already full.
 *
 * **It does not harvest the search index.** That is the master device's job
 * ([IndexCrawlWorker]) and adding a second writer to it here would mean
 * electing a master for a cache that is per-device by design.
 */
object ContentWarm {

    /**
     * One page-1 walk per device at a time, shared by this worker and every
     * kid's home. Overlapping refreshes — ON_START racing init, a config
     * push, two kids' ViewModels, the worker — would otherwise run walks side
     * by side and halve the pace. Taken with tryLock, never waited on: a walk
     * that finds another running does not start, and the channels it would
     * have asked for are still the stalest next time.
     */
    val walking = Mutex()

    /**
     * The tile an entry paints with before anything is fetched: the cached
     * one, wearing what the entry owns. The drain rate and the label belong
     * to the parent's entry, not to YouTube, and the every-refresh resolve
     * used to be the only thing that carried a changed multiplier into
     * [Source] — which is what the player drains at. With no cached tile, a
     * bare one at the entry's own rate rather than at 100%.
     */
    internal fun tileFor(entry: WhitelistEntry, cached: Source?): Source =
        cached?.copy(
            name = entry.label ?: cached.name,
            kind = entry.kind,
            timeMultiplierPercent = entry.timeMultiplierPercent
        ) ?: Source(entry.id, entry.url, entry.label ?: entry.id, null, entry.kind, entry.timeMultiplierPercent)

    /**
     * Whether a tile is worth a fetch of its own: no row, or no picture. A
     * named tile with art is refreshed when the walk next reaches its channel,
     * at no extra cost, so asking for it on every refresh is the burst this
     * replaced.
     */
    internal fun needsTile(tile: Source?): Boolean = tile?.avatarUrl == null

    /**
     * Refresh up to [WarmPace.PER_RUN] channels into the video cache. Returns
     * how many actually produced videos.
     *
     * Sources come from [SourceCache], already resolved, but a channel still
     * costs two fetches — its info and its Videos tab — because the
     * extractor's memo lives in one process and this may be a fresh one.
     * Intersected with the live config: a channel a parent removed must not
     * keep being fetched. Each page is merged into the cache, and replaces it
     * only when it is the source's whole list ([VideoCache.mergePage1]).
     */
    suspend fun run(
        context: Context,
        yt: YouTubeRepository = YouTubeRepository(),
        now: Long = System.currentTimeMillis()
    ): Int = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val config = runCatching { ConfigStore(app).load() }.getOrNull() ?: return@withContext 0
        val wanted = config.sources.map { it.id }.toSet()
        if (wanted.isEmpty()) return@withContext 0

        val known = SourceCache(app).load().filter { it.id in wanted }
        if (known.isEmpty()) return@withContext 0

        // A home that is walking already covers the stalest; a second walk
        // beside it is twice the pace, not twice the freshness.
        if (!walking.tryLock()) return@withContext 0
        try {
            val cache = VideoCache(app)
            val picked = WarmPace.pick(known, { s -> cache.ageMillis(s.id, now) })
            var warmed = 0
            val walked = WarmPace.walk(
                picked,
                onGone = { s, why ->
                    cache.touch(s.id)
                    android.util.Log.i("YosemiteKids", "warm ${s.id}: $why")
                },
                // One channel failing must not end the run — a region-blocked
                // channel would otherwise stop every channel after it from
                // ever refreshing. Two in a row, or a bot wall, does; and
                // stamped like a gone one, a channel that fails every time
                // waits out the window instead of leading every walk into
                // that stop.
                onFailure = { s, e ->
                    cache.touch(s.id)
                    Diag.w("warm ${s.id} failed", e)
                }
            ) { source ->
                val page = yt.uploadsPage(source, background = true)
                if (page.videos.isEmpty()) {
                    cache.touch(source.id)
                } else {
                    cache.mergePage1(source.id, page)
                    warmed++
                }
            }
            // Home reads through a memo keyed on each file's (mtime, length);
            // the merge above moves both, so nothing needs invalidating here.
            android.util.Log.i(
                "YosemiteKids",
                "content warm: refreshed $warmed of ${picked.size}" + if (walked.stopped) ", stopped early" else ""
            )
            warmed
        } finally {
            walking.unlock()
        }
    }
}
