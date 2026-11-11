package io.yosemitekids.app.ui

import io.yosemitekids.app.data.Diag
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.yosemitekids.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Search hits screened per window — the bill tracks what's actually looked at,
 *  not the thousands a broad query can match against a full back catalog. */
private const val SEARCH_SCREEN_BATCH = 50

/** Home feed: this many newest per channel, interleaved, capped overall. */
private const val FEED_PER_CHANNEL = KidHome.FEED_PER_CHANNEL
private const val FEED_MAX = KidHome.FEED_MAX
/** History shelf: the most recent this many watches. */
private const val HISTORY_MAX = 120
/** The TV home row is a glance, not the shelf. Shared, so the browser's is the same glance. */
private const val HISTORY_ROW_MAX = KidHome.HISTORY_ROW_MAX
/** "More like what you watch" is one row, not a second feed. */
private const val SUGGEST_ROW_MAX = KidHome.SUGGEST_ROW_MAX
/** Playlists shown in a channel page row. */
private const val PLAYLIST_ROW_MAX = 30
/** Videos a You shelf carries (its row shows the first dozen; "See all" unfolds the rest in place). */
private const val YOU_PAGE_MAX = 60
/** Parent-picked playlist rows fetched per channel visit (each is one page request when uncached). */
private const val PLAYLIST_SHELVES_MAX = 3
/** A parent-added home row (HomeRowKind) is a shelf's worth, like the browser's. */
private const val CUSTOM_ROW_MAX = 12
/**
 * Each channel's newest cached rows sent to screening at every refresh: one
 * uploads page, which is what the old every-channel warm screened. From the
 * cache, so a rules change re-screens the whole home without asking YouTube.
 */
private const val SCREEN_HEAD = 30
/** Channels Surprise fetches live when no cache has anything yet; the walk fills the rest within a minute. */
private const val SURPRISE_LIVE_MAX = 3

/**
 * One authoritative screen-time read: everything the chrome and the kid's own
 * page need to know about today's rules, taken together so they can never
 * describe two different moments.
 */
private data class ScreenTimeRead(
    val remaining: List<io.yosemitekids.app.data.Remaining>,
    val kidState: KidState,
    val windows: List<TimeWindow>,
    val watchedTodayMin: Int,
    val budgetTodayMin: Int?
)

private fun UiState.withScreenTime(r: ScreenTimeRead): UiState = copy(
    remaining = r.remaining,
    kidState = r.kidState,
    timeWindows = r.windows,
    watchedTodayMin = r.watchedTodayMin,
    budgetTodayMin = r.budgetTodayMin
)

class MainViewModel(
    private val whitelist: WhitelistRepository,
    private val history: WatchHistoryStore,
    private val sourceCache: SourceCache,
    private val videoCache: VideoCache,
    /** Per-channel playlist listings for the "By playlist" layout; null in tests. */
    private val playlistsCache: ChannelPlaylistsCache? = null,
    private val usage: UsageStore,
    private val sessionGuard: SessionGuard,
    private val watchlistStore: SavedListStore,
    private val watchLaterStore: SavedListStore,
    private val queueStore: QueueStore,
    /** The kid's favourite channels (SavedListStore.CHANNELS); null in tests. */
    private val channelFavStore: SavedListStore? = null,
    private val pairingStore: PairingStore? = null,
    /** Phone role: lets the periodic sync re-push config a device missed while off. */
    private val configStore: ConfigStore? = null,
    /**
     * Where "your change lost" is recorded for this parent to find later.
     * Null on kid devices and in tests — a child must never be shown that
     * their parents disagreed about their rules.
     */
    private val syncNotices: SyncNotices? = null,
    /**
     * What to run when a config lands during this device's own sweep.
     *
     * The same lambda the LAN server is given for an inbound push, so both
     * arrival paths settle the kid's pending restyle and raise the "your
     * rules changed" pill. Hanging that off the inbound path alone was
     * harmless only while phones were the only devices that swept: a device
     * merging on its own never cleared the overlay, so its hash differed
     * from its peer's forever and it re-merged every five minutes.
     *
     * Null in tests, which have no Context to notify from.
     */
    private val onConfigApplied: ((Whitelist, Whitelist) -> Unit)? = null,
    /** This kid's chip choices (sort, filters); null in tests. */
    private val kidPrefs: KidPrefs? = null,
    /** Offline downloads (phones); null on TV and in tests. */
    private val downloadStore: DownloadStore? = null,
    /** Parent-sideloaded local files (phones); null on TV and in tests. */
    private val localLibrary: LocalLibrary? = null,
    /** True when there's no network at launch — lands the kid on Downloads. */
    private val isOffline: () -> Boolean = { false },
    /** Serializes this device's watch state for cross-device sync. */
    private val exportWatchState: () -> String = { "{}" },
    /** Merges a peer's watch state into this device. Returns true if applied. */
    private val mergeWatchState: (String) -> Boolean = { false },
    /** Serializes this device's AI verdicts for cross-device sharing. */
    private val exportVerdicts: () -> String = { "{}" },
    /** Imports a peer's AI verdicts. Returns true when any were new. */
    private val mergeVerdicts: (String) -> Boolean = { false },
    /**
     * Adopts a device's pending kid looks (`GET /looks`) into this phone's
     * config. Returns true when the config changed — the sweep then pushes it.
     */
    private val mergeLooks: (String) -> Boolean = { false },
    /**
     * Snapshots a device's stats into the phone-side cache. Riding the periodic
     * sync keeps the snapshot warm, so the parent's Stats page has yesterday's
     * picture even when the TV has been off all day.
     */
    private val cacheStats: suspend (PairedDevice) -> Unit = {},
    /**
     * Warms thumbnails into Coil's disk cache, one at a time, so the trickle
     * never competes with the images currently on screen.
     */
    private val prefetchThumbs: suspend (List<String>) -> Unit = {},
    /** AI screening gate; null in tests. Unscreened/blocked videos never render. */
    private val screener: io.yosemitekids.app.data.Screener? = null,
    /** Whose home screen this is; null = pre-profile single-kid behavior. */
    private val activeProfileId: String? = null,
    /** Search index; null in tests. The crawler runs only on the master device. */
    private val channelIndex: ChannelIndex? = null,
    /** The kid's recent searches (phones); null on TV and in tests. */
    private val searchHistory: SearchHistoryStore? = null,
    /**
     * When this device first met each source — the Just added order, and the
     * trigger for warming a newcomer at once. Device-wide, not per kid, and
     * folded over the *whole* whitelist so two kids on one device agree.
     */
    private val firstSeen: io.yosemitekids.app.data.SourceFirstSeen? = null,
    /**
     * This device, for the watch-ledger trade at the end of a sweep. Null in
     * tests, which have neither a `filesDir` nor a `SessionGuard` — and a
     * family that shares no budget trades nothing with it either way.
     */
    private val appContext: android.content.Context? = null,
    private val yt: YouTubeRepository = YouTubeRepository()
) : ViewModel() {

    private val crawler = channelIndex?.let { IndexCrawler(yt, it) }

    init {
        android.util.Log.i("YosemiteKids", "MainViewModel created for profile=$activeProfileId")
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state
    private var sources: List<Source> = emptyList()

    /**
     * This kid's blocks and minimum length, built once per config read: the
     * row rule every shelf on this home runs (KidFilter, guard 46). Read it
     * through [kidFilter], never directly — this copy's screening rules are
     * the ones the config alone could give.
     *
     * Holds the screener's store from the start, not KidFilter.NONE: the
     * first paint from the tile cache runs before the config is read, and a
     * filter with no store there would show every unscreened row the
     * screener (already configured at warm) is hiding.
     */
    private var rowRules: KidFilter =
        KidFilter(emptySet(), 0, screener?.store, ScreeningRules())

    /**
     * [rowRules] with the screener's live rules laid over it, built per use:
     * the channel notes move as tiles resolve (applyTiles), and the screening
     * batches judge by the screener's rules, so the shelves must too. With no
     * screener (the tests) it consults no screening, as before.
     */
    private fun kidFilter(): KidFilter = screener?.let { rowRules.withRules(it.rules) } ?: rowRules
    /**
     * The tiles of channels in the family config that belong to other kids
     * (KidReach.siblingTiles) — whose cached and indexed rows place a
     * sibling's downloads, to keep them off this kid's offline shelf.
     */
    private var hiddenTiles: List<Source> = emptyList()

    /** The unfiltered videos behind the current screen; progress/filtering applied on top. */
    private var rawVideos: List<Video> = emptyList()

    // Pagination state for the currently open source.
    private var feedHandle: YouTubeRepository.FeedHandle? = null
    private var uploadsNextPage: org.schabi.newpipe.extractor.Page? = null
    private var loadingMore = false

    /**
     * The offline shelf through this kid's eyes: YouTube downloads follow
     * their channel's per-kid switches, local folders their own visibility.
     *
     * A download is placed by VIDEO ID ([siblingsDownloads]): it records its
     * video and the uploader's name, never its source, and the name join this
     * replaced lost both ways — a parent's label on a restricted channel
     * renamed its tile, so that channel's downloads reached a sibling, and a
     * download from one of this kid's own playlists vanished when its
     * uploader shared a name with a sibling's channel. A
     * download no source on the device holds stays: the parent approved it
     * for this device. Cache and index reads — call off-main.
     */
    private fun visibleDownloads(): List<Video> {
        val done = downloadStore?.downloadedVideos().orEmpty()
        val hide = siblingsDownloads(done.mapNotNullTo(HashSet()) { it.videoId })
        return done.filter { v -> v.videoId.let { it == null || it !in hide } } +
            localLibrary?.videos(activeProfileId).orEmpty()
    }

    private fun visibleDownloadUrls(): Set<String> =
        visibleDownloads().map { it.url }.toSet()

    /**
     * Downloads still on their way — waiting on the parent's approval, queued,
     * or fetching. Not playable yet, which the card says with a percentage
     * over a scrim; the same hold menu still cancels them. A sibling's are
     * placed by video id, as in [visibleDownloads].
     */
    private fun downloadsInFlight(): List<Video> {
        val waiting = downloadStore?.entries().orEmpty().filter { it.status != DownloadStatus.DONE }
        val hide = siblingsDownloads(waiting.mapNotNullTo(HashSet()) { it.video.videoId })
        return waiting
            .filter { e -> e.video.videoId.let { it == null || it !in hide } }
            .sortedByDescending { it.requestedAt }
            .map { it.video }
    }

    /**
     * Which of [ids] only a sibling's source holds (KidReach.siblingsOnly).
     * Reads nothing while the device has no downloads or the family has no
     * restricted channels, and this kid's own rows only once a sibling's
     * placed one. Each source counts its cached page and its index rows.
     */
    private fun siblingsDownloads(ids: Set<String>): Set<String> {
        val theirs = hiddenTiles
        if (ids.isEmpty() || theirs.isEmpty()) return emptySet()
        // Lazy to the file: a source's index rows are parsed only if its
        // cached page did not already settle every id in question.
        fun on(s: Source): Sequence<String> = sequence {
            for (v in videoCache.load(s.id)) v.videoId?.let { yield(it) }
            channelIndex?.loadSource(s.id)?.forEach { yield(it.videoId) }
        }
        return KidReach.siblingsOnly(ids, theirs.asSequence().flatMap(::on), sources.asSequence().flatMap(::on))
    }

    /** Downloaded video URL → bytes on disk, for the "channel · 142 MB" line. */
    private fun downloadSizes(): Map<String, Long> =
        downloadStore?.let { store ->
            store.entries()
                .filter { it.status == DownloadStatus.DONE }
                .mapNotNull { e -> e.video.videoId?.let { e.video.url to store.sizeOf(it) } }
                .toMap()
        }.orEmpty()

    /** Set by the hosting composition; false while another kid's home is up. */
    @Volatile
    var uiActive = true

    /**
     * Phone-side config reconcile: an Allow/Block (or any settings edit) made
     * while a kid device was off must still land when it wakes — the original
     * push just failed silently. If a paired device answers with a *different,
     * older* config, push ours again; a device carrying a newer config (another
     * admin phone edited meanwhile) is left alone for a deliberate Push/Pull.
     */

    fun syncConfigState() {
        val store = configStore ?: return
        val pairing = pairingStore ?: return
        viewModelScope.launch {
            ConfigSync.reconcile(
                store, pairing, syncNotices, onConfigApplied, mergeLooks,
                onChanged = { refresh() },
                // Surfaced as the ring round the avatar. All of this used to
                // happen with nothing on screen to say so.
                onSweeping = { _state.value = _state.value.copy(syncing = it) },
                index = channelIndex,
                context = appContext
            )
        }
    }

    @Volatile
    private var watchSyncInFlight = false

    /**
     * Exchange watch progress + saved list + AI verdicts with every paired device
     * (phone acts as the hub): pull-merge theirs, push the merged state back.
     * LWW converges; verdicts are add-only per rules version.
     */
    fun syncWatchState() {
        val devices = pairingStore?.paired().orEmpty()
        if (devices.isEmpty() || watchSyncInFlight) return
        watchSyncInFlight = true
        // Process-wide, so the background sweep's trade with a hub
        // (WatchSync.exchange, from ConfigSync) stands aside meanwhile.
        WatchSync.phoneSweep.set(true)
        viewModelScope.launch {
            try {
                var changed = false
                var newVerdicts = false
                devices.forEach { device ->
                    // Merge/export are prefs + JSON work — same off-main rule as
                    // the verdict pair below.
                    LanClient.fetchWatchState(device)?.let { json ->
                        if (withContext(Dispatchers.IO) { mergeWatchState(json) }) changed = true
                    }
                    LanClient.pushWatchState(device, withContext(Dispatchers.IO) { exportWatchState() })
                    // Verdict-sharing: pull-merge what each device has screened, so a
                    // video the TV already ruled on is never re-billed to the AI here.
                    LanClient.fetchVerdicts(device)?.let { json ->
                        val fresh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            mergeVerdicts(json)
                        }
                        if (fresh) newVerdicts = true
                    }
                    cacheStats(device)
                }
                // Push the merged set back after every pull, so verdicts also hop
                // between kid devices through this phone (they never talk directly).
                val export = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    exportVerdicts()
                }
                devices.forEach { LanClient.pushVerdicts(it, export) }
                if (changed) refreshProgress()
                // Imported verdicts can clear or hold videos on the current screen.
                if (newVerdicts) reapplyScreening()
            } finally {
                watchSyncInFlight = false
                WatchSync.phoneSweep.set(false)
            }
        }
    }

    /**
     * Master-only: push index sources whose content hash differs from what each
     * paired device reports. Compared per source, so a one-channel delta ships
     * one small file, not the family's whole index.
     */
    @Volatile
    private var indexSyncInFlight = false

    fun syncIndex() {
        val index = channelIndex ?: return
        val devices = pairingStore?.paired().orEmpty()
        if (devices.isEmpty() || indexSyncInFlight) return
        indexSyncInFlight = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val me = pairingStore?.deviceToken() ?: return@launch
                val master = configStore?.load()?.masterDeviceToken
                // The legacy relay. From IndexPull.FIRST_PULLING_VERSION_CODE
                // a device pulls the index from the hub itself; older TVs
                // still receive it by push. While a hub holds the slot, this
                // phone relays what it pulled to those, and only to those.
                // Never to the hub: it takes nobody's copy (no POST /index).
                val isParent = pairingStore?.role() != io.yosemitekids.app.data.PairingStore.Role.KID
                val relayForHub = master != null &&
                    io.yosemitekids.app.data.MasterToken.isHub(master) && isParent
                if (master != me.value && !relayForHub) return@launch
                devices.filterNot { it.isHub }.forEach { device ->
                    if (relayForHub) {
                        val v = LanClient.fullStatus(device).status?.versionCode ?: return@forEach
                        if (v >= io.yosemitekids.app.data.IndexPull.FIRST_PULLING_VERSION_CODE) return@forEach
                    }
                    val remoteStatus = LanClient.indexStatus(device) ?: return@forEach
                    val remote = runCatching { org.json.JSONObject(remoteStatus) }
                        .getOrNull() ?: return@forEach
                    index.allStates().forEach { (sourceId, state) ->
                        // contentHash is count:newest only, so a completeness
                        // flip with no new videos (exhaustion accepted after
                        // repeated probes, or a harvest un-completing) would
                        // never ship on the hash alone — compare the flag too.
                        // Deliberately not folded into the hash: the formula is
                        // wire format shared with old builds. A source the
                        // remote lacks entirely yields null for both reads and
                        // still pushes, as before.
                        val remoteEntry = remote.optJSONObject(sourceId)
                        if (remoteEntry?.optInt("hash") != state.contentHash() ||
                            remoteEntry?.optBoolean("complete") != state.complete
                        ) {
                            val body = index.exportSourceWithState(sourceId) ?: return@forEach
                            LanClient.pushIndexSource(device, sourceId, body)
                        }
                    }
                }
            } finally {
                indexSyncInFlight = false
            }
        }
    }

    /**
     * The channel row in the kid's order (their chip), else the parent's.
     * The shuffle seed holds for a visit: the rows are rebuilt on every
     * verdict, resume and back press, and a row that reorders under the
     * kid's thumb each time is a bug, not a surprise. It moves on a
     * pull-to-refresh and on a fresh press of the Random chip ("mix again").
     * Cache reads for "latest video" — call off-main.
     *
     * [favourites] are the kid's hearted channels (urls), floated first as
     * the browser floats them. This left them out for a release, so a heart
     * changed the icon and never moved the tile; a caller passes the set it
     * already holds, since the store is a file and goHome sorts on main.
     */
    private fun sortByUsage(channels: List<Source>, favourites: Set<String>) =
        orderChannels(
            channels, effectiveChannelSort(),
            opens = { usage.opens(it) },
            latestUpload = { id -> videoCache.load(id).take(10).mapNotNull { it.publishedAt }.maxOrNull() },
            seed = shuffleSeed,
            // By URL. See orderChannels: an id join here silently loses every
            // @handle entry the moment resolution canonicalizes it.
            addedAt = { url -> firstSeen?.addedAt(url) ?: 0L },
            favourites = favourites
        )

    private fun effectiveChannelSort(): String = kidChannelSort ?: channelOrder

    private var shuffleSeed = kotlin.random.Random.nextLong()
    /** Seeds for the two video lists' Random chip; each moves when its list is reopened or re-mixed. */
    private var homeShuffleSeed = kotlin.random.Random.nextLong()

    /** This sitting's Surprise. New on each open, held across redraws within one. */
    private var surpriseSeed = kotlin.random.Random.nextLong()
    private var channelShuffleSeed = kotlin.random.Random.nextLong()

    /** From the family config; most-watched until the first refresh reads it. */
    private var channelOrder: String = CHANNEL_ORDER_WATCHED
    /** The kid's own picks (KidPrefs), read once at init; null = the parent's default. */
    private var kidChannelSort: String? = null
    private var kidHomeFilter: String? = null
    private var kidChannelFilter: String? = null

    private fun effectiveHomeFilter(): String = kidHomeFilter ?: VIDEO_FILTER_NEW
    private fun effectiveChannelFilter(): String = kidChannelFilter ?: defaultFilterFor(channelLayout)

    /** The Channels tab / home row sort chip. Persisted per kid; a Random press reshuffles. */
    fun setChannelSort(sort: String) {
        if (sort == CHANNEL_ORDER_RANDOM) shuffleSeed = kotlin.random.Random.nextLong()
        kidChannelSort = sort
        viewModelScope.launch {
            withContext(Dispatchers.IO) { kidPrefs?.setChannelSort(sort) }
            _state.value = _state.value.copy(channelSort = sort)
            publishChannels(sources)
        }
    }

    /** The home feed's New / Random / Popular chip. */
    fun setHomeFilter(filter: String) {
        if (filter == VIDEO_FILTER_RANDOM) homeShuffleSeed = kotlin.random.Random.nextLong()
        kidHomeFilter = filter
        viewModelScope.launch {
            withContext(Dispatchers.IO) { kidPrefs?.setHomeFilter(filter) }
            val feed = withContext(Dispatchers.IO) { buildFeed(_state.value.channels) }
            _state.value = _state.value.copy(homeFilter = filter, feed = feed)
        }
    }

    /** A channel page's New / Random / Popular chip — one choice for every channel page. */
    fun setChannelFilter(filter: String) {
        if (filter == VIDEO_FILTER_RANDOM) channelShuffleSeed = kotlin.random.Random.nextLong()
        kidChannelFilter = filter
        viewModelScope.launch {
            withContext(Dispatchers.IO) { kidPrefs?.setChannelFilter(filter) }
            // Deliberately no scrollTo. The sort applies to the list *below*
            // the chips, so the chips must not move out from under the finger
            // that just tapped them. This used to snap to item 0, which was
            // survivable when the header was a line of text and became a jump
            // of most of a screen once the channel page grew its block, its
            // three action cards and two rails — you tapped Random and lost
            // the row you were reading. Opening a channel still starts at the
            // top (openChannel), which is a different question.
            _state.value = _state.value.copy(channelFilter = filter)
            (_state.value.screen as? Screen.ChannelVideos)?.let { publishChannel(it.source) }
        }
    }

    /**
     * Whitelist-scoped search over the local index. Visibility gates match the
     * feeds exactly: the kid's own sources only, parent blocks and the AI
     * screener applied on top — search can never surface what a feed wouldn't.
     */
    fun search(query: String) = viewModelScope.launch {
        val index = channelIndex ?: return@launch
        val q = query.trim()
        if (q.isEmpty()) return@launch
        searchHistory?.let { store ->
            val recent = withContext(Dispatchers.IO) { store.add(q); store.recent() }
            _state.value = _state.value.copy(recentSearches = recent)
        }
        _state.value = _state.value.copy(
            screen = Screen.SearchResults(q), loading = true, videos = emptyList(),
            held = 0, searchScreening = null, error = null
        )
        val visible = withContext(Dispatchers.IO) { standings(sources, emptySet()).tiles }
        val visibleIds = visible.map { it.id }.toSet()
        // Dedup: the same video indexed under two sources is one result.
        val hits = withContext(Dispatchers.IO) {
            index.search(q, visibleIds).map { it.toVideo() }.distinctBy { it.url }
        }
        val terms = io.yosemitekids.app.data.SearchRank.terms(q)
        // What this kid's own history says, gathered once for the whole result
        // set rather than per candidate. Affinity is KidHome.channelAffinity,
        // the browser's own: watched videos per channel, joined by url to the
        // rows this face holds (the visible caches and the hits themselves).
        // It was tile opens here, which the hub cannot know, so one query
        // ranked differently on a tablet and in a browser.
        val signals = withContext(Dispatchers.IO) {
            val watchedNow = history.all()
            io.yosemitekids.app.data.SearchRank.Signals(
                channelAffinity = KidHome.channelAffinity(
                    watchedNow.watchPoints(), visible.flatMap { videoCache.load(it.id) } + hits
                ),
                favourites = watchlistStore.urls(),
                watched = watchedNow.keys
            )
        }
        // The index match (ChannelIndex.search, the browser's rule too) is a
        // bare "every term appears somewhere in the title
        // or the channel name", which is the right filter and a useless order —
        // it returned the family's whole back catalogue in whatever order the
        // sources iterated. A child looking for something she loves had to
        // scroll past seventy strangers to reach it. So the order is scored,
        // and the score is about this kid: what she hearted, what she has
        // watched, and which channels she actually lives in. See SearchRank,
        // which is in :crawl so the hub ranks identically rather than growing
        // a second opinion.
        // A parent's own rules cut here, once; screening is the half a verdict
        // can still clear, so the matches keep what it holds and the screening
        // queue below walks them.
        val f = kidFilter()
        searchMatches = io.yosemitekids.app.data.SearchRank.rank(
            hits.filterNot(f::ruledOut),
            terms, q, signals
        ) { io.yosemitekids.app.data.SearchRank.Key(it.title, it.channelName, it.url) }
        searchWindow = 0
        searchSent = 0
        // Everything already cleared (or screening off) paints immediately —
        // the back catalog's unscreened bulk trickles in behind it.
        rawVideos = withContext(Dispatchers.IO) { searchMatches.filter(f::passes) }
        _state.value = _state.value.copy(loading = false, videos = searchItems())
        screenMoreSearch()
    }

    // ---- live screening of search hits ------------------------------------
    // The crawled index is never pre-screened (that would bill the AI for a
    // whole back catalog nobody may ever search), so search screens on demand:
    // a window of the best matches now, the next window when the kid scrolls.

    /**
     * The kid's search chip. Relevance until they pick otherwise; persisted
     * per kid like the other three chips, and only ever a *display* order —
     * see [searchItems].
     */
    private var searchOrder: String = io.yosemitekids.app.data.SearchOrder.BEST
    private var searchShuffleSeed = kotlin.random.Random.nextLong()

    /**
     * The results as the grid should show them.
     *
     * The order is applied here, at publish, and never to [searchMatches] —
     * that list is relevance-ordered because it is also the *screening* queue,
     * and the AI must keep spending on the best matches first however the kid
     * has the grid arranged. With the default chip this is the identity, so
     * the append-only behaviour verdicts rely on is unchanged.
     */
    private fun searchItems(): List<VideoItem> =
        io.yosemitekids.app.data.SearchOrder.order(
            annotated(includeFinished = true), searchOrder, searchShuffleSeed,
            seconds = { it.video.durationSeconds },
            publishedAt = { it.video.publishedAt }
        )

    /** The search screen's Best match · Newest · Shortest · Mix chip. */
    fun setSearchOrder(order: String) {
        if (order == io.yosemitekids.app.data.SearchOrder.MIX) {
            searchShuffleSeed = kotlin.random.Random.nextLong()
        }
        searchOrder = order
        viewModelScope.launch {
            withContext(Dispatchers.IO) { kidPrefs?.setSearchOrder(order) }
            // No scrollTo, for the reason setChannelFilter gives: the chips
            // sit above the list they reorder and must not move out from
            // under the finger that just tapped one.
            _state.value = _state.value.copy(
                searchOrder = order,
                videos = if (_state.value.screen is Screen.SearchResults) searchItems()
                else _state.value.videos
            )
        }
    }

    /** Relevance-ordered, deduped, unblocked matches for the current query. */
    private var searchMatches: List<Video> = emptyList()
    /** How much of [searchMatches] has been offered to the screener. */
    private var searchWindow = 0
    /** Matches actually sent to the AI this search (the progress bar's total). */
    private var searchSent = 0
    private var searchScreenMoreInFlight = false

    /** Called on search open and again when the kid nears the end of the grid. */
    fun screenMoreSearch() {
        val scr = screener
        if (_state.value.screen !is Screen.SearchResults) return
        if (scr == null || searchScreenMoreInFlight || searchWindow >= searchMatches.size) return
        searchScreenMoreInFlight = true
        viewModelScope.launch {
            try {
                val batch = withContext(Dispatchers.IO) {
                    // Extend the window until it covers the next batch of
                    // unscreened matches; already-verdicted ones pass through free.
                    val out = mutableListOf<Video>()
                    var i = searchWindow
                    while (i < searchMatches.size && out.size < SEARCH_SCREEN_BATCH) {
                        searchMatches[i].takeIf { scr.needsScreening(it) }?.let { out += it }
                        i++
                    }
                    searchWindow = i
                    out
                }
                searchSent += batch.size
                publishSearchScreening()
                if (batch.isNotEmpty()) {
                    scr.screenAsync(viewModelScope, batch) { onSearchVerdicts() }
                }
            } finally {
                searchScreenMoreInFlight = false
            }
        }
    }

    /** A verdict batch landed (ours or a peer's): append what it cleared. */
    private fun onSearchVerdicts() {
        viewModelScope.launch {
            if (_state.value.screen !is Screen.SearchResults) return@launch
            val shown = rawVideos.mapTo(HashSet()) { it.url }
            val f = kidFilter()
            val cleared = withContext(Dispatchers.IO) {
                searchMatches.filter { it.url !in shown && f.passes(it) }
            }
            // Append-only: cleared videos join at the bottom so nothing the
            // kid is already looking at moves.
            if (cleared.isNotEmpty()) rawVideos = rawVideos + cleared
            publishSearchScreening()
        }
    }

    /** Recompute the progress line/bar and held count for the search screen. */
    private suspend fun publishSearchScreening() {
        val scr = screener
        var pending = 0
        var heldNow = 0
        if (scr != null) withContext(Dispatchers.IO) {
            val f = kidFilter()
            searchMatches.take(searchWindow).forEach { v ->
                if (scr.needsScreening(v)) pending++
                else if (f.held(v)) heldNow++
            }
        }
        if (_state.value.screen !is Screen.SearchResults) return
        _state.value = _state.value.copy(
            videos = searchItems(),
            held = heldNow,
            searchScreening = if (pending > 0) SearchScreening(
                total = searchSent,
                done = searchSent - pending,
                beyondWindow = searchMatches.size - searchWindow
            ) else null
        )
    }

    /**
     * Partially-watched, unblocked videos across all sources, most recent
     * first — the rule is [KidHome.keepWatching], shared with the browser.
     *
     * The rows are filtered before the rule sees them, by the one filter
     * every shelf runs (KidFilter); the rule itself is only about progress.
     * Cache reads — call off-main.
     */
    private fun keepWatchingRow(): List<VideoItem> {
        val f = kidFilter()
        return KidHome.keepWatching(
            known = sources.flatMap { videoCache.load(it.id) }.filter(f::passes),
            point = { url -> history.progress(url)?.watchPoint() }
        ) { video, fraction -> VideoItem(video, fraction) }
    }

    /**
     * The TV home's "Watched lately" row: the last dozen videos this kid played,
     * newest first, joined to the caches (the phone reaches the same list via
     * the History chip). Cache reads — call off-main.
     */
    private fun historyRow(): List<VideoItem> {
        val f = kidFilter()
        return historyItems(history.all(), sources.flatMap { videoCache.load(it.id) }, HISTORY_ROW_MAX)
            .filter { f.passes(it.video) }
    }

    /** A source gets a NEW badge when its newest cached video postdates the kid's last visit. */
    private fun computeNewBadges(): Set<String> =
        sources.mapNotNull { source ->
            val latest = videoCache.load(source.id).firstOrNull()?.url ?: return@mapNotNull null
            val seen = usage.lastSeenLatest(source.id) ?: return@mapNotNull null
            source.id.takeIf { latest != seen }
        }.toSet()

    /**
     * Where this kid's channels stand, by the one rule both faces use
     * ([KidHome.standing]), and what each place on the page draws from it.
     *
     * [tiles] are the doors — the rail, the Channels tab, the pins, the feed
     * and search all start from them: every channel with a row this kid may
     * see, every fetched-but-empty one, and every channel not fetched yet (a
     * cold channel must appear on first launch). A channel whose every cached
     * row is ruled out leaves, and so does one whose whole feed waits on
     * screening: an all-held tile opens onto an empty grid, which reads as
     * broken. They come back as approvals land. [tally] says how many there
     * are once nothing is still settling; [waitingIds] are the tiles not
     * fetched yet, which the rail and the Channels tab fold into "N more
     * loading…" rather than draw as tiles that would then move.
     */
    private class Standings(
        val tiles: List<Source>,
        val tally: KidHome.ChannelTally,
        val waitingIds: Set<String>,
        /** Channel source id -> the name YouTube gives it, read off its cached rows. */
        val youTubeNames: Map<String, String> = emptyMap()
    )

    /** Cache reads for every channel — call off-main. */
    private fun standings(channels: List<Source>, favourites: Set<String>): Standings {
        val f = kidFilter()
        val distinct = channels.distinctBy { it.id }
        val youTubeNames = HashMap<String, String>()
        val by = distinct.associate { source ->
            val rows = videoCache.load(source.id)
            // A card names its channel as YouTube does; the tile, as the parent
            // labelled it. Only a channel's rows speak for it: a playlist's
            // videos come from anyone.
            if (source.kind == SourceKind.CHANNEL) {
                rows.firstOrNull()?.channelName?.takeIf { it.isNotBlank() }?.let { youTubeNames[source.id] = it }
            }
            // One verdict per row, stopping at the first that passes: one
            // passing row is all SHOWN needs, and a fifty-channel cache is
            // twenty-five thousand rows.
            var passing = 0
            var held = 0
            for (v in rows) {
                when (f.refusal(v)) {
                    null -> { passing++; break }
                    KidFilter.Refusal.NOT_SCREENED -> held++
                    else -> Unit
                }
            }
            source.id to KidHome.standing(
                fetched = rows.isNotEmpty() || videoCache.ageMillis(source.id) != Long.MAX_VALUE,
                total = rows.size,
                passing = passing,
                held = held
            )
        }
        val tiles = sortByUsage(distinct.filter { by.getValue(it.id).reachable }, favourites)
        return Standings(
            tiles = tiles,
            tally = KidHome.tally(distinct) { by.getValue(it.id) },
            waitingIds = tiles.filter { by.getValue(it.id) != KidHome.Standing.SHOWN }.mapTo(HashSet()) { it.id },
            youTubeNames = youTubeNames
        )
    }

    /**
     * The parent's pinned hero for this kid, as the URLs of the whitelist
     * entries it names — read from the config (`Whitelist.pinsFor`, resolved
     * the way `limitsFor` is) on every whitelist load. URLs rather than ids
     * because resolution canonicalizes `@handle` and `user/` ids to UC… form,
     * and this file already joins entries to tiles by URL for exactly that
     * reason.
     *
     * Empty until a parent pins a card, on the phone's pin editor or in the
     * console. A derived stand-in — the kid's first two sources — stood here before and
     * went the day the field arrived: a hero that is not the parent's is a
     * hero that vanishes the moment they pin their first card.
     */
    private var pinnedUrls: List<String> = emptyList()

    /**
     * The hero's cards.
     *
     * Which sources may appear is entirely [resolvePins]' fail-closed join
     * against [visible] — the list the home already draws, which has been
     * through the per-kid `visibleTo` filter *and* [standings]. Resolving
     * a pin any other way would let a channel restricted to an older sibling,
     * or one whose whole feed is held for review, become the largest thing on
     * a five-year-old's home screen. Cache reads — call off-main.
     */
    private fun pinnedRow(visible: List<Source>): List<PinnedItem<Source>> {
        val f = kidFilter()
        return resolvePins(
            // Translated through `visible` itself, so an entry this kid may
            // not see yields no id and the join stays fail-closed.
            pinned = visible.associateBy { it.url }.let { byUrl -> pinnedUrls.mapNotNull { byUrl[it]?.id } },
            visible = visible,
            newCount = { newVideoCount(it.id) },
            videoCount = { source -> videoCache.load(source.id).count(f::passes) }
        )
    }

    /**
     * What each channel's row on the Channels tab says beyond its name.
     *
     * The row's video comes out of the same visibility filter every other
     * shelf uses — a video the parent blocked, or one screening is still
     * holding, must not become the picture on a row's play button, which is
     * the biggest "press me" on that row — and it is the one a ▶ on a channel
     * plays on every face ([newestToPlayIn]). Cache reads — call off-main.
     */
    private fun channelPreviews(visible: List<Source>): Map<String, ChannelPreview> {
        val f = kidFilter()
        return visible.associate { source ->
            val newest = newestToPlayIn(source, f)
            source.id to ChannelPreview(
                newCount = newVideoCount(source.id),
                latest = newest?.let { VideoItem(it, history.progress(it.url)?.fraction) }
            )
        }
    }

    /**
     * The video a ▶ on [source] plays: its newest this kid has not finished,
     * else its newest (KidHome.newestToPlay, the browser's own rule), from its
     * cache through [f]. Cache and history reads — call off-main.
     */
    private fun newestToPlayIn(source: Source, f: KidFilter): io.yosemitekids.app.data.Video? =
        KidHome.newestToPlay(
            videoCache.load(source.id).filter(f::passes),
            { it.publishedAt },
            { history.progress(it.url)?.isFinished == true }
        )

    /**
     * How many videos have landed on a source since this kid last looked. The
     * NEW badge is the yes/no form of the same question; the hero says the
     * number, placed by [newSinceSeen]. Zero when the kid has never opened it
     * — "everything is new" is not a useful thing to shout on a first launch.
     */
    private fun newVideoCount(sourceId: String): Int =
        newSinceSeen(videoCache.load(sourceId), usage.lastSeenLatest(sourceId), usage.lastSeenAt(sourceId))

    /**
     * The chrome's screen-time readout: every rule that could stop playback at
     * normal drain, and what (if anything) blocks a play press right now.
     *
     * The AUTHORITATIVE read, and deliberately infrequent — a home publish,
     * coming back from the player, the five-minute sweep. `remainingAll` runs
     * `rolloverIfNewDay()`, which writes; the once-a-second number the kid
     * actually watches is interpolated from this in `TimeLeft.kt` and never
     * re-read. Prefs reads and a possible write — call off-main.
     *
     * Always 100%: this is the day's figure that rides every screen. The
     * player computes its own at the playing source's drain rate, which is a
     * different number on purpose.
     */
    private fun screenTime(): ScreenTimeRead {
        // One snapshot for the two day figures rather than two more reads.
        // Every one of these methods rolls the day over and writes when it
        // does, so five calls in one expression was up to five passes over
        // the same prefs to answer one question.
        val today = sessionGuard.snapshot()
        return ScreenTimeRead(
            remaining = sessionGuard.remainingAll(100),
            kidState = sessionGuard.kidState(100),
            windows = sessionGuard.windows(),
            watchedTodayMin = today.watchedTodayMin,
            budgetTodayMin = today.budgetTodayMin
        )
    }

    /** The wake-up a resting page set for itself; one at a time, replaced by every new read. */
    private var restWake: kotlinx.coroutines.Job? = null

    /**
     * A page resting on a break or a window that knows when it lifts wakes
     * itself a second after it does: the banner goes, the cards light up,
     * the pill comes back, with no tap. Without it a break that ended at
     * 4:15 went on being drawn until the next five-minute sweep, so the page
     * said "you can watch again at 4:15" at 4:19. Re-armed by every
     * authoritative read, and by the wake itself, so a chain of windows wakes
     * once per link.
     */
    private fun armRestWake(s: KidState) {
        restWake?.cancel()
        val until = s.untilMillis
        if (!s.resting || until == null) return
        restWake = viewModelScope.launch {
            kotlinx.coroutines.delay((until - System.currentTimeMillis()).coerceAtLeast(0L) + 1_000L)
            val t = withContext(Dispatchers.IO) { screenTime() }
            _state.value = _state.value.withScreenTime(t)
            armRestWake(t.kidState)
        }
    }

    /** Update home-screen tiles without ever disturbing the screen the kid is on. */
    /** Playlist rows whose first page this session already asked YouTube for, so a row never fetches twice. */
    private val requestedPlaylistRows = HashSet<String>()

    /**
     * The rows a parent added to this home (HomeRowKind), from what this
     * device already holds: a channel row is that channel's cached newest, a
     * playlist row the playlist's cached first page - the same cache a
     * playlist page fills - fetched once in the background when it is empty,
     * after which the next publish draws it. Trimmed like every shelf: the
     * kid's rules, finished videos out, a shelf's worth at most.
     *
     * Fails closed, like the hub's answer to the browser: a row resolves
     * through HomeRows.rowSource over the entries behind this kid's tiles,
     * and one it cannot place is neither drawn nor fetched. A playlist is
     * fetched only once one of this kid's channels is known to own it - by
     * the parent's pick on that channel, or by the channel's listing on this
     * device, which its page saves on a visit.
     */
    private fun customRows(channels: List<Source>): Pair<Map<String, List<VideoItem>>, Map<String, String>> {
        val rows = LinkedHashMap<String, List<VideoItem>>()
        val titles = LinkedHashMap<String, String>()
        val f = kidFilter()
        // Entry to tile by URL, never id: resolution canonicalizes an @handle
        // entry's id to its UC... form, which is how a channel row named by its
        // entry id never drew here. Only entries this kid may see, and only
        // those with a tile: what the row may draw on is what the home draws.
        val byUrl = channels.associateBy { it.url }
        val visible = tileList?.sources.orEmpty().filter { it.visibleTo(activeProfileId) && it.url in byUrl }
        // A channel's playlist listing, read at most once per publish: the
        // join asks for it, and the title is in it.
        val listings = HashMap<String, List<PlaylistRef>>()
        fun listing(tile: Source) = listings.getOrPut(tile.id) { playlistsCache?.load(tile.id).orEmpty() }
        // Built only if a channel's playlist row is on this home.
        val reach by lazy { playlistReach() }
        for (section in _state.value.homeSections) {
            if (!section.enabled || !HomeRowKind.isCustom(section.id)) continue
            val hit = HomeRows.rowSource(section.id, visible) { e ->
                listing(byUrl.getValue(e.url)).map { it.id }
            } ?: continue
            val owner = byUrl[hit.entry.url] ?: continue
            val playlistId = hit.playlistId
            val title: String
            val videos: List<Video>
            if (playlistId == null) {
                // The channel, or a playlist the parent added as a source -
                // one of theirs, so every row of it is already on their
                // sources and stays.
                title = owner.name
                videos = videoCache.load(owner.id)
            } else {
                title = listing(owner).firstOrNull { it.id == playlistId }?.name ?: owner.name
                val cached = videoCache.load(playlistId)
                if (cached.isEmpty() && requestedPlaylistRows.add(playlistId)) fetchPlaylistRow(playlistId, title, owner)
                // A channel's playlist made a home row is cut to this kid's
                // reach, as its page is (KidReach.keeps).
                videos = cached.filter(reach::keeps)
            }
            val items = videos.asSequence()
                .filter(f::passes)
                .map { VideoItem(it, history.progress(it.url)?.fraction) }
                .filter { !it.isFinished() }
                .take(CUSTOM_ROW_MAX)
                .toList()
            if (items.isEmpty()) continue
            rows[section.id] = items
            titles[section.id] = title
        }
        return rows to titles
    }

    /**
     * One page of a playlist a parent made a home row of, into the cache a
     * playlist page would fill; then a republish draws it. Only ever for a
     * playlist [owner] - one of this kid's channels - owns (customRows), and
     * built as playlistSource builds that channel's playlist for its page.
     */
    private fun fetchPlaylistRow(playlistId: String, name: String, owner: Source) {
        viewModelScope.launch {
            val source = Source(
                playlistId, "https://www.youtube.com/playlist?list=$playlistId", name, null, SourceKind.PLAYLIST,
                timeMultiplierPercent = owner.timeMultiplierPercent
            )
            val page = runCatching { yt.uploadsPage(source, background = true) }
                .onFailure { Diag.w("home row for playlist $playlistId failed", it) }
                .getOrNull()
            if (page == null || page.videos.isEmpty()) return@launch
            withContext(Dispatchers.IO) { videoCache.mergePage1(playlistId, page) }
            publishChannels(sources)
        }
    }

    private suspend fun publishChannels(channels: List<Source>) {
        // Nothing is published before this kid's config has been read: the
        // tiles are still empty then, and an empty publish would draw "no
        // channels" for a moment where the skeleton belongs. refresh() sets
        // tileList the moment the read lands, then publishes.
        if (tileList == null) return
        // distinctBy: two whitelist entries (URL form + UC id) can canonicalize
        // to the same channel — duplicate grid keys crash Compose.
        val distinct = channels.distinctBy { it.id }
        // Tiles/rows/badges all re-read every source's cache file — a whole
        // whitelist of disk reads, so computed off-main, applied in one write.
        // The hearts are read first: they order the tiles as well as drawing them.
        val favouriteChannels = withContext(Dispatchers.IO) { channelFavStore?.urls().orEmpty() }
        val (standing, keepWatching, badges) = withContext(Dispatchers.IO) {
            Triple(standings(distinct, favouriteChannels), keepWatchingRow(), computeNewBadges())
        }
        val tiles = standing.tiles
        val time = withContext(Dispatchers.IO) { screenTime() }
        val (feed, recent) = withContext(Dispatchers.IO) { buildFeed(tiles) to historyRow() }
        val suggested = withContext(Dispatchers.IO) { suggestionsRow(tiles) }
        // Pins resolve against `tiles`, never against `sources` or the
        // whitelist: `tiles` is what this kid may actually see.
        val pins = withContext(Dispatchers.IO) { pinnedRow(tiles) }
        // What each pinned card's circle plays (TV: what OK plays).
        val pinnedNewest = withContext(Dispatchers.IO) {
            val f = kidFilter()
            pins.mapNotNull { p ->
                newestToPlayIn(p.source, f)?.let { v -> p.source.id to VideoItem(v, history.progress(v.url)?.fraction) }
            }.toMap()
        }
        val previews = withContext(Dispatchers.IO) { channelPreviews(tiles) }
        val custom = withContext(Dispatchers.IO) { customRows(tiles) }
        val onHome = _state.value.screen == Screen.Home
        armRestWake(time.kidState)
        _state.value = _state.value.withScreenTime(time).copy(
            channels = tiles,
            favouriteChannels = favouriteChannels,
            customRows = custom.first,
            customRowTitles = custom.second,
            pinned = pins,
            pinnedNewest = pinnedNewest,
            channelTally = standing.tally,
            waitingIds = standing.waitingIds,
            channelPreviews = previews,
            keepWatching = keepWatching,
            newBadges = badges,
            feed = feed,
            recentHistory = recent,
            suggested = suggested,
            channelAvatars = channelAvatars(distinct, standing.youTubeNames),
            allHeld = distinct.isNotEmpty() && tiles.isEmpty(),
            loading = if (onHome) false else _state.value.loading
        )
    }

    /**
     * The home feed: each channel's newest cached videos, interleaved so the
     * top of the page is one from every channel (most-watched first) rather
     * than one channel's whole page. Finished videos drop out; half-watched
     * ones keep their bar. Cache-only on purpose — the background warm keeps
     * the caches fresh, and a feed that waits on the network is a spinner.
     */
    private fun buildFeed(channels: List<Source>): List<VideoItem> {
        val f = kidFilter()
        val perChannel = channels.map { source ->
            videoCache.load(source.id).filter(f::passes).take(FEED_PER_CHANNEL)
        }
        val mixed = interleave(perChannel, FEED_MAX) { it.url }.mapNotNull { video ->
            val p = history.progress(video.url)
            if (p?.isFinished == true) null else VideoItem(video, p?.fraction)
        }
        // mixed = true: this list is one page from each channel, interleaved,
        // so it has no arrival order worth keeping and "New" has to mean the
        // newest upload rather than the newest of whichever channel is first.
        return filterVideos(mixed, effectiveHomeFilter(), homeShuffleSeed, mixed = true)
    }

    /**
     * The You tab's rows: every shelf the kid has built, first few videos
     * each, empty shelves left out. File reads throughout — off-main.
     */
    private fun youShelves(): List<YouShelf> {
        val f = kidFilter()
        fun annotate(videos: List<Video>): List<VideoItem> = videos
            .filter(f::passes)
            .map { VideoItem(it, history.progress(it.url)?.fraction) }
        val known = sources.flatMap { videoCache.load(it.id) } + watchlistStore.load() + watchLaterStore.load()
        val historyRow = historyItems(history.all(), known, YOU_PAGE_MAX)
            .filter { f.passes(it.video) }
        // The four shelves, their words, their glyphs and their ORDER come
        // from KidSurface - the manifest whose whole KDoc is that a shelf
        // cannot be described differently on two faces. The hub has always
        // built this list from it; this file spelled the same four out by
        // hand, which is how a shelf renamed in :core would have kept its old
        // name here and only here. Guard 62 now requires :app to call it.
        fun itemsFor(id: String): List<VideoItem> = when (id) {
            "favorites" -> annotate(watchlistStore.load()).take(YOU_PAGE_MAX)
            "watch-later" -> annotate(watchLaterStore.load()).take(YOU_PAGE_MAX)
            "up-next" -> annotate(queueStore.load()).take(YOU_PAGE_MAX)
            "history" -> historyRow
            else -> emptyList()
        }
        fun screenFor(name: String): Screen = when (name) {
            "Watchlist" -> Screen.Watchlist
            "WatchLater" -> Screen.WatchLater
            "Queue" -> Screen.Queue
            else -> Screen.History
        }
        return KidSurface.YOU_SHELVES.map { id ->
            val surface = KidSurface.surface(id)
            YouShelf(screenFor(surface.screen), surface.icon, surface.title, itemsFor(id))
        } + listOf(
            // Downloads is the one shelf with no surface, and its reason is
            // written down rather than left to be inferred: KidSurface's
            // NOT_A_SURFACE says a cached video keeps playing after a parent
            // blocks it, so a browser must never have this shelf - which
            // makes it an app-only row by decision, not by omission.
            //
            // Approved by the parent one by one, so no re-screening.
            // Whatever is still arriving leads the row, because that is what
            // the kid is waiting on; the design draws it with its own
            // percentage over the poster rather than hiding it until it lands.
            YouShelf(
                Screen.Downloads, "download", "Downloads",
                (downloadsInFlight() + visibleDownloads())
                    .map { VideoItem(it, history.progress(it.url)?.fraction) }.take(YOU_PAGE_MAX)
            )
        // The four shelves are always there, empty or not — the page has one
        // shape, and an empty row says what would fill it. Downloads only
        // once anything has been downloaded (phones; a TV never has any).
        ).filter { it.screen != Screen.Downloads || it.items.isNotEmpty() }
    }

    /** The You tab. */
    fun openYou() {
        playlistParent = null
        rawVideos = emptyList()
        feedHandle = null
        uploadsNextPage = null
        _state.value = _state.value.copy(
            screen = Screen.You, loading = false, error = null, videos = emptyList(), held = 0,
            channelWatched = emptyList(), watchedTileAt = null, scrollTo = null
        )
        reloadYou()
    }

    private fun reloadYou() {
        viewModelScope.launch {
            // The blocked-window pills and the "40 of 60 minutes used" label
            // are the same read the pill is anchored to, so the card and the
            // chrome above it can never describe two different moments.
            val (shelves, time) = withContext(Dispatchers.IO) {
                pruneFinishedSavedLists()
                pruneFinishedQueue()
                youShelves() to screenTime()
            }
            val sizes = withContext(Dispatchers.IO) { downloadSizes() }
            if (_state.value.screen == Screen.You) {
                armRestWake(time.kidState)
                _state.value = _state.value.withScreenTime(time)
                    .copy(youShelves = shelves, downloadSizes = sizes)
            }
        }
    }

    /** The kid's page shows the network state; a callback keeps it honest. */
    fun setOffline(offline: Boolean) {
        if (_state.value.offline != offline) _state.value = _state.value.copy(offline = offline)
    }

    /** The grid of every channel — "Show all" behind the home row. */
    fun openChannels() {
        _state.value = _state.value.copy(
            screen = Screen.Channels, videos = emptyList(), held = 0, loading = false, error = null
        )
    }

    /** The search page (field, mic, recent searches) with no query yet. */
    fun openSearch() {
        _state.value = _state.value.copy(
            screen = Screen.Search, videos = emptyList(), held = 0, loading = false,
            error = null, searchScreening = null
        )
    }

    fun clearRecentSearches() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { searchHistory?.clear() }
            _state.value = _state.value.copy(recentSearches = emptyList())
        }
    }

    /** The × on one recent-search chip. See [SearchHistoryStore.remove]. */
    fun removeRecentSearch(query: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { searchHistory?.remove(query) }
            _state.value = _state.value.copy(
                recentSearches = _state.value.recentSearches.filterNot { it.equals(query, ignoreCase = true) }
            )
        }
    }

    /**
     * The player's channel avatar was tapped: open that channel's grid. Matched
     * by name — the player only ever knows the uploader's name.
     */
    fun openChannelByName(name: String) {
        val source = sources.firstOrNull { it.name == name }
            ?: _state.value.channels.firstOrNull { it.name == name }
        android.util.Log.i("YosemiteKids",
            "open channel by name \"$name\" -> ${source?.id ?: "no match among ${sources.map { it.name }}"}"
        )
        openChannel(source ?: return)
    }

    /**
     * Devices a video can be sent to from this phone's hold menu: the paired
     * list, on a parent device only. A kid's phone administers nothing, and
     * a TV's list is empty anyway.
     */
    fun castTargets(): List<PairedDevice> =
        if (pairingStore?.role() == PairingStore.Role.KID) emptyList()
        else pairingStore?.paired().orEmpty()

    /** "Play on <device>": ask it, and say what happened in the pill. */
    fun castTo(item: VideoItem, device: PairedDevice) {
        val percent = _state.value.channels
            .firstOrNull { it.name == item.video.channelName }?.timeMultiplierPercent ?: 100
        viewModelScope.launch {
            val ok = LanClient.play(
                device,
                RemotePlayerControl.PlayRequest(
                    url = item.video.url,
                    title = item.video.title,
                    channel = item.video.channelName,
                    thumb = item.video.thumbnailUrl,
                    timePercent = percent
                )
            )
            showNotice(
                if (ok) "Playing on ${device.name} 📺"
                else "${device.name} didn't take it — is it on, and is this video allowed there?"
            )
        }
    }

    /**
     * Re-run whatever the current screen loads — the friendly error card's
     * "Try again". Each screen's opener already resets its own state.
     */
    fun retryCurrent() {
        when (val s = _state.value.screen) {
            Screen.Home -> refresh(userInitiated = true)
            Screen.Channels -> openChannels()
            Screen.You -> openYou()
            is Screen.Playlists -> openChannel(s.source)
            Screen.Search -> openSearch()
            Screen.History -> openHistory()
            is Screen.ChannelVideos -> openChannel(s.source)
            is Screen.WatchedVideos -> { goHome(); openChannel(s.source) }
            Screen.Surprise -> surpriseMe()
            Screen.Watchlist -> openWatchlist()
            Screen.WatchLater -> openWatchLater()
            Screen.Downloads -> openDownloads()
            Screen.Queue -> openQueue()
            is Screen.SearchResults -> search(s.query)
        }
    }

    private var refreshInFlight = false

    /**
     * Every entry's tile, by URL: the cached one under the entry's own fields,
     * replaced as resolutions land. Main-thread only, like everything that
     * reads it, so it needs no lock.
     */
    private var tileByUrl: Map<String, Source> = emptyMap()

    /**
     * When [warmPass] last asked for each bare tile, by URL. Nothing else
     * records a tile attempt, so a source that never resolves with a picture
     * - a terminated channel, a playlist YouTube serves with no thumbnail -
     * was asked for again on every refresh, every five minutes while Home is
     * up, inside the window that keeps every page quiet. In memory on
     * purpose: a new process costs such a source one more fetch, and a stamp
     * on disk would outlive the source_cache it guards. Main-thread only,
     * like [tileByUrl].
     */
    private val tileTriedAt = HashMap<String, Long>()

    /**
     * The whitelist those tiles belong to — the latest refresh's. A walk can
     * outlive the refresh that started it, and settling the list it started
     * with would bring back a channel a parent has since removed.
     */
    private var tileList: Whitelist? = null

    /**
     * A [warmPass] is running in this ViewModel. A refresh that lands meanwhile
     * — ON_START racing init, a config push — would only resolve the same
     * tiles again and find the walk lane taken.
     */
    private var warmPassRunning = false

    /**
     * [userInitiated] drives the pull-to-refresh spinner; background refreshes stay
     * silent. The spinner completes as soon as the whitelist file is re-read and
     * the tiles painted from `source_cache`. YouTube is asked only afterwards, and
     * only for what needs it: tiles with no name or picture, then page 1 of the
     * stalest channels — both paced ([warmPass]).
     */
    fun refresh(userInitiated: Boolean = false) = viewModelScope.launch {
        if (refreshInFlight) {
            // Attach the pull spinner to the refresh that's already running.
            if (userInitiated) _state.value = _state.value.copy(refreshing = true)
            return@launch
        }
        refreshInFlight = true
        if (userInitiated) {
            _state.value = _state.value.copy(refreshing = true)
            // A pull is "mix again" for the Random chips.
            shuffleSeed = kotlin.random.Random.nextLong()
            homeShuffleSeed = kotlin.random.Random.nextLong()
        }

        // No paint before the config is read. The last run's tiles are every
        // family channel, a sibling's restricted ones included, and painting
        // them first showed those for a moment, then the kid's own subset,
        // then the pins - a home that composed in stages and a channel count
        // that moved. The read is a local file; until it lands the home draws
        // its own skeleton under its real header. The cached tiles are still
        // what the entries are matched to below.
        val cached = withContext(Dispatchers.IO) { sourceCache.load() }
        if (_state.value.channels.isEmpty() && _state.value.screen == Screen.Home) {
            _state.value = _state.value.copy(loading = true)
        }
        runCatching { whitelist.load() }
            .onSuccess { list ->
                // One filter for every shelf on this home (KidFilter, guard
                // 46): the family's and this kid's own blocks, and the
                // minimum length this device resolves for them. kidFilter()
                // lays the screener's live rules over it at each use.
                rowRules = KidFilter.of(
                    list, activeProfileId, sessionGuard.rulesFor(list, activeProfileId), screener?.store
                )
                screener?.config = list.ai
                screener?.profiles = list.profiles
                screener?.activeProfileId = activeProfileId
                screener?.allowedOverrides = list.allowedIdsFor(activeProfileId)
                channelLayout = list.channelLayout
                channelOrder = list.channelOrder
                suggestSimilar = list.suggestSimilar
                playlistPicks = list.sources.filter { it.playlistIds.isNotEmpty() }
                    .associate { it.url to it.playlistIds }
                pinnedUrls = list.pinsFor(activeProfileId).mapNotNull { p ->
                    list.sources.firstOrNull { it.id == p.sourceId }?.url
                }
                _state.value = _state.value.copy(
                    channelSort = effectiveChannelSort(),
                    homeFilter = effectiveHomeFilter(),
                    channelFilter = effectiveChannelFilter(),
                    pageSize = list.pageSize,
                    showVideoAge = list.showVideoAge,
                    // The parent's arrangement of this kid's home, or the
                    // default layout: the same list the browser draws from
                    // (HubKidHome.sectionsJson), reconciled by :core.
                    homeSections = list.homeRowsFor(activeProfileId),
                    // Whether the skeleton keeps a hero's place: only when a
                    // parent pinned something, so a home with no hero does
                    // not grow one and lose it.
                    heroExpected = pinnedUrls.isNotEmpty()
                )
                // Every kid's enforcer mirror, through its one writer (guard
                // 81): a rule saved on this device arrives by no merge, so this
                // is what tells the player. Not from `list` — a merge can commit
                // between that read and this line, and the writer reads fresh.
                // The rule that the family's limits never land in the first
                // kid's unsuffixed store lives in SessionGuard.everyKid, so it
                // holds here on the picker too.
                withContext(Dispatchers.IO) { sessionGuard.mirrorEveryKid() }
                // Fast publish: entries over their cached tiles (keyed by URL,
                // which survives id canonicalization), each wearing what its
                // entry owns — the drain rate above all (ContentWarm.tileFor).
                // Adds/removes land right here, and this is the tile until
                // something resolves it: a refresh no longer asks YouTube for
                // every channel's name and picture.
                val cachedByUrl = cached.associateBy { it.url }
                tileList = list
                tileByUrl = list.sources.associate { e -> e.url to ContentWarm.tileFor(e, cachedByUrl[e.url]) }
                settleTiles()
                publishChannels(sources)
                // hiddenTiles just settled — re-derive the offline badges.
                refreshDownloadState()
                _state.value = _state.value.copy(refreshing = false) // pull completes here
                refreshInFlight = false

                // Screening from the cache, every refresh, at no cost to
                // YouTube. The walk below reaches twelve channels at most, and
                // a rules or profile change makes every verdict stale
                // (fail-closed): fed only by the walk, most of the home would
                // stay hidden until each channel's turn came round.
                val head = withContext(Dispatchers.IO) {
                    sources.flatMap { videoCache.load(it.id).take(SCREEN_HEAD) }
                }
                kickScreening(head)

                // A source this device has never seen jumps every queue. The
                // reported "several minutes" was not a missing shelf: a new
                // entry is APPENDED to the whitelist, so it was resolved last
                // and warmed last, behind every channel the family already
                // had, one at a time in the background lane. Whichever device
                // the parent added it on is the device a child is standing in
                // front of, so it fetches here, first, in the interactive
                // lane — a walk's worth at most. The rest of a bulk add get
                // their tiles from the pass below and their pages from the
                // walks after it.
                val newcomers = withContext(Dispatchers.IO) {
                    firstSeen?.sync(list.sources.map { it.url }).orEmpty()
                }
                val first = list.sources.filter { it.url in newcomers }.take(WarmPace.PER_RUN)
                if (first.isNotEmpty()) {
                    launch { warmNew(first) }
                }

                // Bare tiles, then one paced walk of page 1.
                launch {
                    try {
                        warmPass(
                            firstRun = cached.isEmpty(),
                            userAsked = userInitiated,
                            skip = first.mapTo(HashSet()) { it.url }
                        )
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Diag.w("warm pass failed", e)
                    }
                }
            }
            .onFailure { e ->
                Diag.w("whitelist refresh failed", e)
                _state.value = _state.value.copy(refreshing = false)
                refreshInFlight = false
                // Keep showing the tiles already drawn; with none, say so
                // rather than leave the skeleton breathing for ever.
                if (_state.value.channels.isEmpty() && _state.value.screen == Screen.Home) {
                    _state.value = _state.value.copy(loading = false, error = e.message)
                }
            }
    }

    /**
     * Sets what the tiles decide: the tiles hidden from this kid, the channel
     * notes, and the visible subset that is published. The full entry list
     * resolves and caches (tile art is shared by every kid); only the active
     * kid's subset is published. Matched by URL, never id: resolution
     * canonicalizes user/, c/ and @handle ids to UC… form, so an id join
     * silently drops every non-UC entry once its real identity comes back.
     */
    private fun applyTiles(list: Whitelist, all: List<Source>, notes: Map<String, String>) {
        // The tiles of entries this kid can't see, by URL like the visible
        // ones: their rows are what place a sibling's downloads.
        hiddenTiles = KidReach.siblingTiles(list, activeProfileId, all)
        // Channel notes ride the same resolution as the tiles: verdict-time
        // lookups only have a video's uploader name, so the map re-derives
        // whenever the tiles settle (DeepCheck.notesByChannelName).
        screener?.channelNotes = notes
        sources = KidReach.tilesFor(list, activeProfileId, all)
    }

    /**
     * A resolution landed. It wears the current entry's fields (a parent may
     * have changed the drain rate while the walk ran), and one that came back
     * with no picture never replaces a tile that had one.
     */
    private fun rememberTile(resolved: Source) {
        val entry = tileList?.sources?.firstOrNull { it.url == resolved.url }
        val tile = if (entry != null) ContentWarm.tileFor(entry, resolved) else resolved
        val old = tileByUrl[tile.url]
        if (tile.avatarUrl == null && old?.avatarUrl != null) return
        tileByUrl = tileByUrl + (tile.url to tile)
    }

    /**
     * The tiles as they stand, applied and saved for the next launch's first
     * paint. distinctBy: entries in different forms may canonicalize to one
     * channel, and duplicate grid keys crash Compose.
     */
    private suspend fun settleTiles() {
        val list = tileList ?: return
        val all = list.sources.mapNotNull { tileByUrl[it.url] }.distinctBy { it.id }
        // Keyed by the uploader names on this phone's rows: cache reads.
        val notes = withContext(Dispatchers.IO) {
            io.yosemitekids.app.data.DeepCheck.notesByChannelName(
                list.sources, all, io.yosemitekids.app.data.DeepCheck.uploadersOn(videoCache, channelIndex)
            )
        }
        applyTiles(list, all, notes)
        withContext(Dispatchers.IO) { sourceCache.save(all) }
    }

    /**
     * Everything a walk does, for the channels this device has just met,
     * immediately.
     *
     * The interactive lane on purpose: this is not maintenance, it is the
     * answer to a child standing there asking where their channel is. It
     * resolves the entry (which also settles the real name and artwork),
     * merges page one into the video cache so the home feed and the channel
     * page have something, screens it, and harvests the same page into the
     * search index — the three things that were each several minutes away.
     * At most [WarmPace.PER_RUN] of them, [WarmPace.DELAY_MS] apart: the first
     * goes at once, and a bulk add of fifty is not a hundred fetches back to
     * back.
     *
     * What it deliberately does NOT do is crawl the back catalogue. That is
     * still [IndexCrawlWorker]'s, still master-only, and still minutes of
     * requests; search finds the newcomer's newest page here and the rest as
     * the crawl reaches it.
     */
    private suspend fun warmNew(entries: List<WhitelistEntry>) {
        WarmPace.walk(
            entries,
            onGone = { e, why -> android.util.Log.i("YosemiteKids", "new source ${e.id}: $why") },
            onFailure = { e, t -> Diag.w("new source ${e.id} failed", t) }
        ) { entry ->
            val resolved = yt.source(entry)
            rememberTile(resolved)
            settleTiles()
            // The real name and picture first; the videos follow.
            publishChannels(sources)
            val page = yt.uploadsPage(resolved)
            val videos = page.videos
            if (videos.isEmpty()) {
                withContext(Dispatchers.IO) { videoCache.touch(resolved.id) }
            } else {
                withContext(Dispatchers.IO) { videoCache.mergePage1(resolved.id, page) }
                prefetchThumbs(videos.mapNotNull { it.thumbnailUrl })
                kickScreening(videos)
                crawler?.harvestPage1(resolved, videos)
            }
            android.util.Log.i(
                "YosemiteKids", "new source ${resolved.id} warmed with ${videos.size} video(s)"
            )
            // Republish per source rather than once at the end: two channels
            // added together should appear one after the other, not together
            // after both have been fetched.
            publishChannels(sources)
        }
    }

    /**
     * What a refresh asks YouTube for, after it has painted.
     *
     * First the tiles with nothing to show — no row, or no picture — resolved
     * one at a time, [WarmPace.DELAY_MS] apart: one fetch per channel per
     * device once it resolves with a picture, and never waiting on the cap,
     * because a bare tile is the worst thing a home can show. A source that
     * never gets one (gone, failing, a playlist with no thumbnail) is asked
     * again only after [WarmPace.FRESH_MS] ([tileTriedAt]), not on every
     * refresh. The background lane unless this device has no tiles at all,
     * when they are all a child can see.
     *
     * Then one walk of page 1 ([warmCaches]), under [ContentWarm.walking] so
     * only one walk runs per device whichever kid's home or worker started
     * it. The lock is taken around the walk alone: a tile pass waiting behind
     * the worker's minute-long walk would leave a fresh install's tiles bare
     * until the next refresh.
     */
    private suspend fun warmPass(firstRun: Boolean, userAsked: Boolean, skip: Set<String>) {
        val list = tileList ?: return
        if (warmPassRunning) return
        warmPassRunning = true
        try {
            val now = System.currentTimeMillis()
            val bare = list.sources.filter {
                it.url !in skip && ContentWarm.needsTile(tileByUrl[it.url]) &&
                    now - (tileTriedAt[it.url] ?: 0L) >= WarmPace.FRESH_MS
            }
            WarmPace.walk(
                bare,
                onGone = { e, why -> android.util.Log.i("YosemiteKids", "source ${e.id}: $why") },
                onFailure = { e, t -> Diag.w("source ${e.id} failed", t) }
            ) { entry ->
                // Before the fetch, so a throw is stamped as well as a tile
                // that comes back with no picture.
                tileTriedAt[entry.url] = System.currentTimeMillis()
                rememberTile(yt.source(entry, background = !firstRun))
                settleTiles()
                publishChannels(sources)
            }
            // The UI settles, and the pace holds across the two halves.
            kotlinx.coroutines.delay(WarmPace.DELAY_MS)
            if (!ContentWarm.walking.tryLock()) return
            try {
                if (warmCaches(userAsked, skip)) {
                    settleTiles()
                    publishChannels(sources)
                }
            } finally {
                ContentWarm.walking.unlock()
            }
        } finally {
            warmPassRunning = false
        }
    }

    /**
     * One paced walk of page 1, persisting each channel's newest page as it
     * lands — so channels the kid has never opened still open instantly
     * afterwards, and feed the surprise pool. True when it asked for anything.
     *
     * Stalest first, at most [WarmPace.PER_RUN], [WarmPace.DELAY_MS] apart,
     * and nothing whose page is younger than [WarmPace.FRESH_MS]
     * ([WarmPace.PULL_FRESH_MS] on a pull): a refresh with every page inside
     * the window asks YouTube nothing. It used to fetch every channel, back to
     * back, after every refresh. Never-fetched channels lead, so a channel
     * that arrived while the device was offline is not left behind the ones
     * the family already had.
     *
     * Each unit resolves the entry before its page. That is free — the
     * extractor's ten-minute memo hands the page the same channel info — and
     * it is what keeps a walked channel's name, art and blurb current now that
     * the refresh no longer resolves every tile. The page is merged into the
     * cache, and replaces it only when it is the source's whole list
     * ([VideoCache.mergePage1]).
     */
    private suspend fun warmCaches(userAsked: Boolean, skip: Set<String>): Boolean {
        val list = tileList ?: return false
        val picked = withContext(Dispatchers.IO) {
            WarmPace.pick(sources.filter { it.url !in skip }, { videoCache.ageMillis(it.id) }, userAsked = userAsked)
        }
        if (picked.isEmpty()) return false
        val entryByUrl = list.sources.associateBy { it.url }
        WarmPace.walk(
            picked,
            onGone = { s, why ->
                withContext(Dispatchers.IO) { videoCache.touch(s.id) }
                android.util.Log.i("YosemiteKids", "warm ${s.id}: $why")
            },
            // Stamped like a gone one: unstamped, a channel that fails every
            // time stays the stalest, leads every walk, and two of them stop
            // it before any other channel is reached.
            onFailure = { s, e ->
                withContext(Dispatchers.IO) { videoCache.touch(s.id) }
                Diag.w("warm ${s.id} failed", e)
            }
        ) { source ->
            val entry = entryByUrl[source.url]
            // Settled as it lands, not at the end: a refresh mid-walk repaints
            // from source_cache, and a tile only held in memory would be lost.
            val fresh = if (entry != null) {
                yt.source(entry, background = true).also { rememberTile(it); settleTiles() }
            } else {
                source
            }
            val page = yt.uploadsPage(fresh, background = true)
            val videos = page.videos
            if (videos.isEmpty()) {
                // Stamped, so an empty channel waits out the window rather
                // than leading every walk.
                withContext(Dispatchers.IO) { videoCache.touch(fresh.id) }
                return@walk
            }
            withContext(Dispatchers.IO) { videoCache.mergePage1(fresh.id, page) }
            prefetchThumbs(videos.mapNotNull { it.thumbnailUrl })
            kickScreening(videos)
            // Page-1 delta into the search index — zero extra requests, and
            // new uploads become searchable within a walk or two.
            crawler?.harvestPage1(fresh, videos)
        }
        return true
    }

    /**
     * Sends anything not yet screened to the AI in the background; each verdict
     * batch re-filters whatever screen the kid is on, so held videos pop in as
     * they are cleared.
     */
    private fun kickScreening(videos: List<Video>) {
        screener?.screenAsync(viewModelScope, videos) { reapplyScreening() }
    }

    /** Re-filters whatever is on screen after new verdicts land (AI batch, a
     *  peer's import, or the player's pre-play deep check — the last is why the
     *  home screen calls this on resume: a video blocked at the play press must
     *  be gone from the shelf the kid returns to). */
    fun reapplyScreening() {
        viewModelScope.launch {
            val onHome = _state.value.screen == Screen.Home
            // Search owns its own re-filter: results append as verdicts land
            // (never a wholesale rebuild, which could reorder under the kid).
            val onSearch = _state.value.screen is Screen.SearchResults
            val includeFinished = includeFinishedNow()
            // Tiles and the resume row walk the per-source cache files — off-main.
            val (standing, keepWatching) = withContext(Dispatchers.IO) {
                standings(sources, _state.value.favouriteChannels) to keepWatchingRow()
            }
            val tiles = standing.tiles
            // A channel re-splits instead: writing the flat list here first
            // would flash every watched video back into the grid for a frame.
            val channel = channelSource()
            val untouched = onHome || onSearch || channel != null
            _state.value = _state.value.copy(
                // Verdicts can clear (or fully hold) a source — tiles follow
                // along, and so does the count that waits on them.
                channels = tiles,
                channelTally = standing.tally,
                waitingIds = standing.waitingIds,
                keepWatching = keepWatching,
                videos = if (untouched) _state.value.videos
                else annotated(includeFinished = includeFinished),
                held = if (untouched) _state.value.held else heldByScreening()
            )
            channel?.let { publishChannel(it) }
            if (onSearch) onSearchVerdicts()
        }
    }

    /**
     * Channel browsing keeps fully-watched videos (kids rewatch!) — [publishChannel]
     * then sorts them onto the Watched shelf rather than dropping them. Up next
     * keeps them too: an item there was put there on purpose, so hiding it would
     * look like the add silently failed. Surprise excludes them: it's the
     * discovery mix, and clutter there would defeat its purpose.
     */
    private fun includeFinishedNow(): Boolean =
        channelSource() != null || _state.value.screen == Screen.Queue ||
            // History is finished videos by definition: a re-filter on resume
            // (every return from the player) must not empty the shelf.
            _state.value.screen == Screen.History

    /**
     * Raw videos on the current screen hidden by the screener (no verdict yet
     * or held for review). On a channel's own playlist, only those the kid
     * could reach: a stranger's video is not "waiting" for them.
     */
    private fun heldByScreening(): Int {
        val f = kidFilter()
        val reach = ownPlaylistReach()
        return rawVideos.count { f.held(it) && reach?.keeps(it) != false }
    }

    /**
     * Which of this channel's videos were already finished when it opened —
     * the frozen half of [splitWatched]. Filled in the first time each video
     * is classified (so a page arriving later is judged on arrival) and never
     * revised while the channel is open, which is what keeps a just-finished
     * video from sliding out from under the kid.
     */
    private val finishedOnArrival = mutableMapOf<String, Boolean>()

    /**
     * Publishes the channel screen (or its Watched shelf) from [rawVideos].
     * [pin] fixes the "Watched" tile to the end of what's loaded now; it is
     * passed only once per channel, when the first page lands, and later pages
     * append below the tile so nothing already scrolled past moves.
     */
    private fun publishChannel(source: Source, pin: Boolean = false) {
        // Every video stays in the grid where the channel put it (watched ones
        // just dim); the parent's layout setting only reorders. The watched
        // ones are *also* the History tile that leads the grid — a place to
        // find "that one again", not a shelf they were exiled to.
        val all = orderForLayout(annotated(includeFinished = true))
        // The pump measures the grid before a channel's own playlist is cut
        // to this kid's reach, so it asks YouTube for exactly the pages it
        // asked for before the cut existed - never more to make up the gap.
        gridFill = all.size
        val items = ownPlaylistReach()?.let { r -> all.filter { r.keeps(it.video) } } ?: all
        val watched = orderByWatched(items.filter { it.isFinished() }) { url ->
            history.progress(url)?.lastWatchedAt ?: 0L
        }
        val onShelf = _state.value.screen is Screen.WatchedVideos
        _state.value = _state.value.copy(
            loading = false,
            videos = if (onShelf) watched else items,
            channelWatched = watched,
            // Held videos are unscreened, never watched — the count belongs to
            // the grid they're missing from, not to the shelf.
            held = if (onShelf) 0 else heldByScreening(),
            watchedTileAt = if (watched.isNotEmpty()) 0 else null
        )
    }

    /** The kid's chip for channel pages (the parent's layout as its default), applied to a channel's videos. */
    private fun orderForLayout(items: List<VideoItem>): List<VideoItem> =
        filterVideos(items, effectiveChannelFilter(), channelShuffleSeed)

    /** From the family config; "newest" until the first refresh reads it. */
    private var channelLayout: String = CHANNEL_LAYOUT_NEWEST

    /** The parent's "More like what you watch" switch, read with the config. */
    private var suggestSimilar: Boolean = true

    /**
     * "More like what you watch": cached videos the kid has never opened,
     * ranked against the titles they actually watched. Older videos surface
     * here — the feed above is newest-first, so a channel's back catalogue is
     * otherwise unreachable without scrolling the channel page.
     *
     * Reads every source's cache file, so call it off the main thread.
     */
    private fun suggestionsRow(channels: List<Source>): List<VideoItem> {
        if (!suggestSimilar) return emptyList()
        val watched = history.all().filterValues { it.lastWatchedAt > 0 }
        if (watched.isEmpty()) return emptyList()

        val known = channels.flatMap { videoCache.load(it.id) }
        val byUrl = HashMap<String, io.yosemitekids.app.data.Video>(known.size)
        for (v in known) byUrl.putIfAbsent(v.url, v)

        // Newest watch first — suggestionsFor weights by position, so the order
        // here is the whole point.
        val recent = watched.entries.sortedByDescending { it.value.lastWatchedAt }
        val titles = recent.mapNotNull { byUrl[it.key]?.title }.take(SUGGEST_HISTORY_DEPTH)
        // The same affinity search ranks by, on this face and the browser's.
        val affinity = KidHome.channelAffinity(watched.watchPoints(), known)

        val candidates = known.asSequence()
            .filter { it.url !in watched }
            .filter(kidFilter()::passes)
            .distinctBy { it.url }
            .map { VideoItem(it, null) }
            .toList()

        return suggestionsFor(titles, candidates, affinity, SUGGEST_ROW_MAX)
    }

    /**
     * The History shelf: everything this kid has watched, newest first,
     * joined to the caches (and the saved lists, which carry their own
     * metadata) so a video from a channel that has since scrolled off its
     * cached page can still be found.
     */
    fun openHistory() {
        viewModelScope.launch {
            _state.value = _state.value.copy(
                screen = Screen.History, loading = true, videos = emptyList(),
                held = 0, error = null
            )
            feedHandle = null
            uploadsNextPage = null
            val items = withContext(Dispatchers.IO) {
                val known = sources.flatMap { videoCache.load(it.id) } +
                    watchlistStore.load() + watchLaterStore.load()
                val f = kidFilter()
                historyItems(history.all(), known, HISTORY_MAX).filter { f.passes(it.video) }
            }
            // The kid may have moved on while the caches were read.
            if (_state.value.screen != Screen.History) return@launch
            rawVideos = items.map { it.video }
            _state.value = _state.value.copy(loading = false, videos = items, held = 0)
        }
    }

    /** The channel's finished videos, on their own screen. */
    fun openChannelWatched() {
        val source = (_state.value.screen as? Screen.ChannelVideos)?.source ?: return
        _state.value = _state.value.copy(
            screen = Screen.WatchedVideos(source),
            videos = _state.value.channelWatched,
            held = 0,
            // Shared grid: without this the shelf would open at the depth the
            // channel was scrolled to.
            scrollTo = 0
        )
    }

    /** Back out of the Watched shelf. The channel's pages are still loaded. */
    fun backToChannel() {
        val source = (_state.value.screen as? Screen.WatchedVideos)?.source ?: return
        _state.value = _state.value.copy(screen = Screen.ChannelVideos(source), held = 0)
        publishChannel(source)
        // Land back on the tile they left through, rather than at the top of a
        // grid they had already scrolled a long way down.
        _state.value = _state.value.copy(scrollTo = _state.value.watchedTileAt ?: 0)
    }

    /** The grid obeyed [UiState.scrollTo]; don't make it jump again. */
    fun scrollHandled() {
        if (_state.value.scrollTo != null) _state.value = _state.value.copy(scrollTo = null)
    }

    private fun annotated(includeFinished: Boolean): List<VideoItem> {
        val f = kidFilter()
        return rawVideos.mapNotNull { video ->
            if (!f.passes(video)) return@mapNotNull null
            val p = history.progress(video.url)
            when {
                p == null -> VideoItem(video, null)
                p.isFinished && !includeFinished -> null
                else -> VideoItem(video, p.fraction)
            }
        }
    }

    /** Re-read watch progress (called when returning from the player). */
    fun refreshProgress() {
        viewModelScope.launch {
            // Saved-list pruning and the row rebuilds are all file reads — off-main.
            val (watchlisted, watchLater, queued) = withContext(Dispatchers.IO) {
                pruneFinishedSavedLists()
                // Also drains the queue when the finish happened outside a
                // queue launch (kid watched the same video from its channel).
                pruneFinishedQueue()
                Triple(watchlistStore.urls(), watchLaterStore.urls(), queueStore.urls())
            }
            // Back from the player is exactly when the number has moved — and
            // the pill is chrome on every page now, not just Home, so this
            // read happens whatever screen the kid came back to. It is also
            // the only re-read between five-minute sweeps: the once-a-second
            // value the kid watches is interpolated from it, never re-read.
            val time = withContext(Dispatchers.IO) { screenTime() }
            armRestWake(time.kidState)
            if (_state.value.screen == Screen.You) reloadYou()
            if (_state.value.screen == Screen.Home) {
                val (keepWatching, badges) = withContext(Dispatchers.IO) {
                    keepWatchingRow() to computeNewBadges()
                }
                val (feed, recent) = withContext(Dispatchers.IO) {
                    buildFeed(_state.value.channels) to historyRow()
                }
                // Back from the player is also when a watch just landed, so the
                // suggestions are stale by definition until they're rebuilt.
                val suggested = withContext(Dispatchers.IO) {
                    suggestionsRow(_state.value.channels)
                }
                _state.value = _state.value.withScreenTime(time).copy(
                    keepWatching = keepWatching,
                    newBadges = badges,
                    feed = feed,
                    recentHistory = recent,
                    suggested = suggested,
                    watchlisted = watchlisted,
                    watchLater = watchLater,
                    queued = queued
                )
                return@launch
            }
            _state.value = _state.value.withScreenTime(time).copy(
                watchlisted = watchlisted, watchLater = watchLater, queued = queued
            )
            if (_state.value.screen == Screen.Downloads) {
                // Offline shelf: fresh red bars, but no screener/blocklist re-filtering.
                _state.value = _state.value.copy(videos = downloadItems())
                return@launch
            }
            if (_state.value.screen == Screen.History) {
                // The video just watched belongs at the top now.
                openHistory()
                return@launch
            }
            if (_state.value.screen == Screen.Watchlist) {
                rawVideos = withContext(Dispatchers.IO) { watchlistStore.load() }
            }
            if (_state.value.screen == Screen.WatchLater) {
                rawVideos = withContext(Dispatchers.IO) { watchLaterStore.load() }
            }
            if (_state.value.screen == Screen.Queue) {
                rawVideos = withContext(Dispatchers.IO) { queueStore.load() }
            }
            val channel = channelSource()
            if (channel != null) {
                // A video finished in the player stays put on the grid behind
                // it — the snapshot froze at open — so this only refreshes bars.
                publishChannel(channel)
                return@launch
            }
            _state.value = _state.value.copy(
                videos = annotated(includeFinished = includeFinishedNow()),
                held = heldByScreening()
            )
        }
    }

    /** The channel behind whichever of its two screens is showing, else null. */
    private fun channelSource(): Source? = when (val s = _state.value.screen) {
        is Screen.ChannelVideos -> s.source
        is Screen.WatchedVideos -> s.source
        else -> null
    }

    /**
     * Re-fetch the whitelist when the app comes back to the foreground — but only
     * from the home screen, so a parent's edit lands without yanking the kid out
     * of whatever they're browsing.
     */
    fun refreshIfIdle() {
        if (_state.value.screen == Screen.Home && !_state.value.loading) refresh()
        syncWatchState()
        syncConfigState()
    }

    /**
     * [parent] is set only when a playlist page is opened from a channel's
     * Playlists row: Back then returns to that channel. Every other open
     * clears it, or a stale parent would hijack Back on a later page.
     */
    fun openChannel(source: Source, parent: Source? = null) = viewModelScope.launch {
        playlistParent = parent
        ownPlaylist = null
        usage.bump(source.id)
        // A fresh visit is a fresh mix for the Random chip.
        channelShuffleSeed = kotlin.random.Random.nextLong()
        _state.value = _state.value.copy(
            screen = Screen.ChannelVideos(source), loading = true, videos = emptyList(),
            held = 0, error = null, channelWatched = emptyList(), watchedTileAt = null,
            channelPlaylists = emptyList(), playlistShelves = emptyList(), scrollTo = 0,
            channelPlaylistsPending = source.kind == SourceKind.CHANNEL
        )
        feedHandle = null
        uploadsNextPage = null
        // A channel's playlists are its own organisation — seasons, songs,
        // series — pulled in for every channel: the strip of all of them,
        // then the first few (pinned ones first) as rows.
        if (source.kind == SourceKind.CHANNEL) {
            launch {
                val refs = loadPlaylistRow(source)
                // Answered either way: the skeleton row makes way for the real
                // strip, or for nothing. Only while this is still the open page.
                if ((_state.value.screen as? Screen.ChannelVideos)?.source?.id == source.id) {
                    _state.value = _state.value.copy(channelPlaylistsPending = false)
                }
                if (refs == null) return@launch
                val ids = (playlistPicks[source.url].orEmpty() + refs.map { it.id }).distinct()
                loadPlaylistShelves(source, ids, refs)
            }
        }
        // A fresh visit is where the sort catches up with what was watched last
        // time — see [finishedOnArrival].
        finishedOnArrival.clear()
        gridTarget = SCREENFUL
        gridFill = 0
        pagesThisPump = 0
        // A channel's own playlist can hold anyone's videos - a collab, a
        // favourite of the channel's, a stranger - so its page shows only
        // what this kid can already reach (KidReach.keeps). A playlist the
        // parent added as a source is one of this kid's sources and is
        // shown whole. Tested against the sources rather than [parent]: the
        // all-playlists page and a home row open a channel's playlist with
        // no parent at all.
        if (source.kind == SourceKind.PLAYLIST && sources.none { it.id == source.id || it.url == source.url }) {
            ownPlaylist = source.id to withContext(Dispatchers.IO) { playlistReach() }
        }

        // Paint instantly from the last visit; refresh silently underneath.
        val cachedVideos = withContext(Dispatchers.IO) { videoCache.load(source.id) }
        if (cachedVideos.isNotEmpty()) {
            rawVideos = cachedVideos
            usage.setLastSeenLatest(source.id, cachedVideos.first())
            publishChannel(source)
            kickScreening(cachedVideos)
        } else if (source.kind == SourceKind.CHANNEL && source.id.startsWith("UC")) {
            // Cold channel: race a tiny RSS fetch for a fast first paint. The full
            // page replaces it when it lands; guards keep the slower result from
            // clobbering the richer one.
            launch {
                val quick = runCatching { yt.quickFeed(source.id) }.getOrDefault(emptyList())
                val current = _state.value.screen
                if (quick.isNotEmpty() && rawVideos.isEmpty() &&
                    current is Screen.ChannelVideos && current.source.id == source.id
                ) {
                    rawVideos = quick
                    publishChannel(source)
                    kickScreening(quick)
                }
            }
        }

        runCatching { yt.uploadsPage(source) }
            .onSuccess { page ->
                // Guard against a stale response landing after the kid navigated away.
                val current = _state.value.screen
                if (current !is Screen.ChannelVideos || current.source.id != source.id) return@onSuccess
                // Fresh first page, then previously-cached deeper videos after it —
                // a revisit keeps its scroll depth instead of snapping back to 30.
                // The same merge every page-1 write goes through, so what the
                // kid sees here is what the cache now holds.
                rawVideos = withContext(Dispatchers.IO) { videoCache.mergePage1(source.id, page) }
                feedHandle = page.handle
                uploadsNextPage = page.nextPage
                rawVideos.firstOrNull()?.let { usage.setLastSeenLatest(source.id, it) }
                // Give the on-screen thumbnails a head start before trickling the rest.
                launch {
                    kotlinx.coroutines.delay(1_500)
                    prefetchThumbs(page.videos.mapNotNull { it.thumbnailUrl })
                }
                publishChannel(source)
                kickScreening(rawVideos)
                // Opening a channel fetches its fresh page 1 — harvest it.
                crawler?.harvestPage1(source, page.videos)
                // First fill: page 1 alone can be all watched videos.
                pumpUntilFilled()
            }
            .onFailure {
                Diag.w("open ${source.id} failed", it)
                if (cachedVideos.isEmpty()) {
                    _state.value = _state.value.copy(loading = false, error = it.message ?: it.javaClass.simpleName)
                } else {
                    // Offline, browsing the cache: no page is coming, so settle
                    // on what we have or the tile would never appear at all.
                    pumpUntilFilled()
                }
            }
    }

    /**
     * The "By playlist" layout's row: the channel's playlists, one listing
     * per channel per day (see [ChannelPlaylistsCache]). Nothing else is
     * fetched until a chip is pressed — the playlist then opens like any
     * whitelisted playlist source — so a fifty-channel library pays one
     * small request per channel actually opened. Any failure just leaves
     * the plain grid; the row is a bonus.
     */
    private suspend fun loadPlaylistRow(source: Source): List<PlaylistRef>? {
        val cache = playlistsCache ?: return null
        fun stillHere() = (_state.value.screen as? Screen.ChannelVideos)?.source?.id == source.id
        val listed = withContext(Dispatchers.IO) {
            cache.load(source.id)?.takeIf { cache.isFresh(source.id) }
        } ?: runCatching { yt.channelPlaylists(source) }
            .onSuccess { withContext(Dispatchers.IO) { cache.save(source.id, it) } }
            .onFailure { Diag.w("playlists of ${source.id} failed", it) }
            .getOrNull()
            ?: return null
        // A channel's "Shorts" playlist is the one collection a kid's shelf
        // never wants; every video in it would be dropped by the row's
        // length rule anyway, so the chip would open onto nothing.
        val refs = listed.filterNot { it.name.contains("shorts", ignoreCase = true) }
        if (refs.isEmpty() || !stillHere()) return null
        android.util.Log.i("YosemiteKids", "playlist row for ${source.id}: ${refs.size} playlists")
        // The row goes in above the grid's first item, and a lazy grid keeps
        // its anchor on that item — without this snap the row would sit just
        // above the fold, invisible until the kid happened to scroll up.
        _state.value = _state.value.copy(channelPlaylists = refs.take(PLAYLIST_ROW_MAX), scrollTo = 0)
        return refs
    }

    /** A channel's playlist as a source: it drains screen time at the channel's rate, not the default. */
    private fun playlistSource(ref: PlaylistRef, parent: Source?) =
        Source(
            ref.id, ref.url, ref.name, ref.thumbnailUrl, SourceKind.PLAYLIST,
            timeMultiplierPercent = parent?.timeMultiplierPercent ?: 100
        )

    /** Which channel a playlist page was opened from, so back returns there rather than home. */
    private var playlistParent: Source? = null

    /**
     * The open page's source id and what of it this kid can reach, when that
     * page is a channel's own playlist (see openChannel); null on any other
     * page. Keyed by id so a later screen never inherits the cut.
     */
    private var ownPlaylist: Pair<String, KidReach>? = null

    /** [ownPlaylist]'s reach while its page (or that page's Watched shelf) is the one showing. */
    private fun ownPlaylistReach(): KidReach? =
        ownPlaylist?.takeIf { (id, _) -> channelSource()?.id == id }?.second

    /**
     * This kid's reach over their own sources' cached rows (KidReach.of):
     * the rule a channel's playlist is cut by. Cache reads — call off-main.
     */
    private fun playlistReach(): KidReach = KidReach.of(sources.map { it to videoCache.load(it.id) })

    /** The same, for a Surprise drawn from one channel's page. Null for the app-wide one. */
    private var surpriseParent: Source? = null

    /** Entry URL → the playlist ids the parent picked for it (config), read at refresh. */
    private var playlistPicks: Map<String, List<String>> = emptyMap()

    /**
     * The parent-picked playlists as rows above a channel's grid. Each row
     * needs the playlist's name (the channel's listing, cached a day) and its
     * first videos (its own cache, or one page fetch — the same path a
     * playlist page takes, so a later "See all" opens instantly). Shorts
     * never belong on a row: anything a minute or under is dropped, on top
     * of the kid's own rules. Rows arrive one by one as they load; a row
     * with nothing left in it is simply absent.
     */
    private suspend fun loadPlaylistShelves(source: Source, ids: List<String>, refs: List<PlaylistRef>) {
        fun stillHere() = (_state.value.screen as? Screen.ChannelVideos)?.source?.id == source.id
        val byId = refs.associateBy { it.id }
        for (id in ids.take(PLAYLIST_SHELVES_MAX)) {
            if (!stillHere()) return
            val ref = byId[id] ?: continue
            val playlist = playlistSource(ref, source)
            var videos = withContext(Dispatchers.IO) { videoCache.load(id) }
            if (videos.isEmpty()) {
                val page = runCatching { yt.uploadsPage(playlist, background = true) }
                    .onFailure { Diag.w("playlist row $id failed", it) }
                    .getOrNull()
                if (page == null || page.videos.isEmpty()) continue
                withContext(Dispatchers.IO) { videoCache.mergePage1(id, page) }
                videos = page.videos
            }
            val items = withContext(Dispatchers.IO) {
                // The channel's own playlist, so cut to what this kid can
                // reach, as the playlist's page is (KidReach.keeps). Taken per
                // row: on a cold channel its page 1 may land between rows, and
                // with it the channel's own uploader name.
                val reach = playlistReach()
                videos.asSequence()
                    .filter { it.durationSeconds !in 1..60 }
                    .filter(kidFilter()::passes)
                    .filter(reach::keeps)
                    .map { VideoItem(it, history.progress(it.url)?.fraction) }
                    .filter { !it.isFinished() }
                    .take(YOU_PAGE_MAX)
                    .toList()
            }
            if (items.isEmpty() || !stillHere()) continue
            val shelf = PlaylistShelf(ref, items)
            _state.value = _state.value.copy(
                playlistShelves = (_state.value.playlistShelves + shelf).sortedBy { ids.indexOf(it.playlist.id) },
                // Rows go in above the grid's first item; keep the page at the top.
                scrollTo = 0
            )
        }
    }

    /**
     * The Playlists strip's "See all": every playlist the channel has, with
     * its video count. The listing is already in state (the strip loaded it),
     * so this is a screen swap, not a fetch.
     */
    fun openPlaylists() {
        val source = (_state.value.screen as? Screen.ChannelVideos)?.source ?: return
        playlistParent = source
        _state.value = _state.value.copy(
            screen = Screen.Playlists(source), loading = false, error = null,
            videos = emptyList(), held = 0, scrollTo = 0
        )
    }

    /** A chip on the Playlists row: the playlist as its own page, with the channel behind it for back. */
    fun openPlaylist(ref: PlaylistRef) {
        val parent = (_state.value.screen as? Screen.ChannelVideos)?.source
        openChannel(playlistSource(ref, parent), parent = parent)
    }

    /**
     * Back, one level: the Watched shelf returns to its channel, a playlist
     * page to the channel it was opened from, everything else to home.
     */
    fun goBack() {
        val parent = playlistParent
        val screen = _state.value.screen
        when {
            // A surprise drawn from one channel belongs to that channel.
            screen == Screen.Surprise && surpriseParent != null -> {
                val source = surpriseParent!!
                surpriseParent = null
                openChannel(source)
            }
            // The all-playlists page belongs to its channel.
            screen is Screen.Playlists -> { playlistParent = null; openChannel(screen.source) }
            screen is Screen.WatchedVideos -> backToChannel()
            screen is Screen.ChannelVideos && parent != null -> {
                playlistParent = null
                openChannel(parent)
            }
            // A shelf opened from the You tab returns to it.
            screen == Screen.Watchlist || screen == Screen.WatchLater || screen == Screen.Queue ||
                screen == Screen.History || screen == Screen.Downloads -> { playlistParent = null; openYou() }
            else -> { playlistParent = null; goHome() }
        }
    }

    /**
     * Random unwatched mix across whitelisted channels (playlists are excluded —
     * those are curated sequences with autoplay, not discovery material).
     *
     * [from] scopes it to one channel: the Surprise card on a channel page
     * means "something from *here*", and a card inside a channel that jumped
     * the kid out to a different one is the sort of thing a five-year-old
     * reads as the app being broken. Back then returns to that channel rather
     * than to home, the way a playlist page does.
     */
    fun surpriseMe(from: Source? = null) = viewModelScope.launch {
        surpriseParent = from
        // A new mix each time the kid ASKS for one, and the same mix for the
        // whole of that sitting: a Surprise that reshuffled under a redraw would
        // be a row moving under their thumb, which is the bug orderChannels'
        // seed already exists to prevent.
        surpriseSeed = kotlin.random.Random.nextLong()
        _state.value = _state.value.copy(screen = Screen.Surprise, loading = true, videos = emptyList(), held = 0, error = null)
        feedHandle = null
        uploadsNextPage = null

        val channels =
            if (from != null) listOf(from) else sources.filter { it.kind == SourceKind.CHANNEL }

        // Instant pool from the per-channel disk caches; fall back to a live fetch.
        val diskPool = withContext(Dispatchers.IO) { channels.flatMap { videoCache.load(it.id) } }
        if (diskPool.isNotEmpty()) {
            // Seeded, so this sitting's mix holds still across a redraw. It is
            // not the browser's mix and cannot be: this pool is this device's
            // cached pages, the hub's is the whole crawled index, and every
            // sitting on either face mints its own seed. What the faces share
            // is the rule (surpriseMix): deduplicated, seeded, capped.
            rawVideos = surpriseMix(diskPool, surpriseSeed)
            _state.value = _state.value.copy(loading = false, videos = annotated(includeFinished = false), held = heldByScreening())
            kickScreening(rawVideos)
            return@launch
        }
        // Nothing cached anywhere: a few channels live, chosen by this
        // sitting's seed. It used to be every channel, back to back — the
        // walk's old burst in miniature — when the walk fills every cache
        // within a minute anyway.
        runCatching {
            channels.shuffled(kotlin.random.Random(surpriseSeed)).take(SURPRISE_LIVE_MAX).flatMap { source ->
                runCatching { yt.uploadsPage(source, background = true) }.getOrNull()
                    ?.also { if (it.videos.isNotEmpty()) withContext(Dispatchers.IO) { videoCache.mergePage1(source.id, it) } }
                    ?.videos.orEmpty()
            }
        }
            .onSuccess { pool ->
                if (_state.value.screen != Screen.Surprise) return@onSuccess
                rawVideos = surpriseMix(pool, surpriseSeed)
                _state.value = _state.value.copy(loading = false, videos = annotated(includeFinished = false), held = heldByScreening())
                kickScreening(rawVideos)
            }
            .onFailure {
                Diag.w("surprise failed", it)
                _state.value = _state.value.copy(loading = false, error = it.message ?: it.javaClass.simpleName)
            }
    }

    /**
     * The kid is near the end of the grid and wants more.
     *
     * One upload page is no longer one screenful: the grid carries only
     * unwatched videos, so a page of thirty can add three tiles — or none at
     * all on a channel they've been through. Scroll position alone can't drive
     * that, because the grid barely moves and the "near the end" signal only
     * fires when it does; the kid ends up swiping again and again for one row
     * at a time. So a nudge sets a target instead, and [pumpUntilFilled] keeps
     * fetching until the grid has actually grown by a screenful.
     */
    fun loadMoreUploads() {
        if (_state.value.screen !is Screen.ChannelVideos) return
        if (uploadsNextPage == null) return
        // Fresh demand: aim a screenful past what's showing and restore the
        // page budget, including while a fetch is already in flight — that one
        // will pick the raised target up when it lands.
        gridTarget = maxOf(gridTarget, gridFill + SCREENFUL)
        pagesThisPump = 0
        fetchNextPage()
    }

    private fun fetchNextPage() {
        if (loadingMore) return
        val handle = feedHandle ?: return
        val next = uploadsNextPage ?: return
        if (_state.value.screen !is Screen.ChannelVideos) return
        loadingMore = true
        _state.value = _state.value.copy(loadingMore = true)
        viewModelScope.launch {
            runCatching { yt.moreUploads(handle, next) }
                .onSuccess { page ->
                    uploadsNextPage = page.nextPage
                    // distinctBy: page 2 overlaps the cached deep list after a merge.
                    rawVideos = (rawVideos + page.videos).distinctBy { it.url }
                    // Persist the whole accumulated list so the next visit paints
                    // this deep instantly (capped to keep the cache file sane).
                    (_state.value.screen as? Screen.ChannelVideos)?.let { s ->
                        withContext(Dispatchers.IO) { videoCache.saveBrowsed(s.source.id, rawVideos) }
                        // Browsed depth becomes searchable depth — the network
                        // cost is already paid, so harvest it into the index.
                        crawler?.harvestHistory(s.source, page.videos)
                    }
                    launch { prefetchThumbs(page.videos.mapNotNull { it.thumbnailUrl }) }
                    // No pin: later pages join below the tile, never above it.
                    (_state.value.screen as? Screen.ChannelVideos)?.let { publishChannel(it.source) }
                    kickScreening(page.videos)
                }
                .onFailure { Diag.w("load more failed", it) }
            loadingMore = false
            _state.value = _state.value.copy(loadingMore = false)
            pumpUntilFilled()
        }
    }

    /**
     * Keep paging until the grid reaches [gridTarget] — a page that yielded
     * nothing the kid can see hasn't answered their scroll, so the next one
     * goes straight out rather than waiting for another swipe.
     *
     * Budgeted per nudge, not per visit: a channel watched right through would
     * otherwise page its whole history in one go, but a kid genuinely scrolling
     * deep gets a fresh allowance every time they ask.
     */
    private fun pumpUntilFilled() {
        val source = (_state.value.screen as? Screen.ChannelVideos)?.source ?: return
        if (gridFill < gridTarget &&
            uploadsNextPage != null &&
            pagesThisPump < MAX_PAGES_PER_PUMP
        ) {
            pagesThisPump++
            fetchNextPage()
            return
        }
        // Nothing more coming: what's loaded now is "the first set", and the
        // Watched tile pins to the end of it. Pinning at page 1 instead would
        // strand the tile two tiles from the top of a channel whose recent
        // uploads have all been watched.
        if (_state.value.watchedTileAt == null) publishChannel(source, pin = true)
    }

    /** How much new grid one scroll nudge (or a channel opening) should buy. */
    private var gridTarget = 0

    /**
     * How long the open grid is before a channel's own playlist is cut to
     * this kid's reach — what [gridTarget] is measured against (publishChannel
     * sets it). On every other page it is simply the grid's length.
     */
    private var gridFill = 0

    /** Pages spent since the last nudge — see [pumpUntilFilled]. */
    private var pagesThisPump = 0

    private companion object {
        /** Roughly a grid's worth of tiles on the biggest layout we render. */
        const val SCREENFUL = 12

        /** ~5 upload pages ≈ 150 videos sifted per nudge before we give up. */
        const val MAX_PAGES_PER_PUMP = 5
    }

    /** Hold-to-save: toggles a video in the kid's Favorites. */
    fun toggleWatchlist(item: VideoItem) = toggleSaved(item, watchlistStore, Screen.Watchlist)

    /**
     * A heart on a CHANNEL: the hold menu on a channel tile. The same store
     * shape as a heart on a video (SavedListStore.CHANNELS, a row whose url
     * is the channel's), so it converges across devices through the watch
     * state like every other heart, and orderChannels in :crawl floats it to
     * the front on every face. Re-published at once: the tile moves now.
     */
    fun toggleFavouriteChannel(source: Source) {
        val store = channelFavStore ?: return
        viewModelScope.launch {
            val urls = withContext(Dispatchers.IO) {
                if (source.url in store.urls()) store.remove(source.url)
                else store.add(Video(source.url, source.name, source.name, source.avatarUrl, 0L))
                store.urls()
            }
            _state.value = _state.value.copy(favouriteChannels = urls)
            publishChannels(sources)
            syncWatchState()
        }
    }

    /** Hold-to-save: toggles a video in the kid's Watch later list. */
    fun toggleWatchLater(item: VideoItem) = toggleSaved(item, watchLaterStore, Screen.WatchLater)

    /**
     * Favorites and Watch later behave identically — only the store and the
     * screen mirroring it differ. [ownScreen] is that screen: standing on it,
     * an un-save has to drop the video out of the grid underfoot.
     */
    private fun toggleSaved(item: VideoItem, store: SavedListStore, ownScreen: Screen) {
        val url = item.video.url
        viewModelScope.launch {
            // Store round-trips are file I/O — off-main, per refreshProgress.
            val (urls, listVideos) = withContext(Dispatchers.IO) {
                if (url in savedUrls(ownScreen)) store.remove(url) else store.add(item.video)
                store.urls() to
                    if (_state.value.screen == ownScreen) store.load() else null
            }
            _state.value = _state.value.withSaved(ownScreen, urls)
            if (listVideos != null) {
                rawVideos = listVideos
                _state.value = _state.value.copy(videos = annotated(includeFinished = false), held = heldByScreening())
            }
            // A heart pressed on the You tab's own shelf: redraw the shelves now,
            // not when the kid next leaves and comes back (guard 73).
            if (_state.value.screen == Screen.You) reloadYou()
            syncWatchState() // saves propagate promptly
        }
    }

    private fun savedUrls(ownScreen: Screen): Set<String> =
        if (ownScreen == Screen.WatchLater) _state.value.watchLater else _state.value.watchlisted

    private fun UiState.withSaved(ownScreen: Screen, urls: Set<String>): UiState =
        if (ownScreen == Screen.WatchLater) copy(watchLater = urls) else copy(watchlisted = urls)

    /** Watched-to-the-end videos leave both saved lists automatically. */
    private fun pruneFinishedSavedLists() {
        listOf(watchlistStore, watchLaterStore).forEach { store ->
            store.load()
                .filter { history.progress(it.url)?.isFinished == true }
                .forEach { store.remove(it.url) }
        }
    }

    fun openWatchlist() = openSaved(watchlistStore, Screen.Watchlist)

    fun openWatchLater() = openSaved(watchLaterStore, Screen.WatchLater)

    private fun openSaved(store: SavedListStore, ownScreen: Screen) {
        viewModelScope.launch {
            val videos = withContext(Dispatchers.IO) {
                // Fully-watched entries have served their purpose — drop them silently.
                pruneFinishedSavedLists()
                store.load()
            }
            rawVideos = videos
            feedHandle = null
            uploadsNextPage = null
            _state.value = _state.value
                .withSaved(ownScreen, videos.map { it.url }.toSet())
                .copy(
                    screen = ownScreen,
                    loading = false,
                    error = null,
                    videos = annotated(includeFinished = false),
                    held = heldByScreening()
                )
        }
    }

    /** Tap-to-line-up: toggles a video in the kid's play queue. */
    fun toggleQueue(item: VideoItem) {
        val url = item.video.url
        viewModelScope.launch {
            val (queued, listVideos) = withContext(Dispatchers.IO) {
                if (url in _state.value.queued) {
                    queueStore.remove(url)
                } else {
                    // A refused add (duplicate race or the 50-item cap) just
                    // leaves the badge unflipped — urls() below reads back
                    // what's really stored.
                    queueStore.add(item.video)
                }
                queueStore.urls() to
                    if (_state.value.screen == Screen.Queue) queueStore.load() else null
            }
            _state.value = _state.value.copy(queued = queued)
            if (listVideos != null) {
                rawVideos = listVideos
                _state.value = _state.value.copy(videos = annotated(includeFinished = true), held = heldByScreening())
            }
            if (_state.value.screen == Screen.You) reloadYou()
            // No syncWatchState(): the queue is device-local by design.
        }
    }

    /**
     * Videos that finished *after* they were lined up leave automatically. The
     * comparison against addedAt is the whole point: pruning on watch history
     * alone made a rewatch unqueueable — the kid picks a favourite they've seen,
     * and it vanishes before the lineup is even on screen.
     */
    private fun pruneFinishedQueue() {
        queueStore.entries()
            .filter { it.finishedSinceQueued(history.progress(it.video.url)?.watchPoint()) }
            .forEach { queueStore.remove(it.video.url) }
    }

    fun openQueue() {
        viewModelScope.launch {
            val videos = withContext(Dispatchers.IO) {
                pruneFinishedQueue()
                queueStore.load()
            }
            rawVideos = videos
            feedHandle = null
            uploadsNextPage = null
            _state.value = _state.value.copy(
                screen = Screen.Queue,
                loading = false,
                error = null,
                queued = videos.map { it.url }.toSet(),
                videos = annotated(includeFinished = true),
                held = heldByScreening()
            )
        }
    }

    fun removeFromQueue(item: VideoItem) {
        viewModelScope.launch {
            val videos = withContext(Dispatchers.IO) {
                queueStore.remove(item.video.url)
                queueStore.load()
            }
            rawVideos = videos
            _state.value = _state.value.copy(
                queued = videos.map { it.url }.toSet(),
                videos = annotated(includeFinished = true),
                held = heldByScreening()
            )
        }
    }

    fun moveQueue(item: VideoItem, delta: Int) {
        viewModelScope.launch {
            val videos = withContext(Dispatchers.IO) {
                queueStore.move(item.video.url, delta)
                queueStore.load()
            }
            rawVideos = videos
            _state.value = _state.value.copy(videos = annotated(includeFinished = true))
        }
    }

    /**
     * Hold-menu "Save offline" row: request a download (parent approves later),
     * or withdraw a request that hasn't been approved yet. Already-downloaded
     * videos ignore it — deleting is the parent's job in settings.
     */
    fun toggleDownload(item: VideoItem) {
        val store = downloadStore ?: return
        val url = item.video.url
        when {
            url in _state.value.downloaded -> return
            url in _state.value.downloadPending -> store.cancelRequest(url)
            else -> {
                // With screening on, the request goes through the AI deep check
                // first and reaches the parent only if it passes — the kid sees
                // the same ⏳ either way.
                store.request(item.video, checking = screener?.config?.enabled == true)
                kickDownloadChecker()
            }
        }
        // The store bumps DownloadEvents.changes, which refreshes the badges.
    }

    /**
     * Works off any CHECKING download requests. Also called once at startup:
     * an app death mid-check must not strand a request in a state neither the
     * parent (not REQUESTED yet) nor the kid (still ⏳) can see resolve.
     */
    private fun kickDownloadChecker() {
        val store = downloadStore ?: return
        val cs = configStore ?: return
        val scr = screener ?: return
        io.yosemitekids.app.data.DownloadChecker.kick(
            viewModelScope, cs, scr.store, store, yt,
            notesOf = { cfg ->
                io.yosemitekids.app.data.DeepCheck.notesByChannelName(
                    cfg.sources, sourceCache.load(), io.yosemitekids.app.data.DeepCheck.uploadersOn(videoCache, channelIndex)
                )
            },
            profileId = activeProfileId
        ) { video ->
            // The verdict also hides the video itself — pill first, then the
            // re-filter takes it off the shelf the kid is looking at.
            showNotice("\"${video.title}\" isn't available.")
            reapplyScreening()
        }
    }

    private var noticeJob: kotlinx.coroutines.Job? = null

    // Last, below every property, on purpose: this block starts work that
    // reads the properties above from other threads (publishChannels sorts
    // on IO). Kotlin runs initialisers and init blocks in textual order, so
    // an init placed higher had two bugs: the kid's chip choices it loaded
    // were reset by their own declarations running after it, and the IO
    // thread read channelOrder before its initialiser ran, got null, and
    // the app died at launch. Guard 12 in scripts/check.* keeps it here.
    init {
        // The kid's chips, before the first publish so the rows come up in
        // their order rather than snapping to it a beat later.
        kidPrefs?.let { p ->
            kidChannelSort = p.channelSort()
            kidHomeFilter = p.homeFilter()
            kidChannelFilter = p.channelFilter()
            searchOrder = p.searchOrder() ?: io.yosemitekids.app.data.SearchOrder.BEST
        }
        _state.value = _state.value.copy(searchOrder = searchOrder)
        viewModelScope.launch {
            // All five sets are file reads — off-main like everything else
            // here; the home rows render immediately, badges land a beat later.
            val (saved, dl) = withContext(Dispatchers.IO) {
                Triple(watchlistStore.urls(), watchLaterStore.urls(), queueStore.urls()) to
                    (downloadStore?.pendingUrls().orEmpty() to visibleDownloadUrls())
            }
            val recent = withContext(Dispatchers.IO) { searchHistory?.recent().orEmpty() }
            _state.value = _state.value.copy(
                watchlisted = saved.first,
                watchLater = saved.second,
                queued = saved.third,
                downloadPending = dl.first,
                // Sideloaded local files count as "downloaded": one set drives
                // the ✅ badges, the home tile and the offline auto-open alike.
                downloaded = dl.second,
                recentSearches = recent
            )
            // Car trip / flight: no network but saved videos — open the offline shelf.
            val offline = isOffline()
            setOffline(offline)
            if (offline && dl.second.isNotEmpty()) openDownloads()
        }
        refresh()
        syncWatchState()
        syncConfigState()
        // Requests stranded mid-check by an app death resume where they left off.
        kickDownloadChecker()
        // Approvals, finished downloads and local-library edits update the
        // badges (and the Downloads screen, if it's open) as they happen —
        // LocalLibrary rides the same change signal since it feeds the same shelf.
        viewModelScope.launch {
            DownloadEvents.changes.collect { refreshDownloadState() }
        }
        // The bar under the download the kid is watching arrive. Separate from
        // `changes` on purpose: this fires many times per file and must not
        // drag a store re-read along with it.
        viewModelScope.launch {
            DownloadEvents.progress.collect { _state.value = _state.value.copy(downloadProgress = it) }
        }
        // A parent's phone just granted time or changed the rules. Keyed
        // per-kid ViewModels all hear it; only the home actually on screen
        // says so, or the kid gets a pill from their sibling's screen.
        viewModelScope.launch {
            io.yosemitekids.app.data.KidNotices.messages.collect {
                if (uiActive) showNotice(it.text)
            }
        }
        // A TV can sit on the home screen for hours — poll for whitelist edits.
        // The period is SyncCadence's, beside the worker's backstop, because
        // the staleness bounds in HOW-IT-WORKS §5 are built from both.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(SyncCadence.IN_APP_MS)
                // Keyed per-kid ViewModels outlive a profile switch in the
                // activity's store; only the one on screen gets to poll.
                if (!uiActive) continue
                // Re-anchor the time pill wherever the kid is. refreshIfIdle
                // only rebuilds Home, and the pill is chrome on every page —
                // without this, a kid parked on You for an hour would ride an
                // hour-old anchor. This IS the authoritative cadence: the
                // seconds in between are interpolated, never re-read.
                val time = withContext(Dispatchers.IO) { screenTime() }
                armRestWake(time.kidState)
                _state.value = _state.value.withScreenTime(time)
                refreshIfIdle()
                syncWatchState()
                syncConfigState()
                syncIndex()
            }
        }
        // The deep crawl lives in IndexCrawlWorker (WorkManager) — it runs even
        // with the app closed, so no in-app loop here.
    }

    /** Shows the kid one transient line, replacing any previous one. */
    /** A screen's own transient line (voice search unavailable, and the like). */
    fun showNoticeExternal(text: String) = showNotice(text)

    private fun showNotice(text: String) {
        noticeJob?.cancel()
        _state.value = _state.value.copy(notice = text)
        noticeJob = viewModelScope.launch {
            kotlinx.coroutines.delay(5_000)
            _state.value = _state.value.copy(notice = null)
        }
    }

    /**
     * The offline shelf: finished downloads plus parent-sideloaded local files.
     * No screener/blocklist re-filtering here: everything on it was explicitly
     * approved (or added) by the parent, and it must work with no network.
     */
    fun openDownloads() {
        if (downloadStore == null && localLibrary == null) return
        viewModelScope.launch {
            val (videos, pending) = withContext(Dispatchers.IO) {
                visibleDownloads() to downloadStore?.pendingUrls().orEmpty()
            }
            rawVideos = videos
            feedHandle = null
            uploadsNextPage = null
            _state.value = _state.value.copy(
                screen = Screen.Downloads,
                loading = false,
                error = null,
                downloadPending = pending,
                downloaded = videos.map { it.url }.toSet(),
                videos = downloadItems()
            )
        }
    }

    private fun downloadItems(): List<VideoItem> =
        rawVideos.map { VideoItem(it, history.progress(it.url)?.fraction) }

    private fun refreshDownloadState() {
        if (downloadStore == null && localLibrary == null) return
        viewModelScope.launch {
            val (pending, downloads) = withContext(Dispatchers.IO) {
                downloadStore?.pendingUrls().orEmpty() to visibleDownloads()
            }
            _state.value = _state.value.copy(
                downloadPending = pending,
                downloaded = downloads.map { it.url }.toSet()
            )
            if (_state.value.screen == Screen.Downloads) {
                rawVideos = downloads
                _state.value = _state.value.copy(videos = downloadItems())
            }
        }
    }

    /**
     * Long-press on a Keep watching tile: mark the video fully watched so it
     * leaves the row (and the channel grids treat it like any finished video).
     */
    fun dismissKeepWatching(item: VideoItem) {
        viewModelScope.launch {
            // history.save commits (fsync) and the row rebuild reads every cache
            // file — both off-main.
            val keepWatching = withContext(Dispatchers.IO) {
                history.progress(item.video.url)?.let {
                    history.save(item.video.url, it.durationMs, it.durationMs)
                }
                keepWatchingRow()
            }
            _state.value = _state.value.copy(keepWatching = keepWatching)
            syncWatchState() // the dismissal propagates like any other watch progress
        }
    }

    /**
     * Hold menu: mark a video watched, or put it back. Unlike finishing one in
     * the player, this moves the tile to the Watched shelf straight away — the
     * kid asked for it, and a tile that stayed put would read as the tap having
     * missed.
     */
    fun toggleWatched(item: VideoItem) {
        val url = item.video.url
        viewModelScope.launch {
            // history.save commits (fsync) — off-main like every store write.
            val nowWatched = withContext(Dispatchers.IO) {
                val existing = history.progress(url)
                // save() ignores a zero duration, and a video that was never
                // opened has no stored one; the feed's own length covers that,
                // and a nominal second covers a live or unknown-length entry.
                val duration = existing?.durationMs?.takeIf { it > 0 }
                    ?: (item.video.durationSeconds * 1000).takeIf { it > 0 }
                    ?: 1_000L
                val watched = existing?.isFinished == true
                // Rewound, not deleted: a removal loses the next sync to any
                // device that still holds the entry, while 0/duration carries a
                // fresh timestamp and wins the merge everywhere.
                history.save(url, if (watched) 0L else duration, duration)
                !watched
            }
            finishedOnArrival[url] = nowWatched
            val channel = channelSource()
            if (channel != null) {
                publishChannel(channel)
                _state.value = _state.value.copy(
                    keepWatching = withContext(Dispatchers.IO) { keepWatchingRow() }
                )
            } else {
                // Every other shelf: same rebuild as returning from the player,
                // so the red bar (and Surprise's hiding of finished videos)
                // follows immediately.
                refreshProgress()
            }
            syncWatchState() // it propagates like any other watch progress
        }
    }

    fun goHome() {
        playlistParent = null
        rawVideos = emptyList()
        feedHandle = null
        uploadsNextPage = null
        finishedOnArrival.clear()
        gridTarget = 0
        gridFill = 0
        pagesThisPump = 0
        _state.value = _state.value.copy(
            screen = Screen.Home, videos = emptyList(), held = 0, loading = false, error = null,
            channelWatched = emptyList(), watchedTileAt = null, scrollTo = null,
            // Re-rank right away so a freshly opened channel climbs immediately.
            channels = sortByUsage(_state.value.channels, _state.value.favouriteChannels)
        )
        // Called synchronously from BackHandler — the rows re-read every source's
        // cache file, so they refresh off-main after the screen has switched.
        viewModelScope.launch {
            val (keepWatching, badges) = withContext(Dispatchers.IO) {
                keepWatchingRow() to computeNewBadges()
            }
            _state.value = _state.value.copy(keepWatching = keepWatching, newBadges = badges)
        }
    }
}

/**
 * The art a video card draws beside its channel's name, keyed by the name the
 * card has: the source's own (the parent's label, or YouTube's when there is
 * none) and, for a channel the parent relabelled, YouTube's name for it too.
 * Cards carry YouTube's name, so "Storytime with Ryan & Craig" drew a grey
 * "R" on every card of a channel whose tile showed its photo. A label wins
 * where the two names collide.
 */
internal fun channelAvatars(sources: List<Source>, youTubeNames: Map<String, String>): Map<String, String?> {
    val byLabel = sources.associate { it.name to it.avatarUrl }
    val byYouTube = sources.mapNotNull { s -> youTubeNames[s.id]?.let { it to s.avatarUrl } }.toMap()
    return byYouTube + byLabel
}
