package io.yosemitekids.app.ui

import io.yosemitekids.app.data.*

sealed interface Screen {
    data object Home : Screen
    /** Every channel as a grid — the "Show all" behind the home row (phone tabs). */
    data object Channels : Screen
    /** The search page before a query: field, mic, recent searches (phone tabs). */
    data object Search : Screen
    data class ChannelVideos(val source: Source) : Screen
    /**
     * One channel's finished videos, off the main grid. The only two-level
     * screen in the app — back returns to the channel, not home.
     */
    data class WatchedVideos(val source: Source) : Screen
    /** Every playlist a channel has, with its video count — behind the strip's "See all". */
    data class Playlists(val source: Source) : Screen
    /** Random mix across all whitelisted sources. */
    data object Surprise : Screen
    /** The kid's hearted videos ("Favorites" on screen). */
    data object Watchlist : Screen
    /** Videos the kid lined up for another day. */
    data object WatchLater : Screen
    /** Parent-approved videos stored on the device — the offline shelf. */
    data object Downloads : Screen
    /** The kid's lined-up videos for one sitting, in play order. */
    data object Queue : Screen
    /** Everything this kid has watched, across channels, newest first. */
    data object History : Screen
    /**
     * The kid's own tab: their avatar, then Favorites / Watch later / Up
     * next / History / Downloads as rows with "See all" into each shelf.
     */
    data object You : Screen
    /** Results of a whitelist-scoped search. */
    data class SearchResults(val query: String) : Screen
}

/** What an empty screen says when its surface declares no line of its own. */
internal const val NOTHING_HERE_YET = "Nothing here yet."

/**
 * The KidSurface each Screen draws, or null for one that is not a surface.
 *
 * An exhaustive `when`, so a new Screen is a decision rather than a silent
 * fall-through (as railStopFor argues). A lookup by class name would read
 * neater and would not survive minification. The ids are literals so guard
 * 111(f) can check each against the manifest.
 */
internal fun surfaceOf(screen: Screen): KidSurfaceDef? = when (screen) {
    Screen.Home -> KidSurface.surface("home")
    Screen.Channels -> KidSurface.surface("channels")
    Screen.Search -> KidSurface.surface("search-page")
    is Screen.ChannelVideos -> KidSurface.surface("channel")
    is Screen.WatchedVideos -> KidSurface.surface("watched-videos")
    is Screen.Playlists -> KidSurface.surface("playlists")
    Screen.Surprise -> KidSurface.surface("surprise")
    Screen.Watchlist -> KidSurface.surface("favorites")
    Screen.WatchLater -> KidSurface.surface("watch-later")
    // Not a surface on any face: KidSurface.NOT_A_SURFACE says why.
    Screen.Downloads -> null
    Screen.Queue -> KidSurface.surface("up-next")
    Screen.History -> KidSurface.surface("history")
    Screen.You -> KidSurface.surface("you")
    is Screen.SearchResults -> KidSurface.surface("search-results")
}

/**
 * The words an empty screen shows: its surface's emptyText, the one sentence
 * every face reads, or [NOTHING_HERE_YET] for a screen that declares none.
 */
internal fun emptyLineFor(screen: Screen): String =
    surfaceOf(screen)?.emptyText?.takeIf { it.isNotBlank() } ?: NOTHING_HERE_YET

/** A video plus its local watch progress (0..1), null if never watched. */

/** One row of the You tab: which shelf it previews, and its first few videos. */
data class YouShelf(val screen: Screen, val icon: String, val title: String, val items: List<VideoItem>)

/** One of the parent-picked playlists on a channel's page: the playlist and its first videos. */
data class PlaylistShelf(val playlist: PlaylistRef, val items: List<VideoItem>)

data class UiState(
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    /** A whitelist re-fetch is in flight (drives the pull-to-refresh spinner). */
    val refreshing: Boolean = false,
    /**
     * Settings are syncing with a paired device, or the search index is
     * crawling. Drives the ring round the avatar — the app did all of this
     * silently before, so a parent could not tell "it is coming" from "it did
     * not work".
     */
    val syncing: Boolean = false,
    val error: String? = null,
    val channels: List<Source> = emptyList(),
    /**
     * The home's shelves, in order, with their enabled flags — the one list
     * both form factors draw. It is state and not a hard-coded sequence of
     * composables so that the parent's home-screen builder, when it arrives,
     * is a change to this list and not a rewrite of the home.
     */
    val homeSections: List<HomeSection> = homeSections(emptyList()),
    /** The pinned hero's cards, already filtered to what this kid may see. */
    val pinned: List<PinnedItem<Source>> = emptyList(),
    /**
     * What each pinned card's play circle plays, by source id: the channel's
     * newest video this kid has not finished, else its newest
     * (KidHome.newestToPlay), through the kid's filter. A pin with no entry
     * has nothing to play yet, and its card draws no circle.
     */
    val pinnedNewest: Map<String, VideoItem> = emptyMap(),
    /**
     * How many channels this kid has, by the rule the browser counts with
     * (KidHome.standing / tally): its count is null until every channel has
     * its first page, and until then the rail and the Channels tab say how
     * many are still loading. Pinned channels count; the list is every channel.
     */
    val channelTally: KidHome.ChannelTally = KidHome.ChannelTally(shown = 0, waiting = 0),
    /** Tiles in [channels] not fetched yet: folded into "N more loading…", never drawn as tiles that then move. */
    val waitingIds: Set<String> = emptySet(),
    /** A parent pinned something, so the loading skeleton keeps the hero's place. */
    val heroExpected: Boolean = false,
    val screen: Screen = Screen.Home,
    val videos: List<VideoItem> = emptyList(),
    /**
     * Videos on this screen hidden by AI screening (awaiting a verdict or held
     * for parent review). Lets an all-held source explain itself instead of
     * rendering as inexplicably empty.
     */
    val held: Int = 0,
    /** Partially-watched videos, most recent first (home-screen resume row). */
    val keepWatching: List<VideoItem> = emptyList(),
    /**
     * The home feed: newest videos across every visible channel, interleaved
     * channel by channel (most-watched channels first), finished ones dropped.
     * Built from the per-channel caches, so it paints instantly.
     */
    val feed: List<VideoItem> = emptyList(),
    /** Channel name → avatar URL, for the small avatar on every video card. */
    val channelAvatars: Map<String, String?> = emptyMap(),
    /** The last few videos this kid watched, newest first — the TV home's History row. */
    val recentHistory: List<VideoItem> = emptyList(),
    /**
     * "More like what you watch" — unwatched videos matched against this kid's
     * own history on this device. Empty when the parent turned suggestions off,
     * and for a kid who hasn't watched anything yet.
     */
    val suggested: List<VideoItem> = emptyList(),
    /**
     * The open channel's playlists (its row above the grid), when the parent
     * chose the "By playlist" layout and the channel has any. Empty otherwise.
     */
    val channelPlaylists: List<io.yosemitekids.app.data.PlaylistRef> = emptyList(),
    /**
     * True from opening a channel until its playlist listing has answered,
     * either way. The row above the grid arrives a second after the page
     * paints, and a slot that is sometimes there reads as breakage (roadmap
     * 8C.2) - so while this is true the page draws the row's skeleton in the
     * row's own keys, and the real strip lands in a place that was already
     * there instead of pushing the grid down.
     */
    val channelPlaylistsPending: Boolean = false,
    /** The parent-picked playlists of the open channel, each with its first videos, as rows above the grid. */
    val playlistShelves: List<PlaylistShelf> = emptyList(),
    /** The You tab's rows (empty shelves are left out). */
    val youShelves: List<YouShelf> = emptyList(),
    /** The kid's channel sort in force (CHANNEL_ORDER_*, parent's default until they pick). */
    val channelSort: String = CHANNEL_ORDER_WATCHED,
    /** The kid's order for the home feed (VIDEO_FILTER_*). */
    val homeFilter: String = VIDEO_FILTER_NEW,
    /** The kid's order for channel pages (VIDEO_FILTER_*), the parent's layout as default. */
    val channelFilter: String = VIDEO_FILTER_NEW,
    /** The kid's order for search results ([SearchOrder]); relevance until they pick. */
    val searchOrder: String = SearchOrder.BEST,
    /** The parent's page size: videos a grid shows before "Show more"; null = all. */
    val pageSize: Int? = null,
    /** The parent's "show when a video came out" switch. */
    val showVideoAge: Boolean = false,
    /** The kid's last few searches, newest first — chips on the search page. */
    val recentSearches: List<String> = emptyList(),
    /** Source ids with uploads the kid hasn't seen yet. */
    val newBadges: Set<String> = emptySet(),
    /**
     * Source id → what its row on the Channels tab says beyond the name: how
     * many videos have landed since the kid last looked, and the newest one,
     * which is what the row's round play button plays and wears.
     *
     * Held in state rather than read at the call site because the answer is
     * that channel's cache file — a fifty-channel list must not do fifty disk
     * reads during composition.
     */
    val channelPreviews: Map<String, ChannelPreview> = emptyMap(),
    /** Video URLs the kid has hearted (drives the hold-menu row label). */
    val watchlisted: Set<String> = emptySet(),
    /** Channel URLs the kid has hearted: first in every channel order, and the hold-menu row label. */
    val favouriteChannels: Set<String> = emptySet(),
    /** The rows a parent added to this home (HomeRowKind): section id to its videos, and to its name. */
    val customRows: Map<String, List<VideoItem>> = emptyMap(),
    val customRowTitles: Map<String, String> = emptyMap(),
    /** Video URLs saved for another day (drives the hold-menu row label and the Watch later tile). */
    val watchLater: Set<String> = emptySet(),
    /** Video URLs lined up to play next (drives the hold-menu row label and the Up next tile). */
    val queued: Set<String> = emptySet(),
    /** Video URLs requested/approved/fetching — not yet playable offline (⏳). */
    val downloadPending: Set<String> = emptySet(),
    /** Video URLs fully on disk, playable without a network (✅). */
    val downloaded: Set<String> = emptySet(),
    /** Live-screening progress on the search screen; null when nothing is in flight. */
    val searchScreening: SearchScreening? = null,
    /** Transient kid-facing pill (e.g. a save request the deep check refused);
     *  cleared by the ViewModel after a few seconds. */
    val notice: String? = null,
    /**
     * Every rule that could stop playback, at normal drain, each with the
     * clock it counts on — the *authoritative* read behind the header's time
     * pill. Empty when no rule applies, and then there is no pill at all.
     *
     * Not a single number, because the chrome shows this value continuously
     * and re-reading [io.yosemitekids.app.data.SessionGuard] every second
     * would write to disk every second. `rememberTimeLeft` ages these
     * between reads instead, which needs to know which of them ticks on the
     * wall clock — see [io.yosemitekids.app.data.LimitKind].
     */
    val remaining: List<Remaining> = emptyList(),
    /**
     * The whole page's state: watching, or resting and why (bedtime, a
     * break, the day done, a pause), with its icon and when it lifts — from
     * `SessionGuard.kidState`, the device's half of the one `KidState.of`.
     */
    val kidState: KidState = KidState.Watching,
    /**
     * The blocked windows the parent set, straight from the store this device
     * enforces from — the row of pills on the You page names them.
     */
    val timeWindows: List<TimeWindow> = emptyList(),
    /** Minutes watched today on this device, and today's allowance (null = no limit). */
    val watchedTodayMin: Int = 0,
    val budgetTodayMin: Int? = null,
    /**
     * No network right now. Live: a callback in `MainActivity` sets it on
     * every connectivity change, so the You page's offline banner appears and
     * disappears with the Wi-Fi rather than reporting how things stood at launch.
     */
    val offline: Boolean = false,
    /** Downloaded video URL → bytes on disk, for the "channel · 142 MB" line. */
    val downloadSizes: Map<String, Long> = emptyMap(),
    /** The download in flight right now: video URL and its fraction (0..1). */
    val downloadProgress: Pair<String, Float>? = null,
    /**
     * The family has channels but every one is hidden from this kid right
     * now (held by screening, or all their videos blocked). Distinct from an
     * empty whitelist: the fix is on the parent's phone, not in adding channels.
     */
    val allHeld: Boolean = false,
    /**
     * This channel's finished videos, held out of [videos] so the unwatched
     * ones are the whole grid. Feeds the "Watched" tile and the screen behind
     * it; empty on every other screen.
     */
    val channelWatched: List<VideoItem> = emptyList(),
    /**
     * Where the channel page lands when the kid comes back out of its Watched
     * shelf, and — being null until the first page has published — the flag
     * that says whether that page has landed at all.
     *
     * It used to place a "Watched" TILE in the grid; the shelf is now a pill
     * in the Videos header, where the design puts it, so the number is only
     * ever 0 or null. Left as a position because the paging pump still asks
     * "has the first set landed" through it.
     */
    val watchedTileAt: Int? = null,
    /**
     * A one-shot instruction to put the grid at this item. The channel and its
     * Watched shelf share one grid, so without it the shelf would open at
     * whatever depth the channel was scrolled to. Cleared once obeyed.
     */
    val scrollTo: Int? = null
) {
    /** What would stop a play press right now (bedtime, break, budget), or null: the state's own sentence. */
    val blockReason: String? get() = kidState.say
}

/**
 * Unwatched first, finished last — the split behind the channel grid.
 *
 * [wasFinished] is deliberately a snapshot taken when the channel opened, not
 * a live lookup: a video the kid finishes and comes straight back from must
 * stay under their thumb, dimmed where they left it, and move on the next
 * visit. Half-watched videos count as unwatched — they're something to carry
 * on with, which is what the home screen's "Keep watching" row assumes too.
 */
internal fun splitWatched(
    items: List<VideoItem>,
    wasFinished: (VideoItem) -> Boolean
): Pair<List<VideoItem>, List<VideoItem>> =
    items.partition { !wasFinished(it) }

/**
 * The feed's shuffle-free mix: one from each list in turn (list order =
 * most-watched channel first), then the seconds, and so on, deduped by key
 * and capped. A kid sees every channel on the first screen instead of one
 * channel's whole page — pure, so the ViewModel's feed is unit-testable.
 */
internal fun <T> interleave(lists: List<List<T>>, max: Int, key: (T) -> Any): List<T> =
    KidHome.interleave(lists, max, key)

/**
 * This kid's watch history in the shape the shared shelf rules read.
 *
 * The one place `WatchProgress` — a SharedPreferences format — becomes
 * [KidHome.WatchPoint], a meaning. The hub's own history makes the same point
 * from a different store, and both then run the identical rule.
 */
internal fun WatchProgress.watchPoint(): KidHome.WatchPoint =
    KidHome.WatchPoint(fraction, lastWatchedAt, isFinished)

internal fun Map<String, WatchProgress>.watchPoints(): Map<String, KidHome.WatchPoint> =
    mapValues { (_, p) -> p.watchPoint() }

/**
 * The History shelf, drawn as [VideoItem]s — the rule itself is
 * [KidHome.history], shared with the browser.
 *
 * A wrapper rather than a call site everywhere, so `HistoryAndLayoutTest` keeps
 * testing the phone's actual path into the shared rule instead of testing the
 * shared rule twice.
 */
internal fun historyItems(
    history: Map<String, WatchProgress>,
    known: List<Video>,
    limit: Int
): List<VideoItem> =
    KidHome.history(history.watchPoints(), known, limit) { video, fraction ->
        VideoItem(video, fraction)
    }

/*
 * The sorts behind every chip a kid can press moved to :crawl (ui/KidOrder.kt),
 * because the browser draws the same chips - and a shuffle only agrees between
 * two faces if both are given the same seed. Same package, so nothing here had
 * to change an import; see that file for why it is :crawl and not :core.
 */

/**
 * Search hits handed to the AI screener in the current window. [done]/[total]
 * drives the progress bar; results append to the grid as verdicts land.
 * [beyondWindow] = matches past the screened window, screened as the kid scrolls.
 */
data class SearchScreening(val total: Int, val done: Int, val beyondWindow: Int)


// --- Suggestions ------------------------------------------------------------

/**
 * The tokenizer behind the suggestion score — [KidHome.titleKeywords], shared
 * with the browser, re-exported here because this is the name the phone's tests
 * and call sites already knew.
 *
 * The stopword list, the three-character floor and the recency weighting all
 * live in `:crawl` now. They moved together on purpose: a stoplist in `:app`
 * and a scorer in the hub would agree on the day they were written and
 * disagree on the first day somebody added "unboxing" to one of them.
 */
internal fun titleKeywords(title: String): Set<String> = KidHome.titleKeywords(title)

/**
 * "More like what you watch" for the phone and the television — the rule is
 * [KidHome.suggestions], shared with the browser, and this is only the shape
 * the app draws it in.
 *
 * [watchedTitles] must be newest-first.
 */
internal fun suggestionsFor(
    watchedTitles: List<String>,
    candidates: List<VideoItem>,
    channelAffinity: Map<String, Int>,
    limit: Int,
    perChannelCap: Int = 2
): List<VideoItem> = KidHome.suggestions(
    watchedTitles = watchedTitles,
    candidates = candidates,
    video = { it.video },
    channelAffinity = channelAffinity,
    limit = limit,
    perChannelCap = perChannelCap
)

/** How far back suggestions look. Beyond this the recency weight is noise anyway. */
internal const val SUGGEST_HISTORY_DEPTH = KidHome.SUGGEST_HISTORY_DEPTH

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
