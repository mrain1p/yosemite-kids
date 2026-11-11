package io.yosemitekids.app.ui

/**
 * Every kid-facing surface: which faces draw it, what decides its contents, and
 * where a child reaches it.
 *
 * **This is not documentation.** `scripts/check.ps1` and `scripts/check.sh` read
 * it and fail the build in both directions. Editing this file is therefore the
 * moment the "does the browser get this?" decision gets made, rather than
 * something that can be skipped — which is the whole argument
 * [io.yosemitekids.app.data.SettingsSurface] makes about the parent console,
 * one product surface along.
 *
 * ### The failure it was written for
 *
 * The web player shipped with four of the app's fourteen screens and nothing
 * complained. Not a test, not a guard, not a review: there was simply no list
 * of what a kid-facing product is made of, so "the browser has no History
 * screen" was indistinguishable from "the browser is finished". The owner found
 * it by asking, which is exactly how the `:core` Android-free rule was found
 * before guard 47 existed, and the same lesson applies — a rule stated only in
 * prose is a rule nobody is keeping.
 *
 * ### Keyed on surfaces, not on composables
 *
 * A `Screen` is too coarse and a composable is too fine. Half of what a child
 * uses is a *shelf inside* a screen — Favorites is a row on the You tab, not a
 * page — and `Screen.Watchlist` proves the point from the other end: it exists,
 * it is declared, and it is unreachable, because the tile that opened it has no
 * callers. A catalogue of `Screen`s would have promised the browser a page the
 * app does not actually have.
 *
 * So the unit is the thing a child can reach, whatever shape it is, and
 * [SurfaceKind] says which shape.
 *
 * ### The words live here
 *
 * [title] and [emptyText] are what a child reads, and both faces take them from
 * this file. That is what stops the two describing the same shelf differently —
 * which they already did: "Watch later" had two different empty states written
 * in two composables before this list existed.
 *
 * ### It lives in `:core`
 *
 * Both consumers must read the same list. In `:app` it would be invisible to
 * the hub; in `:hub`, invisible to the app. It sits in the `ui` package beside
 * [HomeSections] for the same reason that file gives: these names were already
 * `io.yosemitekids.app.ui`, and moving them to prove a point about directories
 * would churn every import in `:app`.
 */

/** Which faces draw a surface. */
enum class KidFace {
    /**
     * Phone and television only — usually because it needs a gesture, a remote,
     * or a device store the browser has not got. Requires a [KidSurfaceDef.why].
     */
    APP,

    /**
     * Browser only. Nothing qualifies yet; the value exists so a future
     * install-time affordance has somewhere to live rather than a comment.
     */
    WEB,

    /** The default expectation for anything a child can reach. */
    BOTH
}

/** What shape the surface is. */
enum class SurfaceKind {
    /** A destination a child navigates to: History, a channel page, Surprise. */
    SCREEN,

    /** A row inside one: Favorites on the You tab, Keep watching on the home. */
    SHELF,

    /** The hold menu. */
    DIALOG,

    /** Furniture: the header, the chip strip, the countdown pill. */
    CHROME
}

/**
 * A named number a surface is bounded by.
 *
 * Declared here because guard 61 forbids the browser page capping anything at
 * all, so every cap must be applied server-side by shared code. A cap in
 * `:app` that the hub does not read is a browser shelf that is silently a
 * different length, and nobody would report it as a bug.
 *
 * Guard 111 holds every face to it. Each cap is read as
 * `KidSurface.NAME.value` by the code that applies it. No file declares a
 * constant of the same name. A file that reads a cap does not also cut a list
 * at its bare number. A cap nobody reads fails too. Declare each one on a
 * single line, `val NAME = KidCap("NAME", n, "why")`: the guard reads that line.
 */
data class KidCap(val name: String, val value: Int, val why: String)

/**
 * One surface.
 *
 * [rules] is the load-bearing field. It names the `:core` and `:crawl`
 * functions that DECIDE this surface's contents, and guard 62 fails if any of
 * them cannot be found in those modules. A surface cannot therefore claim to
 * share a rule that is still stranded in `:app` — which is precisely the moment
 * the decision to extract it should be forced, rather than the moment somebody
 * copies it into the hub instead.
 */
data class KidSurfaceDef(
    /** Stable id. What the browser page branches on and the hub keys by. */
    val id: String,
    /** The words a child reads. One spelling, both faces. */
    val title: String,
    /**
     * The icon beside the title, where a surface has one: a name in
     * [IconSet], drawn by `YosemiteIcons.named` on the app and by
     * `--yk-icon-NAME` in the browser, so the heart on Favorites is one shape
     * on every face. Never an emoji: an emoji is a different picture in every
     * font a device ships (it was, on the phone, the TV and an iPad), and
     * emoji live only inside `KidWords` sentences. IconSetTest fails the
     * build on a name the set lacks.
     */
    val icon: String = "",
    /** What an empty one says. Blank for a surface that cannot be empty. */
    val emptyText: String = "",
    val kind: SurfaceKind,
    val face: KidFace = KidFace.BOTH,
    /** The `Screen` subtype in `:app`, or blank for a shelf inside one. */
    val screen: String = "",
    /** Fully-qualified `:core`/`:crawl` functions that decide the contents. */
    val rules: List<String> = emptyList(),
    /** The kid-origin route or `/home` field that carries it. Blank until it lands. */
    val route: String = "",
    val caps: List<KidCap> = emptyList(),
    /** False for a [KidFace.BOTH] surface the browser does not draw yet. */
    val webReady: Boolean = false,
    /**
     * Why this surface is not simply the same on every face.
     *
     * **Required** when [face] is not BOTH or [webReady] is false, because a
     * gap with no reason beside it cannot be told from an oversight.
     *
     * **Allowed, and encouraged, on a ready surface too** — for a deliberate
     * difference in *how* a face draws it. Those are legitimate: a remote needs
     * focus a finger does not, a browser cannot lock an iPad's screen, a
     * ten-foot card is bigger. What must not happen is a difference nobody
     * wrote down, which is indistinguishable from drift six months later.
     */
    val why: String = "",
    /**
     * Whether the television draws this surface. The phone and the television
     * are one APK and [KidFace.APP] means both, which is exactly how a
     * difference between them went unrecorded for years. False needs [tvWhy];
     * guard 62(g) prints what the television skips beside what the browser
     * lacks.
     */
    val onTv: Boolean = true,
    /**
     * How the television draws this differently, or why it does not draw it.
     * The television keeps its rail and its remote; a surface that adapts to
     * ten feet and a D-pad is consistent, not forked - but the adaptation is
     * a decision, and it is written here rather than in whoever last touched
     * the composable.
     */
    val tvWhy: String = ""
) {
    /** [emptyText]'s first sentence: what is not there. The browser sets it in bold. */
    val emptyHeadline: String
        get() = emptyText.indexOf(". ").let { if (it < 0) emptyText else emptyText.substring(0, it + 1) }

    /** The rest of [emptyText]: the gesture that fills the surface. Blank for a one-sentence line. */
    val emptyHint: String
        get() = emptyText.indexOf(". ").let { if (it < 0) "" else emptyText.substring(it + 2) }
}

object KidSurface {

    /** Rows a shelf previews before "See all". */
    val ROW_PREVIEW = KidCap("ROW_PREVIEW", 12, "a shelf is a glance; See all is the shelf")

    /** The History screen's ceiling. */
    val HISTORY_MAX = KidCap("HISTORY_MAX", 120, "far past what a child scrolls, and a bound on the join")

    /**
     * What SavedListStore keeps of a saved list (Favorites, Watch later,
     * hearted channels), newest first, on every face: the phone's files and
     * the hub's per-kid copies alike. The You tab shows the newest
     * [YOU_PAGE_MAX] of it.
     */
    val SAVED_MAX = KidCap("SAVED_MAX", 200, "a list a child curates by hand; past this it is a feed")

    /** Rows one You-tab shelf holds once it is unfolded. */
    val YOU_PAGE_MAX = KidCap("YOU_PAGE_MAX", 60, "a shelf unfolded in place, not a second screen")

    /** Up next's ceiling: QueueStore refuses an add past it, on the phone and on the hub alike. */
    val QUEUE_MAX = KidCap("QUEUE_MAX", 50, "enough for any bedtime; small enough that playing the queue is never an all-day marathon")

    /**
     * The You tab's shelves, in the order it draws them.
     *
     * Order lives here rather than in either renderer for the same reason
     * [HOME_SHELVES] does: the parent's shelf editor, when it lands, edits a
     * saved list against this catalogue, and a face holding its own order would
     * simply ignore what they saved.
     *
     * **Downloads is deliberately absent**, and its reason is in
     * [NOT_A_SURFACE] rather than here — a shelf the browser must never have is
     * not a shelf the browser is missing.
     */
    val YOU_SHELVES: List<String> = listOf("favorites", "watch-later", "up-next", "history")

    val surfaces: List<KidSurfaceDef> = listOf(
        KidSurfaceDef(
            id = "time-today",
            title = "Today",
            kind = SurfaceKind.CHROME,
            rules = listOf("Budget.today", "KidWords.timeLeft", "ScreenTime.remaining", "bindingRemaining"),
            face = KidFace.WEB,
            webReady = true,
            onTv = false,
            why = "Today's screen time as one bar: how long the rules allow, how much of " +
                "that a grown-up added, how much is gone. The phone and the television say " +
                "the same thing in words instead - the countdown pill and the time chip, " +
                "both from KidWords.timeLeft over the same seconds - because a bar is a " +
                "drawing you read at a glance and a pill is one you read while something " +
                "else is happening, and a child on a tablet is sitting still with the whole " +
                "page in front of them. Every number in it comes from Budget.today in :core, " +
                "including the fractions: a face that divided for itself would round " +
                "differently from the hub's own cut-off and draw a full bar while the video " +
                "was still playing. The parent's own faces draw their own bar from the same " +
                "arithmetic (SessionGuard.Snapshot on the phone, /api/state's today block on " +
                "the console), which is a parent's question - how much has this kid watched " +
                "today, on every screen - and deliberately a different number from the one a " +
                "child's own tablet shows under a per-device budget. The bar is always the day; " +
                "the one warning before a stop comes from the hub's `stop` instead, the first " +
                "rule that will end watching (ScreenTime.remaining), because a sitting or a " +
                "bedtime can end it before the day does. The pill beside the bar is the " +
                "phone's two-line chip - the amount over the clock it is on, \"15 min\" over " +
                "\"this sitting\" - drawn from the hub's `pill`, which is the binding rule " +
                "(bindingRemaining) in KidWords.timeLeft's pieces, so the browser names the " +
                "same clock the phone does without choosing between `stop` and `time` itself.",
            tvWhy = "The television has the time chip in the player's chrome and the rail has " +
                "no room for a bar; a ten-foot reading of a proportion is a shape nobody " +
                "walks across the room to check. TimeChip in Tiles.kt, amber at the same " +
                "KidWords.LOW_SECONDS the browser uses. The rail's time card says the same " +
                "KidWords.timeLeft words over the same binding rule: open, the phone pill's " +
                "amount over its clock; collapsed to its 56-unit square, the figure over its " +
                "unit (\"15\" over \"min\"), the most of the sentence that reads at ten feet in " +
                "that space, with the clock back the moment the rail opens and the whole " +
                "sentence for a screen reader either way."
        ),
        KidSurfaceDef(
            id = "time-block",
            title = "Videos off",
            kind = SurfaceKind.CHROME,
            rules = listOf("ScreenTime.decide", "KidWords.refusal", "KidWords.windowSpan", "KidState.of", "IconSet.cssUrl"),
            route = "/home",
            webReady = true,
            why = "What stops watching, said before the tap rather than under a video that just " +
                "stopped. The banner is the sentence a play press would meet right now - a pause, " +
                "a bedtime, a break, the day's end - from ScreenTime.decide and KidWords.refusal, " +
                "the call every face makes with the same three arguments, so a bedtime is one " +
                "sentence on the television and in the browser. The card lists the blocked times " +
                "in the household's clock spelling (KidWords.windowSpan), every window the rules " +
                "hold, because it describes the ordinary day and the banner describes now. A window " +
                "marked Allow listening blocks the television and the browser outright: neither can " +
                "play with the picture off, so neither has a sound-only mode for it to allow. While a " +
                "rule refuses, the whole home rests, from one KidState built by KidState.of on the " +
                "device and on the hub from the same refusal code: the banner is a neutral card " +
                "(the raised surface and an outline, never amber, which means a limit still running, " +
                "and never teal, which carries no meaning) with the state's icon from IconSet beside " +
                "the sentence whole; video cards dim to WATCHED_DIM_PERCENT; every ▶ that would play " +
                "hides. Channel tiles and the pinned hero stay lit, because browsing still works on a " +
                "break - the videos rest and the doors stay open. A page with a break that lifts " +
                "wakes itself when it does (the phone's view model, the browser's timer on " +
                "untilSeconds), so the banner does not outlast the rule. The card on You is the " +
                "schedule, headed \"Videos off\" (this title) with today's minutes beside it " +
                "(KidWords.usedToday), and its pills name both ends of every window.",
            tvWhy = "The banner rides the home on the television too, and the blocked-times card " +
                "is on You, as on the phone; both are the app's RestBanner and BlockedWindowsCard, " +
                "and the ten-foot home dims and hides its ▶ the same way. The rail's time card is " +
                "absent while resting, as the phone's pill is: a refusal is said in words, not counted."
        ),
        KidSurfaceDef(
            id = "picker",
            title = KidWords.WHO_IS_WATCHING,
            kind = SurfaceKind.SCREEN,
            rules = listOf("KidWords.letMeIn"),
            route = "/kids",
            webReady = true,
            why = "One row of faces, each KidGeometry.PICKER_FACE across on the kid's own colour, " +
                "PICKER_GAP apart, on every face. The browser lists only the children with a web " +
                "password, because /kid/kids answers anyone on the LAN before any credential; every " +
                "other child gets KidWords.letMeIn's sentence, which names no machine and is the " +
                "same whether or not anyone is missing, so it leaks no count. No minutes under a " +
                "face, for the same reason. A typed password where a device asks first for the " +
                "direction code (and offers the password after), because the code is a remote's " +
                "gesture and a tablet has a keyboard. The " +
                "faces are the system's emoji, where the APK bundles its own art for the avatars: " +
                "a browser has only the fonts the device ships. The door to a parent's settings is " +
                "a corner gear with a lock badge and \"Parents\" on the phone and the television " +
                "(ParentDoor), and absent from the browser on purpose: the console is another origin " +
                "(guard 58), and a child's tablet carries no door to it.",
            tvWhy = "The same row at ten feet, first focus on the first kid; the picked face is the " +
                "focused one, ringed by the focus highlight at the width the browser's picked ring " +
                "draws (KidGeometry.PICKER_RING). The door is the same corner gear, above the row " +
                "rather than under it, so the remote's Down from a kid lands nowhere and Up reaches " +
                "it. It opens on a held OK, not a press, because the television's settings screen " +
                "has no PIN (Settings.kt, isTv -> Stage.Editor) and a child who wanders onto it must " +
                "not land on the QR and the Update button."
        ),
        KidSurfaceDef(
            id = "home",
            title = "Home",
            kind = SurfaceKind.SCREEN,
            screen = "Home",
            rules = listOf("homeSections", "resolvePins", "KidHome.keepWatching", "KidHome.history", "KidHome.suggestions", "KidHome.interleave", "KidFilter", "KidHome.newestToPlay", "KidHome.standing"),
            route = "/home",
            webReady = true,
            why = "A pinned card's play circle plays the channel's newest video this child has not " +
                "finished (KidHome.newestToPlay, which the hub sends as pin.play) and the rest of the " +
                "card opens the channel, on every face. The browser's pinned card has the play disc " +
                "and no hold: a pin's heart lives on its channel tile. The feed below is one card a row under " +
                "KidGeometry.FEED_ONE_UP_BELOW and tiles at least FEED_MIN_WIDTH wide above it, on the " +
                "phone and in the browser alike; the browser's rule is generated into kid-tokens.css, " +
                "because a media query cannot read a custom property.",
            tvWhy = "Same shelves, same order (homeSections), drawn as a LazyColumn with the feed " +
                "three across beside the rail, where the phone draws one LazyVerticalGrid and the " +
                "hero is a static row rather than a carousel: a D-pad walks rows, a thumb scrolls a " +
                "grid. HomeShelves.kt, GridPage vs ColumnPage. OK on a pinned card plays the " +
                "channel's newest video, because the card shows the circle and a second focus stop " +
                "inside a card is the wrong shape for a D-pad; holding OK opens the channel's hold " +
                "menu led by \"See all of <name>\", so hold means \"menu\" on every television tile. " +
                "The hero takes first focus, so one OK on arrival plays the parent's first pick, " +
                "which is deliberate. The column settles a whole shelf - its rule, heading and row - " +
                "at the top of the page on every Down (TvShelfSnap, TvScroll.kt), so a shelf above " +
                "the focus is whole or gone, never cut through its art; the header rides with the " +
                "first shelf."
        ),
        KidSurfaceDef(
            id = "channel",
            title = "Channel",
            kind = SurfaceKind.SCREEN,
            screen = "ChannelVideos",
            rules = listOf("SafeText.forKids", "KidFilter"),
            route = "/channel",
            webReady = true,
            why = "The phone and the television open a channel on its block: the art and name, then " +
                "the action cards (channelActions: Newest, Favorite when the kid has hearted a video " +
                "here, Surprise), the cards that are there together from the row's start and a missing " +
                "one's slot at the end, never a hole between two. The browser's channel page has no " +
                "action cards yet - a gap, not a design (ROADMAP 10.11).",
            tvWhy = "The same block and the same action cards, beside the channel's name rather than " +
                "under it because the television has the width. The opening focus is the first card " +
                "(TvOpeningFocus), so OK on arrival plays the newest video and the rail is one Left away."
        ),
        KidSurfaceDef(
            id = "search-results",
            title = "Search",
            emptyText = "Nothing with that name in your channels. Try another word.",
            kind = SurfaceKind.SCREEN,
            screen = "SearchResults",
            rules = listOf("SearchRank.rank", "SearchRank.terms", "ChannelIndex.search", "KidHome.channelAffinity", "KidFilter"),
            route = "/search",
            webReady = true
        ),
        KidSurfaceDef(
            id = "player",
            title = "Now playing",
            kind = SurfaceKind.SCREEN,
            rules = listOf("KidHome.FINISHED_FRACTION", "KidHome.channelAfter"),
            route = "/media",
            webReady = true,
            why = "HD is two tracks merged at playback. The app merges them in ExoPlayer; the browser " +
                "plays the manifest /kid/dash writes (HubDash) through dash.js, every segment through " +
                "/kid/media and its per-chunk gate, and falls back to the muxed 360p stream on any error. " +
                "One video, three faces, one gate. When it ends, the autoplay rule is one rule on every " +
                "face: with the parent's autoplay on, the channel's next unwatched video " +
                "(KidHome.channelAfter), never from a parent's playlist, behind the same countdown card " +
                "in KidWords' words. Up next is a recorded difference: the browser plays its head after " +
                "any video (HubKidHome.nextAfter), the phone and the television only within a lineup " +
                "started from Up next. The phone's picture-in-picture window, which no other face has, " +
                "keeps its own rule (PlayerPip): nobody may be watching a corner, so nothing new is lined " +
                "up there - the channel's autoplay waits for full screen, only the child's own Up next " +
                "steps on, and the end of it closes the window. The window carries pause and close; " +
                "settings, the who's-watching picker and the profile hub end it as they open (YieldPip), " +
                "and a hold menu does not, so a child keeps watching small while choosing. Until its " +
                "first frame a video is its own poster on every face: the phone and the television draw " +
                "it with the title under the spinner (LoadingPoster), for each video of a lineup too, and " +
                "the browser hands it to the <video> as its poster. Each takes only a poster it already " +
                "holds (the image cache; the posters the page asked for), so the wait never adds a request " +
                "to YouTube's image host.",
            tvWhy = "The stage only: no portrait scaffold, no picture-in-picture, no gestures, and " +
                "the transport is the remote's keys (PlayerActivity.onKeyDown) with a state glyph " +
                "in place of the phone's overlay. The end card, the countdown and every refusal " +
                "read the same (KidWords)."
        ),

        // --- declared before the browser drew them; it draws every one now ---

        KidSurfaceDef(
            id = "history",
            title = "History",
            icon = "history",
            emptyText = "Nothing watched yet. Whatever you watch shows up here.",
            kind = SurfaceKind.SCREEN,
            screen = "History",
            rules = listOf("KidHome.history"),
            route = "/you",
            caps = listOf(HISTORY_MAX, YOU_PAGE_MAX),
            webReady = true,
            why = "A DELIBERATE DIFFERENCE, recorded rather than hidden. On the phone this is a " +
                "SCREEN: the You tab's See all opens Screen.History and back returns. In the " +
                "browser it unfolds in place inside the You tab instead. Same rows and order; " +
                "a different cap and a different navigation. The phone's tab holds YOU_PAGE_MAX " +
                "(60) and its History screen HISTORY_MAX (120); the browser unfolds the tab's 60 " +
                "in place. In place because a second page for a row a child " +
                "reached in one tap is a back button a five-year-old has to find, and a browser " +
                "back button already means something else to them (it leaves the app). The " +
                "rows converge too: devices and the hub trade them on /watchstate, the newer " +
                "stamp winning per video, and the hub keeps its newest 300 " +
                "(WatchStateWire.HISTORY_PER_KID)."
        ),
        KidSurfaceDef(
            id = "you",
            title = "You",
            kind = SurfaceKind.SCREEN,
            screen = "You",
            rules = listOf("KidHome.history"),
            route = "/you",
            caps = listOf(ROW_PREVIEW, YOU_PAGE_MAX),
            webReady = true,
            why = "No chip strip on any face: the phone removed its four shelf chips as noise " +
                "(YouScreen) and the browser followed; each shelf header's See all is the control, " +
                "in the place it acts on. The blocked-times card leads, where the phone's " +
                "BlockedWindowsCard sits.",
            tvWhy = "Reached from the rail (TvNavRail.RailStop) rather than a bottom tab; the " +
                "shelves and their order are YOU_SHELVES on every face."
        ),
        KidSurfaceDef(
            id = "favorites",
            title = "Favorites",
            icon = "favorite",
            emptyText = "Nothing here yet. Hold a video and pick Add to Favorites.",
            kind = SurfaceKind.SHELF,
            screen = "Watchlist",
            rules = listOf("SavedListStore.merge"),
            route = "/list",
            caps = listOf(SAVED_MAX, YOU_PAGE_MAX),
            webReady = true,
            why = "Travels on every face. A phone and a television trade it through WatchSync; " +
                "the hub is a peer on the same wire (/watchstate, HubWatchState, WatchStateWire), " +
                "so a browser's hearts and a television's meet in SavedListStore.merge, the one " +
                "merge: the latest event per video wins, and tombstones and the floor travel. A " +
                "television reaches the hub on its own sweep (ConfigSync); a phone reaches every " +
                "peer while it is open. NOT a bespoke kid-origin write, which would have " +
                "satisfied every existing guard while quietly creating a second merge (guard 102)."
        ),
        KidSurfaceDef(
            id = "watch-later",
            title = "Watch later",
            icon = "watch-later",
            emptyText = "Nothing saved for later. Hold a video and pick Add to Watch later.",
            kind = SurfaceKind.SHELF,
            screen = "WatchLater",
            rules = listOf("SavedListStore.merge"),
            route = "/list",
            caps = listOf(SAVED_MAX, YOU_PAGE_MAX),
            webReady = true,
            why = "Travels like favorites, on the same wire and through the same merge - see that entry."
        ),
        KidSurfaceDef(
            id = "up-next",
            title = "Up next",
            icon = "up-next",
            emptyText = "Nothing lined up. Hold a video and pick Add to Up next.",
            kind = SurfaceKind.SHELF,
            screen = "Queue",
            rules = listOf("QueueStore.moved"),
            route = "/list",
            caps = listOf(QUEUE_MAX),
            webReady = true,
            why = "Device-local on BOTH faces, and here that is a design rather than a gap: a " +
                "queue is tonight, on this screen. The phone has never synced it either."
        ),
        KidSurfaceDef(
            id = "hold-menu",
            title = "What would you like to do?",
            kind = SurfaceKind.DIALOG,
            route = "/list",
            webReady = true,
            why = "The three lists come in YOU_SHELVES order on every face - Favorites, Watch later, " +
                "Up next - and Favorites is the primary row, filled; the video's poster sits above " +
                "its title. The phone draws KidDialog at KidGeometry.DIALOG_RADIUS and the browser's " +
                "sheet rounds its top corners by the same number.",
            tvWhy = "Opened by holding OK on the remote (FocusHighlight's hold helper) where a " +
                "finger long-presses; the rows and their words are the same. Square on the " +
                "television (KidDialog): its focus ring is a hard rectangle, and a rounded " +
                "container leaves the ring cutting the corner of the top row."
        ),
        KidSurfaceDef(
            id = "channel-hold-menu",
            title = "Favourite channel?",
            kind = SurfaceKind.DIALOG,
            route = "/list",
            rules = listOf("orderChannels"),
            webReady = true,
            why = "One row, the heart: a favourite channel floats to the front of every channel " +
                "order through orderChannels in :crawl, and that is all it does. The list is the " +
                "phone's SavedListStore.CHANNELS and the hub's per-kid copy of the same store, and it " +
                "travels with the other hearts.",
            tvWhy = "Opened by holding OK on a channel tile (dpadLongPress) where a finger long-presses."
        ),
        KidSurfaceDef(
            id = "channels",
            title = "Channels",
            kind = SurfaceKind.SCREEN,
            screen = "Channels",
            rules = listOf("orderChannels", "KidHome.standing", "channelInitial"),
            route = "/channels",
            webReady = true,
            why = "Two of the app's six sorts are absent and that is deliberate: Most watched needs open counts the hub does not keep, and Just added needs the phone's first-seen ledger. Latest video arrived with 1.9.0, when the index started keeping publishedAt (roadmap 2M). SearchOrder set the precedent - a chip that sorts by an all-equal key is worse than no chip. " +
                "Which channels a child has is KidHome.standing on every face: a channel whose every " +
                "row is ruled out leaves the list, one not fetched (or crawled) yet or waiting on " +
                "screening is \"N more loading…\" at the end of the list (KidWords.moreLoading), and " +
                "\"N channels\" is every channel this child can see, pinned ones included, said only " +
                "once nothing is still settling (KidHome.tally) - so the number never moves. The " +
                "pinned row repeats channels the list also holds, on every face, because the list " +
                "is every channel. Square art on every face, and a channel with no picture wears " +
                "channelInitial on its square rather than a blank one. The browser draws the grid " +
                "at every width (the television's TvChannelsGrid shape), where the phone lists " +
                "rounded tiles with shelves, because a tablet is the browser's common case and a " +
                "grid fills it. The Surprise card leads the tab on every face.",
            tvWhy = "A rail stop rather than a bottom tab, and a grid of large tiles for ten feet " +
                "(TvChannelsGrid) where the phone lists rounded tiles with shelves " +
                "(PhoneChannelsList). Same channels, same orderChannels. The sort chips and the " +
                "Pinned row ride with the grid's first row, so the opening focus on Surprise me " +
                "keeps them on screen."
        ),
        KidSurfaceDef(
            id = "search-page",
            title = "Search",
            kind = SurfaceKind.SCREEN,
            screen = "Search",
            route = "/search",
            rules = listOf("RecentSearches", "SearchOrder"),
            webReady = true,
            why = "The page BEFORE a query: recent searches and the order chips. The phone keeps a " +
                "kid's recents on the device (SearchHistoryStore) and the browser's live on the " +
                "hub per kid (HubKidSearches), both through RecentSearches in :core; the chips are " +
                "SearchOrder.label on every face. The browser searches as you type, so a search " +
                "joins the recents only when Enter or a chip says the child meant it. Reached from a " +
                "header button on the phone and in the browser, because search is a task, not a " +
                "place; the box shows only on the search page and its results. Recents stay with " +
                "the face that made them and never ride /watchstate: eight strings with no stamps " +
                "have no merge that keeps a child's x real, and the x is the one thing a child may " +
                "delete.",
            tvWhy = "A rail stop with the system's on-screen keyboard; the phone has the mic. Same " +
                "recents, same SearchOrder."
        ),
        KidSurfaceDef(
            id = "surprise",
            title = "Surprise me",
            kind = SurfaceKind.SCREEN,
            screen = "Surprise",
            route = "/surprise",
            rules = listOf("surpriseMix", "KidFilter"),
            webReady = true,
            why = "Seeded on both faces, so a mix holds still for a sitting. The faces share the " +
                "rule, not the mix: a device draws from its own cached pages and the browser from " +
                "the whole index. Reached from the card that leads the Channels tab on the phone and " +
                "in the browser, worded by KidWords.SURPRISE_LINE.",
            tvWhy = "The first cell of the channels grid, so the d-pad never leaves the grid to find it."
        ),
        KidSurfaceDef(
            id = "kid-corner",
            title = KidWords.THEME_HEADING,
            kind = SurfaceKind.DIALOG,
            rules = listOf("KidWords.themeLabel"),
            route = "/home",
            webReady = true,
            why = "Behind the kid's face in the header on both faces, and the theme is per viewer " +
                "on both (KidPrefs on a device, localStorage in a browser), with KidWords.THEMES' " +
                "three looks and labels. The phone's ProfileHub also switches who is watching, " +
                "restyles the avatar and opens the locked parent settings; the browser's carries " +
                "the theme only, because a browser is let in for one child by a grown-up's QR or " +
                "that child's password, and parent settings are the console, which a child's page " +
                "must never reach (guards 57 and 59).",
            tvWhy = "The avatar opens the same rows as a dialog in the middle of the screen " +
                "(ProfileHubDialog) instead of a sheet, plain focusable buttons a remote walks."
        ),
        KidSurfaceDef(
            id = "playlists",
            title = "Playlists",
            kind = SurfaceKind.SCREEN,
            screen = "Playlists",
            route = "/playlists",
            rules = listOf("PlaylistCrawlRun"),
            webReady = true,
            why = "The phone lists a channel's playlists live when its page opens; the hub carries no " +
                "live extraction on the kid's path, so the crawl indexes them (PlaylistCrawlRun: the " +
                "first twenty, the first page of each; a listing re-taken weekly or when page 1 moves, " +
                "a playlist re-read when its count moves) and the strip, See all and a " +
                "playlist's page draw from the index. A kid sees exactly the rows the channel page " +
                "would, and the parent-picked rows above the grid (playlistShelves) are the same " +
                "three rules - picks first, Shorts dropped, finished dropped - answered by the hub."
        ),
        KidSurfaceDef(
            id = "watched-videos",
            title = "Watched",
            emptyText = "Nothing watched here yet. Videos you watch to the end show up here.",
            kind = SurfaceKind.SCREEN,
            screen = "WatchedVideos",
            rules = listOf("KidHome.FINISHED_FRACTION", "orderByWatched"),
            route = "/channel",
            webReady = true,
            why = "A channel's finished videos - the app's only two-level screen. The browser asks " +
                "/channel?watched=1 and the hub answers with the phone's own orderByWatched; what " +
                "counts as finished is the hub's verdict per row, never the page's."
        )
    )

    /**
     * `Screen` subtypes with no browser equivalent, and the reason.
     *
     * A refusal with no reason beside it is indistinguishable from an omission,
     * which is the whole argument `SettingsSurface.NOT_A_CONTROL` makes.
     */
    val NOT_A_SURFACE: Map<String, String> = mapOf(
        "Downloads" to
            "Out of scope in every form. A cached video keeps playing after a parent blocks it, " +
            "which is the exact failure /media's per-chunk mayPlay gate and no-store exist to " +
            "prevent. The app already hides this shelf when empty, so a browser that never has " +
            "one is consistent with the app rather than a special case."
    )

    private val byId = surfaces.associateBy { it.id }

    /**
     * One surface by id, or a loud failure.
     *
     * Throws rather than returning null on purpose: the caller is about to draw
     * something, and a blank title on a child's screen is the failure this whole
     * file exists to make impossible. Guard 111(f) checks every literal id handed
     * to it against this list, so the throw is a backstop and not the mechanism.
     */
    fun surface(id: String): KidSurfaceDef =
        byId[id] ?: error("no kid surface called \"$id\" — see KidSurface")


    /**
     * What the television draws: everything the app draws, less what
     * [KidSurfaceDef.onTv] rules out. TvNavRail draws a stop only for a
     * surface in this list (tvRailStops), so onTv = false takes a destination
     * off the rail here rather than in a composable.
     */
    fun forTv(): List<KidSurfaceDef> =
        surfaces.filter { it.face != KidFace.WEB && it.onTv }
}
