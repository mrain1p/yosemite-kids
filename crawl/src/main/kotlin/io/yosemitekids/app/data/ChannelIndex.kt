package io.yosemitekids.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persistent, per-source search index: every video of every whitelisted
 * channel/playlist, trickle-crawled once and then kept current with page-1
 * deltas. Built only on the family's master device (see
 * [Whitelist.masterDeviceToken]); every other device receives it over the LAN
 * (`/index` endpoints in LanServer) so YouTube's rate limit is paid once.
 *
 * Storage: one JSON file per source under filesDir/search-index/, plus a
 * manifest of per-source state. Per-source files so a removed whitelist entry
 * is one delete, and a pushed delta replaces one file, not a monolith.
 *
 * [memoise]: the hub keeps each parsed source file in memory until it changes
 * (see [loadSource]), because it reads them per request and per media chunk.
 * A device opts out through its factory: it reads per search, and a
 * television's RAM is not the hub's.
 */
class ChannelIndex(private val dir: File, private val memoise: Boolean = true) {

    // No disk work here: construction happens on the main thread (activity
    // setup, remember{} in settings). mkdirs runs lazily on the write paths,
    // and the manifest loads on first state access — callers of anything
    // file-backed are already on Dispatchers.IO.

    private val manifestFile = File(dir, "manifest.json")

    /** Per-source crawl state, persisted so a crawl survives process death. */
    data class SourceState(
        /** Videos indexed so far. */
        val count: Int,
        /** Newest videoId seen (delta anchor). */
        val newestVideoId: String?,
        /** True once the crawl reached the channel's oldest video. */
        val complete: Boolean,
        /**
         * Set when YouTube answered the source with "does not exist", "terminated"
         * or the like (a ContentNotAvailableException): the reason, in YouTube's
         * words, and when. A gone source is not crawled again for a day
         * ([IndexCrawlRun.GONE_RETRY_MS]) and is never a *failed* run - one dead
         * channel used to fail the whole crawl and back off every other channel
         * with it. Cleared the moment a page of it arrives. The videos already
         * listed stay: the parent decides whether to remove the channel, and the
         * console and the phone say so beside it.
         */
        val gone: String? = null,
        val goneAt: Long = 0L,
        /**
         * The channel's picture and banner, from the first page of its last
         * crawl. The app resolves a channel and has them for free; the hub
         * never resolved one, so a browser's channel card wore the newest
         * video and the hero was a thumbnail upscaled. Null until crawled on
         * a build that keeps them.
         */
        val avatarUrl: String? = null,
        val bannerUrl: String? = null
    ) {
        /** Cheap change fingerprint: count+newest catches both deltas and
         *  rebuilds. Shared by statusJson and the master's push comparison. */
        fun contentHash(): Int = (count.toString() + ":" + (newestVideoId ?: "")).hashCode()
    }

    /** In-memory copy of the manifest; disk is the source of truth. Loaded on
     *  first access (off-main), and seeds the shared flow as a side effect. */
    @Volatile private var statesBacking: Map<String, SourceState>? = null
    private var states: Map<String, SourceState>
        get() = statesBacking ?: loadManifest().also {
            statesBacking = it
            sharedStates.value = it
        }
        set(value) {
            statesBacking = value
            sharedStates.value = value
        }

    /** One indexed video — the fields search and the results screen need. */
    data class IndexedVideo(
        val videoId: String,
        val title: String,
        val channelName: String,
        val thumbnailUrl: String?,
        val durationSeconds: Long,
        /** The whitelisted source this came from (drives profile visibility). */
        val sourceId: String,
        /**
         * YouTube's view count and upload time, when the crawl had them. Both
         * were computed on every crawl and dropped on the way to disk until
         * 1.9.0 (roadmap 2M), which is why the browser could not say "3 days
         * ago" or put "Popular first" in the order the television did. Null
         * for a row an older build wrote, until its source is crawled again;
         * null keeps the feed's own order and shows no age, never a guess.
         */
        val viewCount: Long? = null,
        val publishedAt: Long? = null
    ) {
        fun toVideo(): Video = Video(
            url = Video.watchUrl(videoId),
            title = title,
            channelName = channelName,
            thumbnailUrl = thumbnailUrl,
            durationSeconds = durationSeconds,
            viewCount = viewCount,
            publishedAt = publishedAt
        )
    }

    /**
     * One of a channel's own playlists as the crawl found it: the ids of its
     * first page, in playlist order, or null while the crawl has listed the
     * playlist but not yet fetched it. Every id YouTube gave is kept; which a
     * kid may see is decided where the page is answered, against the rows the
     * channel page is drawn from, so a playlist never shows more than the
     * channel would.
     */
    data class IndexedPlaylist(
        val id: String,
        val url: String,
        val name: String,
        val thumbnailUrl: String?,
        /** YouTube's count, for the strip; the page counts what the kid may see. */
        val videoCount: Long,
        val videoIds: List<String>?,
        /**
         * When [videoIds] were read (key "f"), so a re-taken listing can keep
         * a playlist whose count has not moved without trusting it for ever
         * (`PlaylistCrawlRun.REFETCH_MS`). A file from before it was kept
         * reads the listing's own time.
         */
        val fetchedAt: Long = 0L
    )

    /**
     * A channel's playlists, [complete] once every one has its videos, stamped
     * when the listing was taken. [newest] (key "nw") is the channel's newest
     * video when it was taken: the page 1 it answers to, so the playlist pass
     * can tell when the refresh has moved it. Null in a file from before it
     * was kept.
     */
    data class PlaylistListing(
        val at: Long,
        val complete: Boolean,
        val playlists: List<IndexedPlaylist>,
        val newest: String? = null
    )

    private val playlistsDir = File(dir, "playlists")

    private fun playlistsFile(sourceId: String) =
        File(playlistsDir, sourceId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".json")

    fun loadPlaylists(sourceId: String): PlaylistListing? {
        val f = playlistsFile(sourceId)
        if (!f.exists()) return null
        return runCatching {
            val o = JSONObject(f.readText())
            val arr = o.getJSONArray("playlists")
            val at = o.optLong("at", 0L)
            PlaylistListing(
                at = at,
                complete = o.optBoolean("complete", false),
                newest = o.optString("nw").ifEmpty { null },
                playlists = (0 until arr.length()).map { i ->
                    val p = arr.getJSONObject(i)
                    IndexedPlaylist(
                        id = p.getString("id"),
                        url = p.optString("url"),
                        name = p.optString("name"),
                        thumbnailUrl = p.optString("th").ifEmpty { null },
                        videoCount = p.optLong("n", 0L),
                        videoIds = p.optJSONArray("v")?.let { v -> (0 until v.length()).map { v.getString(it) } },
                        fetchedAt = p.optLong("f", at)
                    )
                }
            )
        }.getOrNull()
    }

    fun savePlaylists(sourceId: String, listing: PlaylistListing) {
        playlistsDir.mkdirs()
        val o = JSONObject().put("at", listing.at).put("complete", listing.complete)
        listing.newest?.let { o.put("nw", it) }
        val arr = JSONArray()
        listing.playlists.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("url", p.url)
                put("name", p.name)
                p.thumbnailUrl?.let { put("th", it) }
                put("n", p.videoCount)
                p.videoIds?.let { put("v", JSONArray(it)) }
                if (p.fetchedAt > 0L) put("f", p.fetchedAt)
            })
        }
        playlistsFile(sourceId).writeAtomically(o.put("playlists", arr).toString())
    }

    // ---- query -----------------------------------------------------------

    /**
     * Word match over title + channel name, restricted to [visibleSourceIds]
     * (the active kid's whitelist view + parent rulings applied by the caller).
     * The rule is the companion's [ChannelIndex.Companion.search]; this only
     * streams the stored files through it, one source in memory at a time.
     */
    fun search(query: String, visibleSourceIds: Set<String>): List<IndexedVideo> =
        match(SearchRank.terms(query), visibleSourceIds.asSequence().flatMap { loadSource(it).asSequence() })

    // ---- storage ---------------------------------------------------------

    private fun sourceFile(sourceId: String) =
        File(dir, sourceId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".json")

    /**
     * One source's rows, newest first. Read-only: on the hub the list is
     * shared by every caller until the file changes.
     *
     * The hub read every file of a kid's catalogue on every request
     * (`HubPolicy.catalogueFor`) and walked them again on every 2 MB chunk a
     * browser fetched (`HubPolicy.locate`), parsing each in full each time.
     * So a parse is kept, keyed on the file's (mtime, length), with the four
     * properties `HubStoreCacheTest` pins for the config and
     * `IndexReadCacheTest` pins here: a second read parses nothing; a write
     * through any instance is seen at once; a second same-length write
     * inside one mtime tick is seen too, because every write here clears its
     * entry rather than trusting the stamp; and a file replaced underneath
     * is seen through its stamp. A file that will not parse is never kept.
     *
     * Process-wide, in the companion, because instances are built per call
     * (see [mutateStates]), so a memo per instance would miss every other
     * instance's write. A write generation, read before the stamp and checked
     * when the parse is stored, keeps a parse that overlapped a write out of
     * it. Capped at [memoRows] rows, least recently read out first: the
     * hub's heap is about 192 MB (mem_limit 384m at MaxRAMPercentage=50), and
     * a catalogue over the cap falls back to re-parsing, which is never worse
     * than reading with no memo at all.
     */
    fun loadSource(sourceId: String): List<IndexedVideo> {
        val f = sourceFile(sourceId)
        if (!memoise) return if (f.exists()) parseSource(f.readText(), sourceId) else emptyList()
        val key = f.absolutePath
        // The generation first, then the stamp, then the bytes: rows newer
        // than their stamp only cost a re-parse, rows older would be served.
        val gen = Parsed.generation()
        val stamp = f.lastModified() to f.length()
        if (stamp.first == 0L) return emptyList()
        Parsed.get(key, stamp)?.let { return it }
        val rows = runCatching { f.readText() }.getOrNull()?.let { parseSourceOrNull(it, sourceId) } ?: return emptyList()
        Parsed.putIfUnchanged(key, stamp, rows, gen)
        return rows
    }

    private fun saveSource(sourceId: String, videos: List<IndexedVideo>) {
        dir.mkdirs()
        val arr = JSONArray()
        videos.forEach { v ->
            arr.put(JSONObject().apply {
                put("id", v.videoId)
                put("t", v.title)
                put("c", v.channelName)
                v.thumbnailUrl?.let { put("th", it) }
                put("d", v.durationSeconds)
                v.viewCount?.let { put("v", it) }
                v.publishedAt?.let { put("p", it) }
            })
        }
        val f = sourceFile(sourceId)
        f.writeAtomically(arr.toString())
        // After the write, never before: a read between a clear and the
        // write would put the old rows straight back. See [loadSource].
        Parsed.invalidate(f.absolutePath)
    }

    /** Whitelist edit removed a source — its index and crawl cursor go with it. */
    fun dropSource(sourceId: String) {
        sourceFile(sourceId).let { it.delete(); Parsed.invalidate(it.absolutePath) }
        playlistsFile(sourceId).delete()
        dropCursor(sourceId)
        dropProbeCount(sourceId)
        updateRefresh { it.remove(sourceId) }
        mutateStates { it - sourceId }
    }

    /**
     * Merge videos into a source's index, deduped on videoId. [append] = the
     * batch is older history from the back-catalog crawl (goes after what's
     * known); false = fresh page-1/delta videos (go before). Callers always
     * pass their batch newest-first.
     */
    fun addVideos(
        sourceId: String,
        videos: List<IndexedVideo>,
        complete: Boolean? = null,
        append: Boolean = false
    ) {
        if (videos.isEmpty() && complete == null) return
        synchronized(LOCK) { addVideosLocked(sourceId, videos, complete, append) }
    }

    private fun addVideosLocked(
        sourceId: String,
        videos: List<IndexedVideo>,
        complete: Boolean?,
        append: Boolean
    ) {
        val existing = loadSourceForWrite(sourceId)
        val known = existing.mapTo(HashSet()) { it.videoId }
        val fresh = videos.filter { it.videoId !in known }
        // A known row learns what this crawl knows about it: the count moves
        // with every crawl (popularity is not fixed) and the date fills in
        // once. This is how rows written before the index kept either catch
        // up - page 1 is re-read on every delta crawl, so the newest videos
        // date themselves within a day and the back catalogue as the harvest
        // walks it, with no re-crawl ordered for it.
        val incoming = videos.associateBy { it.videoId }
        var learned = false
        val refreshed = existing.map { row ->
            val seen = incoming[row.videoId] ?: return@map row
            val next = row.copy(
                viewCount = seen.viewCount ?: row.viewCount,
                publishedAt = row.publishedAt ?: seen.publishedAt
            )
            if (next != row) learned = true
            next
        }
        if (fresh.isEmpty() && complete == null && !learned) return
        val merged = if (append) refreshed + fresh else fresh + refreshed
        saveSource(sourceId, merged)
        val prev = loadManifest()[sourceId]
        // A harvest append (complete unset — the crawler always passes it
        // explicitly) that finds videos we didn't know, on a source marked
        // complete, is proof the backward crawl stopped early: unknown videos
        // in the middle of history can't be forward growth, and the kid whose
        // scrolling surfaced them already paid the network cost. Clear the
        // flag so the crawler resumes. The prepend path is exempt — a new
        // upload at the top is normal and says nothing about the back catalog.
        // This recovery is what makes accepting a possibly-wrong "complete"
        // after repeated exhaustion probes safe (see IndexCrawler.crawlOnce).
        val resolvedComplete = when {
            complete != null -> complete
            append && fresh.isNotEmpty() && prev?.complete == true -> false
            else -> prev?.complete ?: false
        }
        // Built fresh rather than copied: a page that arrives is proof the
        // source is back, so a `gone` mark does not survive it.
        mutateStates {
            it + (sourceId to SourceState(
                count = merged.size,
                newestVideoId = merged.firstOrNull()?.videoId ?: prev?.newestVideoId,
                complete = resolvedComplete,
                avatarUrl = prev?.avatarUrl,
                bannerUrl = prev?.bannerUrl
            ))
        }
    }

    fun state(sourceId: String): SourceState? = states[sourceId]

    /** The channel's art as its first page carried it; written only when it changed. */
    fun setArt(sourceId: String, avatarUrl: String?, bannerUrl: String?) {
        mutateStates { all ->
            val prev = all[sourceId] ?: SourceState(count = 0, newestVideoId = null, complete = false)
            val next = prev.copy(avatarUrl = avatarUrl ?: prev.avatarUrl, bannerUrl = bannerUrl ?: prev.bannerUrl)
            if (next == prev) all else all + (sourceId to next)
        }
    }

    /**
     * YouTube refused this source outright. Kept beside the crawl state so the
     * run loop skips it and every face can say why. Whatever was indexed stays.
     */
    fun markGone(sourceId: String, reason: String, at: Long) {
        mutateStates { all ->
            val prev = all[sourceId] ?: SourceState(count = 0, newestVideoId = null, complete = false)
            all + (sourceId to prev.copy(gone = reason.take(160), goneAt = at))
        }
    }
    fun allStates(): Map<String, SourceState> = states

    // ---- manifest + LAN sync ----------------------------------------------

    private fun loadManifest(): Map<String, SourceState> = runCatching {
        if (!manifestFile.exists()) return emptyMap()
        val o = JSONObject(manifestFile.readText())
        o.keys().asSequence().associateWith { id ->
            val s = o.getJSONObject(id)
            SourceState(
                count = s.optInt("count", 0),
                newestVideoId = s.optString("newest").ifEmpty { null },
                complete = s.optBoolean("complete", false),
                gone = s.optString("gone").ifEmpty { null },
                goneAt = s.optLong("goneAt", 0L),
                avatarUrl = s.optString("avatar").ifEmpty { null },
                bannerUrl = s.optString("banner").ifEmpty { null }
            )
        }
    }.getOrDefault(emptyMap())

    /**
     * Read-modify-write the manifest with every other instance held off, and
     * from DISK rather than from this instance's copy.
     *
     * A ChannelIndex is constructed per call in places - the LAN server builds
     * one for each `POST /index` - while the crawl worker holds one for the
     * five minutes of a run. Two instances over one directory are two views of
     * one file, so a write that trusted a stale in-memory map would erase
     * whatever the other instance had just recorded: the worker's later write
     * silently dropping a pushed source, or the push dropping a run's work.
     * Neither shows up as an error; the source simply reads as never crawled.
     */
    private fun mutateStates(edit: (Map<String, SourceState>) -> Map<String, SourceState>) {
        synchronized(LOCK) {
            val next = edit(loadManifest())
            statesBacking = next
            sharedStates.value = next
            saveManifest(next)
        }
    }

    /** Callers hold [LOCK] and pass the map they just derived from disk. */
    private fun saveManifest(snapshot: Map<String, SourceState>) {
        dir.mkdirs()
        val o = JSONObject()
        snapshot.forEach { (id, s) ->
            o.put(id, JSONObject().apply {
                put("count", s.count)
                s.newestVideoId?.let { put("newest", it) }
                put("complete", s.complete)
                s.gone?.let { put("gone", it); put("goneAt", s.goneAt) }
                s.avatarUrl?.let { put("avatar", it) }
                s.bannerUrl?.let { put("banner", it) }
            })
        }
        manifestFile.writeAtomically(o.toString())
        sharedStates.value = snapshot
    }

    /**
     * Re-read the manifest from disk and republish the shared flow. The flow
     * is process-local, so a crawl that ran in the WorkManager process (or
     * before this screen opened) only shows up after a refresh — the settings
     * refresh icon calls this.
     */
    fun refresh() {
        synchronized(LOCK) { states = loadManifest() }
        sharedStates.value = states
        lastRun.value = lastRunInfo()
    }

    // ---- run telemetry (diagnostics in the settings status section) --------

    private val runFile = File(dir, "last-run.json")

    /** One crawl worker run's outcome, for the "Previous run" diagnostics line. */
    data class RunInfo(val atMillis: Long, val pages: Int, val failed: Boolean)

    fun recordRun(pages: Int, failed: Boolean) {
        runCatching {
            dir.mkdirs()
            runFile.writeAtomically(
                JSONObject()
                    .put("at", System.currentTimeMillis())
                    .put("pages", pages)
                    .put("failed", failed)
                    .toString()
            )
        }
        lastRun.value = RunInfo(System.currentTimeMillis(), pages, failed)
    }

    fun lastRunInfo(): RunInfo? = runCatching {
        if (!runFile.exists()) return null
        val o = JSONObject(runFile.readText())
        RunInfo(o.getLong("at"), o.optInt("pages", 0), o.optBoolean("failed", false))
    }.getOrNull()

    /** Compact per-source fingerprint for /index-status: what a peer needs to
     *  decide whether a push is worthwhile. */
    fun statusJson(): String {
        val o = JSONObject()
        states.forEach { (id, s) ->
            o.put(id, JSONObject().apply {
                put("count", s.count)
                put("complete", s.complete)
                put("hash", s.contentHash())
            })
        }
        return o.toString()
    }

    /** Serialize one source for a LAN push. Null when we have nothing for it. */
    fun exportSource(sourceId: String): String? {
        val f = sourceFile(sourceId)
        return if (f.exists()) f.readText() else null
    }

    /** Apply a pushed source file (from the master). Replaces ours wholesale. */
    fun importSource(sourceId: String, json: String, state: SourceState) {
        synchronized(LOCK) {
            saveSource(sourceId, parseSource(json, sourceId))
            mutateStates { it + (sourceId to state) }
        }
    }

    /** Wire format for a LAN push: state line, then the video array. */
    fun exportSourceWithState(sourceId: String): String? {
        val videos = exportSource(sourceId) ?: return null
        val s = states[sourceId] ?: return null
        val head = JSONObject().apply {
            put("count", s.count)
            s.newestVideoId?.let { put("newest", it) }
            put("complete", s.complete)
            s.avatarUrl?.let { put("avatar", it) }
            s.bannerUrl?.let { put("banner", it) }
        }
        return head.toString() + "\n" + videos
    }

    /**
     * Receiver side of [exportSourceWithState].
     *
     * False when the body isn't the state-line + array shape (the server answers 400).
     */
    fun importSourceWithState(sourceId: String, body: String): Boolean {
        val nl = body.indexOf('\n')
        if (nl <= 0) return false
        val head = runCatching { JSONObject(body.substring(0, nl)) }.getOrNull() ?: return false
        importSource(
            sourceId,
            body.substring(nl + 1),
            SourceState(
                count = head.optInt("count", 0),
                newestVideoId = head.optString("newest").ifEmpty { null },
                complete = head.optBoolean("complete", false),
                gone = head.optString("gone").ifEmpty { null },
                goneAt = head.optLong("goneAt", 0L),
                avatarUrl = head.optString("avatar").ifEmpty { null },
                bannerUrl = head.optString("banner").ifEmpty { null }
            )
        )
        return true
    }

    /**
     * Import a source pulled from a hub by union: the hub's videos are added
     * to what this device holds, never replacing it, and "complete" is the
     * stronger of the two claims. A phone that was master before the hub
     * took over may hold more than the hub for a while, and a pull must not
     * shrink it. Same wire format as [importSourceWithState], which the push
     * path keeps: a master's push replaces, because the master is the
     * authority; a pull merges, because the puller might be.
     */
    fun importSourceUnion(sourceId: String, body: String): Boolean {
        val nl = body.indexOf('\n')
        if (nl <= 0) return false
        val head = runCatching { JSONObject(body.substring(0, nl)) }.getOrNull() ?: return false
        val videos = parseSource(body.substring(nl + 1), sourceId)
        // A body whose array will not parse must not land as an empty source.
        if (videos.isEmpty() && head.optInt("count", 0) > 0) return false
        val complete = head.optBoolean("complete", false) || (states[sourceId]?.complete ?: false)
        addVideos(sourceId, videos, complete = complete)
        return true
    }

    private fun parseSource(json: String, sourceId: String): List<IndexedVideo> =
        parseSourceOrNull(json, sourceId) ?: emptyList()

    /**
     * The rows in [json], or null when it will not parse.
     *
     * Read paths treat null as an empty channel, which is survivable - a search
     * misses it until the next crawl. The WRITE path must not: `addVideos`
     * writes back what it read plus the new page, so one torn file read as
     * empty becomes a channel whose whole back catalogue is replaced by
     * whatever page the crawl happened to be on, with the cursor still pointing
     * past it. See [loadSourceForWrite].
     */
    private fun parseSourceOrNull(json: String, sourceId: String): List<IndexedVideo>? =
        runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                IndexedVideo(
                    videoId = o.getString("id"),
                    title = o.getString("t"),
                    channelName = o.optString("c"),
                    thumbnailUrl = o.optString("th").ifEmpty { null },
                    durationSeconds = o.optLong("d", 0),
                    sourceId = sourceId,
                    viewCount = if (o.has("v")) o.getLong("v") else null,
                    publishedAt = if (o.has("p")) o.getLong("p") else null
                )
            }
        }.getOrNull()

    /**
     * What `addVideos` reads before it writes. A file that is there and will
     * not parse is renamed aside and its crawl cursor dropped, so the next run
     * rebuilds the channel from its first page instead of writing a stump over
     * it. The quarantined copy stays on the volume: it is the only evidence of
     * what was lost, and it costs one file.
     */
    private fun loadSourceForWrite(sourceId: String): List<IndexedVideo> {
        val f = sourceFile(sourceId)
        if (!f.exists()) return emptyList()
        val text = f.readText()
        if (text.isBlank()) return emptyList()
        parseSourceOrNull(text, sourceId)?.let { return it }
        val bad = File(dir, f.name + ".corrupt")
        // Over an older quarantined copy, in one move (guard 107).
        runCatching { f.moveOver(bad) }
        Parsed.invalidate(f.absolutePath)
        dropCursor(sourceId)
        System.err.println(
            "index for $sourceId would not parse; kept it as ${bad.path} and ordered a fresh crawl"
        )
        return emptyList()
    }

    // ---- crawl cursors ----------------------------------------------------

    private val cursorsFile = File(dir, "cursors.json")

    /**
     * Opaque per-source pagination cursor, persisted so a WorkManager run
     * resumes where the previous one stopped instead of re-walking from page 1
     * (which stalled any channel deeper than one run's page budget forever).
     * The JSON is the crawler's — this just stores it.
     */
    fun loadCursor(sourceId: String): String? = runCatching {
        if (!cursorsFile.exists()) return null
        JSONObject(cursorsFile.readText()).optString(sourceId).ifEmpty { null }
    }.getOrNull()

    fun saveCursor(sourceId: String, json: String) = updateCursors { it.put(sourceId, json) }

    fun dropCursor(sourceId: String) = updateCursors { it.remove(sourceId) }

    private fun updateCursors(mutate: (JSONObject) -> Unit) = synchronized(LOCK) {
        runCatching {
            val o = if (cursorsFile.exists()) JSONObject(cursorsFile.readText()) else JSONObject()
            mutate(o)
            dir.mkdirs()
            cursorsFile.writeAtomically(o.toString())
        }
    }

    // ---- exhaustion probes --------------------------------------------------

    private val probesFile = File(dir, "probes.json")

    /**
     * Consecutive "full first page, no continuation" probes per source (see
     * IndexCrawler.crawlOnce), persisted so the count survives process death
     * between 15-minute worker runs. Its own file, not part of the manifest:
     * this is master-only crawl bookkeeping and must not leak into
     * contentHash, statusJson or the LAN wire format. Not in cursors.json
     * either — the park branch that increments this also forgets the cursor,
     * and the counter must survive exactly that call.
     */
    fun loadProbeCount(sourceId: String): Int = runCatching {
        if (!probesFile.exists()) return 0
        JSONObject(probesFile.readText()).optInt(sourceId, 0)
    }.getOrDefault(0)

    fun saveProbeCount(sourceId: String, count: Int) = updateProbes { it.put(sourceId, count) }

    fun dropProbeCount(sourceId: String) = updateProbes { it.remove(sourceId) }

    private fun updateProbes(mutate: (JSONObject) -> Unit) = synchronized(LOCK) {
        runCatching {
            val o = if (probesFile.exists()) JSONObject(probesFile.readText()) else JSONObject()
            mutate(o)
            dir.mkdirs()
            probesFile.writeAtomically(o.toString())
        }
    }

    // ---- the hub's refresh ------------------------------------------------

    private val refreshFile = File(dir, "refresh.json")

    /**
     * When each finished source's page 1 is next due from the hub's
     * [RefreshRun] (sourceId to millis). Its own file, like probes.json and
     * for the same reason: it is master-only bookkeeping, and must not leak
     * into the manifest, contentHash, statusJson or the LAN wire. One read
     * per run; empty when the file is missing or will not parse, which only
     * makes every finished source due at once, never skips one.
     */
    fun refreshDue(): Map<String, Long> = runCatching {
        if (!refreshFile.exists()) return emptyMap()
        val o = JSONObject(refreshFile.readText())
        o.keys().asSequence().associateWith { o.getLong(it) }
    }.getOrDefault(emptyMap())

    fun setRefreshDue(sourceId: String, at: Long) = updateRefresh { it.put(sourceId, at) }

    private fun updateRefresh(mutate: (JSONObject) -> Unit) = synchronized(LOCK) {
        runCatching {
            val o = if (refreshFile.exists()) JSONObject(refreshFile.readText()) else JSONObject()
            mutate(o)
            dir.mkdirs()
            refreshFile.writeAtomically(o.toString())
        }
    }

    companion object {
        /**
         * One lock for every instance over every directory.
         *
         * A process only ever has one family's index open, so a single monitor
         * costs nothing and removes the question of which directory a caller
         * meant. It is held across a read-modify-write of the manifest, a
         * source file, the cursors and the probes - see [mutateStates].
         */
        internal val LOCK = Any()

        /**
         * Process-wide live view of every instance's states, so the settings
         * screen (its own ChannelIndex instance) watches the ViewModel/worker
         * instances' progress without sharing an object. Updated on every
         * manifest write; seeded lazily by the first instance.
         */
        val sharedStates = kotlinx.coroutines.flow.MutableStateFlow(emptyMap<String, SourceState>())

        /** Live last-run info, so the settings line updates the moment a run lands. */
        val lastRun = kotlinx.coroutines.flow.MutableStateFlow<RunInfo?>(null)

        /**
         * Rows the read memo keeps at most, across every source ([loadSource]).
         * A row is about half a kilobyte parsed, so this is about 50 MB of the
         * hub's ~192 MB heap: a family of two hundred 500-video channels fits.
         */
        const val MEMO_ROWS = 100_000

        /** [MEMO_ROWS], shrunk by tests that need to see an eviction. */
        @Volatile internal var memoRows = MEMO_ROWS

        /** The read memo: parses by absolute path, least recently read first. */
        private object Parsed {
            private class Entry(val stamp: Pair<Long, Long>, val rows: List<IndexedVideo>)

            private val byPath = LinkedHashMap<String, Entry>(16, 0.75f, true)
            private var total = 0
            private var generation = 0L

            @Synchronized fun generation(): Long = generation

            @Synchronized fun get(key: String, stamp: Pair<Long, Long>): List<IndexedVideo>? =
                byPath[key]?.takeIf { it.stamp == stamp }?.rows

            /** Kept only when no write landed since [gen] was read: a parse that overlapped one may hold either copy. */
            @Synchronized fun putIfUnchanged(key: String, stamp: Pair<Long, Long>, rows: List<IndexedVideo>, gen: Long) {
                if (gen != generation) return
                byPath.put(key, Entry(stamp, rows))?.let { total -= it.rows.size }
                total += rows.size
                // The newest entry stays even alone over the cap, so a single
                // huge source is still read once per change.
                val it = byPath.entries.iterator()
                while (total > memoRows && byPath.size > 1 && it.hasNext()) {
                    val eldest = it.next()
                    if (eldest.key == key) continue
                    total -= eldest.value.rows.size
                    it.remove()
                }
            }

            @Synchronized fun invalidate(key: String) {
                generation++
                byPath.remove(key)?.let { total -= it.rows.size }
            }
        }

        /**
         * The one search match: every term of [query] ([SearchRank.terms]) is
         * a word of the row's title or channel name ([SearchMatcher.hits]). The phone runs it over
         * the stored files (the instance [search]); the hub over the rows
         * `HubPolicy.catalogueFor` already let through, which it holds in
         * memory. The hub had its own copy of the rule, identical until one
         * of the two was changed.
         */
        fun search(query: String, rows: Iterable<IndexedVideo>): List<IndexedVideo> =
            match(SearchRank.terms(query), rows.asSequence())

        // A Sequence so the phone's file walk stays lazy: one source's rows in
        // memory at a time, never the whole index flattened first.
        private fun match(terms: List<String>, rows: Sequence<IndexedVideo>): List<IndexedVideo> =
            if (terms.isEmpty()) emptyList()
            else rows.filter { v ->
                val title = SearchMatcher.words(v.title)
                val channel by lazy(LazyThreadSafetyMode.NONE) { SearchMatcher.words(v.channelName) }
                terms.all { t ->
                    title.any { SearchMatcher.hits(t, it) } || channel.any { SearchMatcher.hits(t, it) }
                }
            }.toList()
    }
}
