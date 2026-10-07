package io.yosemitekids.app.data

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Persists each source's last-fetched video list so opening a channel paints
 * instantly from disk while the fresh list loads in the background.
 *
 * Reads are memoised per source on the file's (mtime, length): the home
 * screen walks every source's cache for Keep watching, the NEW badges, the
 * feed and the all-held check — on a fifty-channel family that was fifty
 * TSV parses per refresh, several times over. Now it is one parse per file
 * per change, across every VideoCache instance in the process.
 *
 * Two writes and only two. A fresh page 1 MERGES ([mergePage1]): new
 * uploads on top, the browsed tail kept, up to [MAX_ROWS] - unless page 1
 * is the source's whole list, when it replaces what was there. Scrolled depth
 * REPLACES ([saveBrowsed]), because it is page 1 plus everything below it
 * already. [touch] stamps an attempt without changing a row. There used to
 * be one plain save, and both warm paths called it with page 1 alone, so
 * every warm cut a channel a kid had scrolled through back to thirty rows -
 * and Surprise, suggestions and Keep watching shrank with it.
 */
class VideoCache(context: Context) {

    private val dir = DeviceStores.VIDEO_CACHE.file(context).apply { mkdirs() }

    private fun fileFor(sourceId: String) = File(dir, "$sourceId.tsv")

    fun load(sourceId: String): List<Video> {
        val file = fileFor(sourceId)
        if (!file.exists()) return emptyList()
        val stamp = file.lastModified() to file.length()
        MEMO[file.path]?.let { (seen, videos) -> if (seen == stamp) return videos }
        val parsed = runCatching {
            file.readLines().mapNotNull { line -> parseRow(line) }
        }.getOrDefault(emptyList())
        MEMO[file.path] = stamp to parsed
        return parsed
    }

    /**
     * How stale this source's cache is, in ms; [Long.MAX_VALUE] when there is
     * no file at all. Never-fetched wins outright, which is what makes a
     * just-added channel the first one a warm walk picks up — the same rule
     * [WarmPace.pick] sorts by, so the foreground and the worker agree
     * about which channel matters most.
     */
    fun ageMillis(sourceId: String, now: Long = System.currentTimeMillis()): Long {
        val file = fileFor(sourceId)
        return if (file.isFile) now - file.lastModified() else Long.MAX_VALUE
    }

    /**
     * A fresh page 1, merged over what is cached; returns what was kept.
     * Locked per source because two writers can meet on one channel - the
     * home's walk and a kid opening it - and a read-merge-write that
     * interleaves loses one of them. An empty page changes nothing: it is
     * not a channel that emptied, it is a fetch that brought nothing back.
     *
     * Takes the fetched page and not its rows, so no caller can drop what it
     * says about the rest of the list: a page that is the whole list
     * ([YouTubeRepository.UploadsPage.whole]) replaces the cache. Merged
     * instead, a video a parent took out of a whitelisted playlist stayed in
     * the cache for good - on the playlist screen, the home feed and Surprise,
     * and playable - because the merge keeps every row it cannot prove left.
     */
    fun mergePage1(sourceId: String, page: YouTubeRepository.UploadsPage): List<Video> =
        synchronized(lockFor(sourceId)) {
            if (page.videos.isEmpty()) return@synchronized load(sourceId)
            VideoCache.mergePage1(page.videos, load(sourceId), whole = page.whole).also { write(sourceId, it) }
        }

    /** Everything a kid has scrolled through, page 1 included: replaces the cache, up to [MAX_ROWS]. */
    fun saveBrowsed(sourceId: String, videos: List<Video>) {
        synchronized(lockFor(sourceId)) { write(sourceId, videos.take(MAX_ROWS)) }
    }

    /**
     * Stamps an attempt without changing a row: the age moves, the content
     * does not. A channel YouTube calls gone, or one that came back empty,
     * would otherwise keep no file, stay the stalest forever and cost a unit
     * of every walk; stamped, it waits out the window like any other.
     */
    fun touch(sourceId: String, now: Long = System.currentTimeMillis()) {
        synchronized(lockFor(sourceId)) {
            runCatching {
                val file = fileFor(sourceId)
                if (!file.exists()) {
                    file.createNewFile()
                    return@runCatching
                }
                val before = MEMO[file.path]
                if (file.setLastModified(now)) {
                    // Carry the parsed rows over to the new stamp, so the
                    // next read is not a re-parse of an unchanged file.
                    before?.let { (_, rows) -> MEMO[file.path] = (file.lastModified() to file.length()) to rows }
                } else {
                    write(sourceId, load(sourceId))
                }
            }
        }
    }

    private fun write(sourceId: String, videos: List<Video>) {
        runCatching {
            val file = fileFor(sourceId)
            file.writeAtomically(videos.joinToString("\n") { formatRow(it) })
            MEMO[file.path] = (file.lastModified() to file.length()) to videos
        }
    }

    companion object {
        private val MEMO = ConcurrentHashMap<String, Pair<Pair<Long, Long>, List<Video>>>()

        /** Rows a channel's cache holds at most: about seventeen pages, past where a kid scrolls. */
        const val MAX_ROWS = 500

        /**
         * Rows missing from inside page 1's window that still read as the
         * channel pulling them. More than this is a reshuffle - a creator
         * reordering, or YouTube serving a different sort - and pruning on
         * a reshuffle would wipe what a kid had browsed.
         */
        private const val MAX_PULLED = 5

        /** Across instances, like [MEMO]: the lock has to be the one every writer sees. */
        private val LOCKS = ConcurrentHashMap<String, Any>()

        private fun lockFor(sourceId: String): Any = LOCKS.computeIfAbsent(sourceId) { Any() }

        /**
         * Page 1 on top, then whatever was cached below page 1's last row.
         *
         * Rows cached ABOVE that row but missing from the page are videos
         * the channel pulled, and leave - truncation did get that right -
         * but only while at most [MAX_PULLED] are missing. A page whose last
         * row is not cached at all keeps everything: a channel that uploaded
         * more than a page since the last look has a gap, not a removal. The
         * page's copy of a row wins, so a title or a count moves on.
         *
         * Every one of those rules guesses at what lies past page 1. When
         * [whole] says nothing does, there is nothing to guess: the page is
         * the list.
         */
        internal fun mergePage1(
            page: List<Video>,
            existing: List<Video>,
            cap: Int = MAX_ROWS,
            whole: Boolean = false
        ): List<Video> {
            if (page.isEmpty()) return existing.take(cap)
            if (whole) return page.distinctBy { it.url }.take(cap)
            val urls = page.mapTo(HashSet()) { it.url }
            val cut = existing.indexOfFirst { it.url == page.last().url }
            val pulled = if (cut < 0) 0 else existing.take(cut + 1).count { it.url !in urls }
            val tail = if (cut >= 0 && pulled <= MAX_PULLED) existing.drop(cut + 1) else existing
            return (page + tail).distinctBy { it.url }.take(cap)
        }


        /**
         * One row: url, title, channel, thumb, seconds, and (new) view count —
         * blank when unknown. Rows written by older builds have five cells
         * and read back with a null count, so no migration is needed.
         */
        internal fun parseRow(line: String): Video? {
            val p = line.split('\t')
            if (p.size < 5) return null
            return Video(
                url = p[0],
                title = p[1],
                channelName = p[2],
                thumbnailUrl = p[3].ifEmpty { null },
                durationSeconds = p[4].toLongOrNull() ?: 0L,
                viewCount = p.getOrNull(5)?.toLongOrNull(),
                // Seventh cell, same append-only rule as the count: rows from
                // older builds read back with no date.
                publishedAt = p.getOrNull(6)?.toLongOrNull()
            )
        }

        internal fun formatRow(v: Video): String = listOf(
            v.url,
            v.title.tsvCell(),
            v.channelName.tsvCell(),
            v.thumbnailUrl.orEmpty(),
            v.durationSeconds.toString(),
            v.viewCount?.toString().orEmpty(),
            v.publishedAt?.toString().orEmpty()
        ).joinToString("\t")
    }
}
