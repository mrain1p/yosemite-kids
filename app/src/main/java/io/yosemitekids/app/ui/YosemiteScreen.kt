package io.yosemitekids.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.yosemitekids.app.data.*

/**
 * TV D-pad scrolling: the default bring-into-view spec scrolls only when the
 * focused item reaches the container's edge, so the grid sits still and then
 * lurches a whole row at once. This pivot spec instead keeps the focused item
 * anchored ~30% from the leading edge and animates every step — steady, smooth
 * motion (the same approach as Compose's TV libraries).
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal class TvPivotBringIntoView(
    /** Where the focused item's leading edge settles, as a fraction of the container. */
    private val pivot: Float
) : androidx.compose.foundation.gestures.BringIntoViewSpec {

    // Spring, not tween: holding the D-pad interrupts the animation on every
    // step, and a tween restarts from zero velocity each time (a pulsing,
    // stop-start feel). A no-bounce spring carries its velocity into the new
    // target, so held-key scrolling glides at a steady rate — the Netflix feel.
    override val scrollAnimationSpec: androidx.compose.animation.core.AnimationSpec<Float> =
        TV_SCROLL_SPRING

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val target = pivot * containerSize
        val leadingEdge = if (size <= containerSize && containerSize - target < size) {
            containerSize - size // near the end: don't overscroll past the content
        } else target
        return offset - leadingEdge
    }
}

/**
 * Vertical browsing where a page does not snap by the shelf (TvScroll.kt): the
 * focused row settles a quarter down the screen. The root default, for the
 * Search page and anything outside a TvSnapContainer.
 */
private val TvColumnPivot = TvPivotBringIntoView(0.25f)

/**
 * Inside a row: the focused tile stays pinned left-of-center. Not tighter than
 * this: with the pivot hugging the left edge there are no composed tiles to the
 * left of focus, so a held LEFT press must compose each tile inside the ~50ms
 * key-repeat window — which the TV can't do, making left-hold stutter while
 * right-hold (90% of the row pre-composed) glides. 25% keeps a runway on both sides.
 */
internal val TvRowPivot = TvPivotBringIntoView(0.25f)

/**
 * Something the kid can act on when a load fails: a face, a plain line, a
 * button. The raw message is still there for the parent, small, because
 * "tell a parent" only helps if the parent then has something to read.
 */
@Composable
private fun FriendlyError(detail: String?, onRetry: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().padding(24.dp)
    ) {
        Text(
            "😕",
            fontSize = androidx.compose.ui.unit.TextUnit(64f, androidx.compose.ui.unit.TextUnitType.Sp)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "Hmm, something didn't work.",
            style = MaterialTheme.typography.headlineSmall.copy(
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold
            )
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Is the Wi-Fi on? Try again, or tell a parent.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onRetry,
            modifier = Modifier.focusRequester(focus).tvFocusHighlight().height(52.dp)
        ) { Text("🔄  Try again", style = MaterialTheme.typography.titleMedium) }
        if (!detail.isNullOrBlank()) {
            Spacer(Modifier.height(24.dp))
            Text(
                // The build is part of the message: "which version is this
                // TV on?" is the first question when a photo of this arrives.
                "For the grown-ups: $detail · Yosemite Kids " +
                    "${io.yosemitekids.app.BuildConfig.VERSION_NAME} (${io.yosemitekids.app.BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 3
            )
        }
    }
}

/**
 * The phone's bottom tabs: Home, Channels, You — three places. Search is a
 * task, not a place, so it lives as an icon in every header instead. "You"
 * wears the kid's own avatar.
 */
private enum class Tab(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Home("Home", YosemiteIcons.Home),
    Channels("Channels", YosemiteIcons.Channels),
    You("You", YosemiteIcons.Person)
}

private fun tabFor(screen: Screen): Tab? = when (screen) {
    Screen.Home -> Tab.Home
    Screen.Channels, Screen.Surprise, is Screen.ChannelVideos, is Screen.WatchedVideos,
    is Screen.Playlists -> Tab.Channels
    Screen.You, Screen.Watchlist, Screen.WatchLater, Screen.Queue, Screen.Downloads, Screen.History -> Tab.You
    Screen.Search, is Screen.SearchResults -> null
}

/** Screens that are a tab's own root: no back arrow, the tab is the way around. */
private fun isTabRoot(screen: Screen): Boolean =
    screen == Screen.Home || screen == Screen.Channels || screen == Screen.You

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun YosemiteScreen(
    vm: MainViewModel,
    onOpenSettings: () -> Unit,
    /** Who this home screen belongs to; null before profiles exist. */
    activeProfile: io.yosemitekids.app.data.Profile? = null,
    /** Non-null on shared devices with 2+ kids: header avatar re-opens the picker. */
    onSwitchProfile: (() -> Unit)? = null,
    /** The kid restyled themselves (avatar, colour): persist it for this kid. Null = not editable here. */
    onChangeLook: ((avatar: String, colorArgb: Long) -> Unit)? = null,
    /** The kid's theme pick and the setter behind the hub's chips. */
    theme: String = THEME_DARK,
    onTheme: ((String) -> Unit)? = null,
    /** Starts the Up next queue from this position in the visible lineup. */
    onPlayQueue: (Int) -> Unit = {},
    onPlay: (VideoItem) -> Unit
) {
    val state by vm.state.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val isTv = LocalFormFactor.current.isTv
    val phone = !isTv

    // ONE live time-left value for the whole app's chrome, made here and
    // handed down unread — the phone's top bar on every tab, and the
    // television's rail card when that lands. Two tickers would drift by a
    // second and a kid would see two different numbers on one screen. See
    // TimeLeft.kt for why this is interpolated rather than polled.
    // A player floating in its corner window over this page is spending the
    // sitting: the pill ages with it, and the moment it stops (paused, closed,
    // expanded) the page re-reads, since no return from the player will.
    val floating by PlayerActivity.floatingPlayback
    val timeLeft = rememberTimeLeft(state.remaining, blocked = state.kidState.resting, playingBehind = floating)
    var wasFloating by remember { mutableStateOf(false) }
    LaunchedEffect(floating) {
        if (wasFloating && !floating) vm.refreshProgress()
        wasFloating = floating
    }

    // The kid's corner behind the header avatar, and the look editor it (and
    // the You tab) opens. Both are dialogs, so they sit over any screen.
    var hubOpen by remember { mutableStateOf(false) }
    var lookOpen by remember { mutableStateOf(false) }
    val lookEditable = onChangeLook != null && activeProfile != null
    if (hubOpen) {
        val onSwitch = onSwitchProfile?.let { switch -> { hubOpen = false; switch() } }
        val onLook: (() -> Unit)? = if (lookEditable) { { hubOpen = false; lookOpen = true } } else null
        val onSettings = { hubOpen = false; onOpenSettings() }
        // A sheet under a thumb, a dialog under a remote.
        if (isTv) ProfileHubDialog(activeProfile, onSwitch, onLook, onSettings, { hubOpen = false }, theme, onTheme)
        else ProfileHubSheet(
            activeProfile, onSwitch, onLook, onSettings, { hubOpen = false }, theme, onTheme,
            onRefresh = { vm.refresh(userInitiated = true); vm.syncConfigState() },
            busy = vm.state.value.refreshing || vm.state.value.syncing
        )
    }
    if (lookOpen && activeProfile != null && onChangeLook != null) {
        LookDialog(
            profile = activeProfile,
            onDone = { avatar, color -> lookOpen = false; onChangeLook(avatar, color) },
            onDismiss = { lookOpen = false }
        )
    }
    val openHub: () -> Unit = { hubOpen = true }

    // The Watched shelf is the app's only second level: back there means back
    // to the channel it belongs to, not all the way out to home.
    BackHandler(enabled = state.screen != Screen.Home) {
        vm.goBack()
    }

    // Coming back from the player: re-read progress so bars/filters update.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    vm.refreshProgress()
                    // Fresh progress after watching — share it with paired devices.
                    vm.syncWatchState()
                    // The player's pre-play deep check may have blocked the very
                    // video the kid just pressed — it must not still be on the
                    // shelf they land back on.
                    vm.reapplyScreening()
                    // The kid tapped the channel avatar in the player.
                    PlayerRequests.openChannel?.let { name ->
                        PlayerRequests.openChannel = null
                        android.util.Log.i("YosemiteKids", "player asked for channel \"$name\"")
                        vm.openChannelByName(name)
                    }
                }
                // App returned to foreground: pick up any whitelist edits.
                Lifecycle.Event.ON_START -> vm.refreshIfIdle()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // The feed's hold menu lives here: the feed cards are not inside a
    // VideoGrid, so they borrow the same menu with the same actions.
    // A held channel tile: one row, the heart. Its own state beside the
    // video menu's because a channel is not a video and the rows differ.
    var channelMenuFor by remember { mutableStateOf<io.yosemitekids.app.data.Source?>(null) }
    // Held on a pinned card, the menu leads with the way into the channel:
    // there OK and the circle play its newest video instead.
    var channelMenuOpens by remember { mutableStateOf(false) }
    channelMenuFor?.let { source ->
        ChannelActionMenu(
            source = source,
            isFavourite = source.url in state.favouriteChannels,
            onToggleFavourite = vm::toggleFavouriteChannel,
            onDismiss = { channelMenuFor = null },
            onOpen = if (channelMenuOpens) { src -> vm.openChannel(src) } else null
        )
    }
    var feedMenuFor by remember { mutableStateOf<VideoItem?>(null) }
    feedMenuFor?.let { item ->
        VideoActionMenu(
            item = item,
            watchlisted = state.watchlisted, onToggleWatchlist = vm::toggleWatchlist,
            watchLater = state.watchLater, onToggleWatchLater = vm::toggleWatchLater,
            queued = state.queued, onToggleQueue = vm::toggleQueue,
            onToggleWatched = vm::toggleWatched,
            downloadPending = state.downloadPending, downloaded = state.downloaded,
            onToggleDownload = if (isTv) null else vm::toggleDownload,
            castTargets = if (isTv) emptyList() else vm.castTargets(), onCast = vm::castTo,
            onDismiss = { feedMenuFor = null }
        )
    }

    // Transparent Surface over the backdrop: the wash *is* the background on
    // "My colour", and a Surface painting its own would cover it.
    Surface(
        modifier = Modifier.fillMaxSize().kidBackdrop(),
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
        CompositionLocalProvider(
            androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides
                if (isTv) TvColumnPivot
                else androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current,
            // No touch on TV → the overscroll stretch shader is pure render cost
            // at every list edge. Off.
            androidx.compose.foundation.LocalOverscrollConfiguration provides
                if (isTv) null
                else androidx.compose.foundation.LocalOverscrollConfiguration.current,
            // The parent's "show when a video came out" switch, read by every
            // tile that draws a meta line.
            LocalShowVideoAge provides state.showVideoAge
        ) {
        Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
        // The television's chrome: one rail down the left edge, on every page.
        // Hidden while the whitelist is empty, exactly as the phone's tab bar
        // is — a fresh install shows the first-run screen and nothing else,
        // and a rail framing it with four dead destinations is worse than no
        // rail at all.
        val railShown = isTv && state.channels.isNotEmpty()
        // Two facts decide the width, and the second one is not obvious.
        //
        //  * The remote is in the rail: the design's own rule, and what the
        //    kid is looking at while they choose where to go.
        //  * The remote has not been touched yet. "Starts expanded" is
        //    otherwise unreachable: the home's shelves request focus into
        //    content within ~150 ms of composition (see TvHomeColumn's retry
        //    loop), so a rail that only watched focus would collapse before
        //    anybody pressed anything and its default state would never be
        //    seen by a human being. So it opens, and the first key of the
        //    session — whatever it is — closes it.
        var railFocused by remember { mutableStateOf(false) }
        var remoteUsed by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier.fillMaxSize().then(
                if (!railShown) Modifier
                else Modifier.onPreviewKeyEvent { event ->
                    // Observes; never consumes. The held-scroll throttles live
                    // below this in the tree and previews run root-first, so
                    // swallowing anything here would break them.
                    if (event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) {
                        remoteUsed = true
                    }
                    false
                }
            )
        ) {
        if (railShown) TvNavRail(
            current = railStopFor(state.screen),
            kidName = activeProfile?.name,
            // The same State the phone's top bar gets, made once above. Not a
            // second read: two tickers drift a second apart.
            timeLeft = timeLeft,
            expanded = railFocused || !remoteUsed,
            onFocusChange = { railFocused = it },
            onStop = { stop ->
                when (stop) {
                    RailStop.Home -> vm.goHome()
                    RailStop.Channels -> vm.openChannels()
                    RailStop.You -> vm.openYou()
                    // The plain field-and-recents page, which is what exists
                    // today: honest, reachable, and not the screen the handoff
                    // draws. The ten-foot search screen — the voice card, the
                    // removable recents, results four across — is the next
                    // phase; `searchHistory` is null on a television until
                    // then, so this page opens with no recent terms.
                    RailStop.Search -> vm.openSearch()
                }
            }
        )
        Box(
            modifier = Modifier
                .fillMaxHeight()
                // Whatever the rail leaves. The page therefore re-lays out
                // when the rail opens — 788.5 dp of drawable page becomes 707.5 —
                // and the 240 dp adaptive video grid goes from three tiles
                // across to two while it is open. That is deliberate, and the
                // alternative is worse: pinning the page at its collapsed
                // width would push its right-hand column past the panel edge
                // for as long as the menu is up, and a kid cannot press what
                // is off the screen. It only happens while the remote is IN
                // the rail, which is to say while the kid is looking at the
                // rail and not at the grid. TvNavRailTest pins both widths.
                .weight(1f)
                // The rail is now the first focusable in the tree, so every
                // path that loses focus — a dismissed dialog, a screen switch
                // that lands nowhere — would otherwise resolve to the menu on
                // the next key press instead of to the page. This puts the
                // remote back where it was when focus comes back into content.
                .then(if (!railShown) Modifier else Modifier.focusGroup())
        ) {
        // Screens fade and lift in rather than cutting. Keyed on the screen
        // alone, so progress/badge updates within a screen never animate; the
        // leaving screen keeps the state it was showing (`s`), so it doesn't
        // flash the arriving screen's empty grid while it fades out.
        AnimatedContent(
            targetState = state,
            contentKey = { it.screen },
            transitionSpec = {
                (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 24 })
                    .togetherWith(fadeOut(tween(140)))
            },
            label = "screen",
            // A TV needs real margins: the panel edge is not the safe area, and
            // tiles running wall to wall have nowhere to put a focus ring.
            modifier = Modifier.fillMaxSize().padding(
                // The ten-foot margin is decided once, in FormFactor.kt: the
                // safe band (TV_SAFE_H across, TV_SAFE_V down), five per cent
                // of the panel each way, which ChannelsScreenTest holds to the
                // arithmetic and guard 103 holds to this wiring.
                //
                // ASYMMETRIC WHEN THE RAIL IS THERE: the rail *is* the left
                // band — its surface stands where the panel edge used to be
                // and its contents start inside the band — so the page does
                // not need its full ten-foot margin on that side. Not zero
                // either: on the emulator the focused hero's ring and its 6%
                // lift landed *on* the rail, because a focus ring needs
                // somewhere to go on both edges of a page. TV_BESIDE_RAIL
                // is that room.
                //
                // What is left is 788.5 dp of page on a 960 dp panel with the
                // rail closed and 707.5 with it open; TvNavRailTest holds the
                // three-across grid and the three pinned heroes to still fit.
                start = if (phone) 12.dp else if (railShown) TV_BESIDE_RAIL else TV_PAGE_GUTTER,
                end = if (phone) 12.dp else TV_PAGE_GUTTER,
                top = if (phone) 2.dp else TV_SAFE_V,
                bottom = if (phone) 2.dp else TV_SAFE_V
            )
        ) { s ->
        // The page rests while a rule refuses: every video card sits back and
        // every ▶ hides (cardDim, LocalResting). Here, around the page body and
        // not the rail or the tab bar, because those are doors and doors stay
        // open on a break.
        CompositionLocalProvider(LocalResting provides s.kidState.resting) {
        Column(modifier = Modifier.fillMaxSize()) {
            when {
                // A loading home is drawn by KidHome itself: its own sections
                // as placeholders under its real header (drawSkeleton), so the
                // avatar, search and the pill are in place from the first
                // frame and the content lands where its shapes already were.
                s.loading && s.screen != Screen.Home -> {
                    // Skeleton grid: the shape of what's coming. On the
                    // television too, since 1.12.x - the argument for saying
                    // what is coming does not stop at a form factor.
                    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                        columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(if (phone) 170.dp else 210.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(8.dp),
                        userScrollEnabled = false
                    ) { items(if (phone) 6 else 9) { SkeletonCard() } }
                }

                s.error != null -> FriendlyError(s.error, onRetry = vm::retryCurrent)
                s.screen is Screen.Home -> {
                    // One home, both shapes: the shelves and their order are
                    // s.homeSections, and KidHome draws that list. What is left
                    // here is what genuinely belongs to the surroundings — the
                    // page header, and the pull-to-refresh a remote cannot do.
                    val home: @Composable () -> Unit = {
                        KidHome(
                            state = s,
                            actions = HomeActions(
                                onPlay = onPlay,
                                onOpen = vm::openChannel,
                                onPlayNewest = { src -> s.pinnedNewest[src.id]?.let(onPlay) },
                                onHoldChannel = { src -> channelMenuOpens = true; channelMenuFor = src },
                                onDismissKeepWatching = vm::dismissKeepWatching,
                                onOpenMenu = { feedMenuFor = it },
                                onOpenChannelByName = vm::openChannelByName,
                                onShowAllChannels = vm::openChannels,
                                onOpenHistory = vm::openHistory,
                                onSurprise = vm::surpriseMe,
                                onHomeFilter = vm::setHomeFilter,
                                // The television has no tab bar, so the control
                                // row carries its only door to the kid's own
                                // shelves. A phone's tab bar already has one.
                                extras = if (!isTv) null else {
                                    {
                                        YosemiteChip(
                                            "You", selected = false,
                                            icon = YosemiteIcons.Person, onClick = vm::openYou
                                        )
                                        if (s.queued.isNotEmpty()) YosemiteChip(
                                            "Up next", selected = false,
                                            icon = YosemiteIcons.UpNext, onClick = vm::openQueue
                                        )
                                    }
                                }
                            ),
                            header = {
                                HomeHeader(
                                    onOpenSettings, activeProfile, onSwitchProfile, vm::search,
                                    timeLeft, s.kidState, greet = true,
                                    busy = s.refreshing || s.syncing,
                                    // The phone's search is a page behind the top
                                    // bar's icon; the TV unfolds a field in place.
                                    showSearch = isTv,
                                    onOpenHub = openHub,
                                    onOpenSearch = if (isTv) null else vm::openSearch,
                                    // With a rail beside it the header is only a
                                    // page heading and the way into the kid's
                                    // corner: the mark, the timer and search are
                                    // all in the rail, and drawing them twice is
                                    // the thing the handoff calls out by name.
                                    railChrome = railShown
                                )
                            },
                            onOpenSettings = onOpenSettings
                        )
                    }
                    // No touch on a television, so no pull-to-refresh either —
                    // the auto and poll refreshes cover it there.
                    if (isTv) home() else PullToRefreshBox(
                        isRefreshing = s.refreshing,
                        onRefresh = { vm.refresh(userInitiated = true) },
                        modifier = Modifier.fillMaxSize()
                    ) { home() }
                }
                s.screen is Screen.Channels -> Column(Modifier.fillMaxSize()) {
                    // "50 · 6 with new videos": how many there are, and how
                    // many are worth opening — the second half is the reason a
                    // kid came to this screen rather than the home feed.
                    // The count is the home's (KidHome.tally): said once every
                    // channel has its first page, "N more loading…" until then.
                    val fresh = s.channels.count { it.id in s.newBadges }
                    val count = KidWords.channelsLine(s.channelTally.shown, s.channelTally.waiting, fresh)
                    if (phone) PhoneTopBar(
                        title = "Channels",
                        subtitle = count,
                        profile = activeProfile,
                        onOpenHub = openHub,
                        onOpenSearch = vm::openSearch,
                        timeLeft = timeLeft,
                        busy = s.refreshing || s.syncing
                    ) else Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = TV_FOCUS_EDGE)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Channels", style = MaterialTheme.typography.titleLarge)
                            Text(
                                count,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HeaderActions(activeProfile, openHub, null, busy = s.refreshing || s.syncing)
                    }
                    ChannelsScreen(
                        state = s,
                        onOpen = vm::openChannel,
                        onPlay = onPlay,
                        onSurprise = { vm.surpriseMe() },
                        onOpenQueue = vm::openQueue,
                        onOpenWatchLater = vm::openWatchLater,
                        onOpenDownloads = vm::openDownloads,
                        onSort = vm::setChannelSort,
                        onHoldChannel = { channelMenuOpens = false; channelMenuFor = it }
                    )
                }
                s.screen is Screen.You -> Column(Modifier.fillMaxSize()) {
                    // The television's menu is the rail; the two chips that used to
                    // sit up here came out in 1.11.0 once the rail had run a season.
                    YouScreen(
                        state = s,
                        profile = activeProfile,
                        isTv = isTv,
                        // The rail's card is the same number from the same
                        // State; this page's own pill would put it on screen
                        // twice, a hand's width apart, ticking together.
                        timeLeft = if (railShown) NoTimeLeft else timeLeft,
                        onPlay = onPlay,
                        onOpenMenu = { feedMenuFor = it },
                        // "Change my look" lives behind the avatar now, on
                        // every screen — the You page carries the shelves.
                        onOpenHub = openHub,
                        onOpenSearch = if (phone) vm::openSearch else null
                    )
                }
                s.screen is Screen.Search -> Column(Modifier.fillMaxSize()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
                    ) {
                        // Reached from a header icon, so it needs a way back.
                        if (!isTv) {
                            IconButton(onClick = vm::goHome, modifier = Modifier.size(48.dp)) {
                                Icon(YosemiteIcons.Back, contentDescription = "Back", modifier = Modifier.size(28.dp))
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        // The results page's own header: the same glyph before
                        // "Search", so the two halves of one page do not change
                        // their heading between a typed word and its answers.
                        Icon(YosemiteIcons.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Search", style = MaterialTheme.typography.titleLarge)
                    }
                    // The field takes focus on arrival on every face: a kid
                    // who pressed Search came to type, and the browser's page
                    // opens focused too. On a television that also raises the
                    // system keyboard, which carries the remote's mic - the
                    // whole TV voice path; the recogniser button stays a phone
                    // thing (see SearchField).
                    SearchField(
                        onSearch = vm::search, voice = phone, autoFocus = true,
                        onVoiceUnavailable = { vm.showNoticeExternal("Voice search isn't on this device yet") }
                    )
                    Text(
                        "Only your channels — nothing else can turn up.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    if (s.recentSearches.isNotEmpty()) {
                        SectionRow("You looked for", action = "Clear all", onAction = vm::clearRecentSearches)
                        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            s.recentSearches.forEach { q ->
                                // Two targets, both 44dp and both d-pad reachable:
                                // the chip searches again, the × forgets just this
                                // one. Search history is the one thing a kid may
                                // delete on their own, so the × is real.
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    AssistChip(
                                        onClick = { vm.search(q) },
                                        label = { Text(q, style = MaterialTheme.typography.titleSmall) },
                                        modifier = Modifier.height(44.dp).tvFocusHighlight()
                                    )
                                    IconButton(
                                        onClick = { vm.removeRecentSearch(q) },
                                        modifier = Modifier.size(44.dp).tvFocusHighlight()
                                    ) {
                                        Icon(YosemiteIcons.Close, contentDescription = "Forget “$q”", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                else -> Column(Modifier.fillMaxSize()) {
                    // A channel draws its own name below, big, in the block at
                    // the top of its page — so the bar above says where the
                    // page sits instead of saying the name twice. A PLAYLIST
                    // page has no such block, so it keeps the name up here.
                    val hasChannelBlock = s.screen is Screen.ChannelVideos &&
                        s.screen.source.kind == SourceKind.CHANNEL
                    // A channel page opens with the remote on its first action
                    // card, so OK on arrival plays the newest video and never
                    // leaves the page (tv-07). Coming back from the player lands
                    // at scroll 0 (watchedTileAt is 0), so the card is on screen.
                    val channelOpening = remember(s.screen) { FocusRequester() }
                    val title = when (val sc = s.screen) {
                        is Screen.You -> ""
                        is Screen.Playlists -> "Playlists"
                        is Screen.ChannelVideos -> if (hasChannelBlock) "Channels" else sc.source.name
                        is Screen.WatchedVideos -> "Watched · ${sc.source.name}"
                        is Screen.History -> "History"
                        is Screen.Surprise -> "Surprise me"
                        is Screen.Watchlist -> "Favorites"
                        is Screen.WatchLater -> "Watch later"
                        is Screen.Downloads -> "Downloads"
                        is Screen.Queue -> "Up next"
                        is Screen.SearchResults -> if (phone) "Search" else "“${sc.query}”"
                        else -> ""
                    }
                    val titleIcon = when (s.screen) {
                        is Screen.Playlists -> YosemiteIcons.Playlist
                        is Screen.WatchedVideos, is Screen.History -> YosemiteIcons.History
                        is Screen.Surprise -> YosemiteIcons.Dice
                        is Screen.Watchlist -> YosemiteIcons.Favorite
                        is Screen.WatchLater -> YosemiteIcons.WatchLater
                        is Screen.Downloads -> YosemiteIcons.Download
                        is Screen.Queue -> YosemiteIcons.UpNext
                        is Screen.SearchResults -> YosemiteIcons.Search
                        else -> null
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp, start = if (isTv) TV_FOCUS_EDGE else 0.dp, end = if (isTv) TV_FOCUS_EDGE else 0.dp)
                    ) {
                        // A visible way back on touch devices: the system
                        // back gesture is not a thing a five-year-old knows.
                        // TV keeps the remote's Back key and no extra focusable.
                        if (!isTv && !isTabRoot(s.screen)) {
                            IconButton(
                                onClick = {
                                    if (s.screen is Screen.SearchResults) vm.openSearch()
                                    else vm.goBack()
                                },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    YosemiteIcons.Back,
                                    contentDescription = "Back",
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        // A playlist page is anchored by its art up here; a
                        // channel's has moved into the block below. Other pages
                        // carry their own icon before the title.
                        val channelSrc = (s.screen as? Screen.ChannelVideos)?.source
                            ?.takeIf { !hasChannelBlock }
                        if (channelSrc != null) {
                            ChannelArt(channelSrc.avatarUrl, channelSrc.name, size = if (isTv) 64.dp else 56.dp)
                            Spacer(Modifier.width(if (isTv) 16.dp else 12.dp))
                        } else if (titleIcon != null) {
                            Icon(titleIcon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                            Spacer(Modifier.width(10.dp))
                        }
                        // A floor under the title: display scaling inflates every
                        // icon beside it, and a weighted column with no minimum
                        // collapses to a single character rather than eliding.
                        Column(Modifier.weight(1f).widthIn(min = 72.dp)) {
                            Text(
                                title,
                                style = if (isTv) MaterialTheme.typography.headlineSmall
                                else MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                            if (channelSrc != null) {
                                val parts = buildList {
                                    if (s.videos.isNotEmpty()) add("${s.videos.size}${if (s.loadingMore || s.videos.size >= 30) "+" else ""} videos")
                                    if (s.channelPlaylists.isNotEmpty()) add("${s.channelPlaylists.size} playlists")
                                    if (channelSrc.kind == SourceKind.PLAYLIST) add("playlist")
                                }
                                if (parts.isNotEmpty()) Text(
                                    parts.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                        }
                        HeaderActions(
                            activeProfile, openHub,
                            if (phone && s.screen !is Screen.SearchResults) vm::openSearch else null,
                            busy = s.refreshing || s.syncing
                        )
                    }
                    // Play / Continue goes on its own line, never in the header
                    // row: with a display-scaled phone the chip, the art and two
                    // icons together left the weighted title column about one
                    // character wide, and the name ran down the screen.
                    val screen = s.screen
                    if (screen is Screen.ChannelVideos &&
                        screen.source.kind == SourceKind.PLAYLIST &&
                        s.videos.isNotEmpty()
                    ) {
                        Row(Modifier.padding(bottom = 4.dp)) {
                            YosemiteChip(
                                "Continue",
                                selected = false,
                                icon = YosemiteIcons.PlayArrow,
                                onClick = {
                                    // Resume mid-video if one is in progress, else the next
                                    // unwatched — never a finished one (they're visible now).
                                    val next = s.videos.firstOrNull {
                                        it.progress != null && !it.isFinished()
                                    }
                                        ?: s.videos.firstOrNull { it.progress == null }
                                        ?: s.videos.first()
                                    onPlay(next)
                                }
                            )
                        }
                    }
                    if (screen is Screen.Queue && s.videos.isNotEmpty()) {
                        Row(Modifier.padding(bottom = 4.dp)) {
                            YosemiteChip(
                                "Play", selected = false,
                                icon = YosemiteIcons.PlayArrow,
                                onClick = { onPlayQueue(0) }
                            )
                        }
                    }
                    if (phone && s.screen is Screen.SearchResults) {
                        SearchField(
                            onSearch = vm::search, initial = (s.screen as Screen.SearchResults).query,
                            voice = true,
                            onVoiceUnavailable = { vm.showNoticeExternal("Voice search isn't on this device yet") }
                        )
                    }
                    // The kid's order for the results, above the grid it
                    // reorders and below the field that produced it. Only
                    // once there is something to reorder: three chips over
                    // "Nothing with that name in your channels" is furniture.
                    if (s.screen is Screen.SearchResults && s.videos.size > 1) {
                        Box(Modifier.padding(bottom = 6.dp)) {
                            SearchOrderChips(s.searchOrder, vm::setSearchOrder)
                        }
                    }
                    // Search hits from the crawled index are screened live, in
                    // windows — an honest bar (we know the window's size), with
                    // results appended below as verdicts land.
                    val sp = s.searchScreening
                    if (s.screen is Screen.SearchResults && sp != null) {
                        LinearProgressIndicator(
                            progress = {
                                if (sp.total == 0) 0f else sp.done.toFloat() / sp.total
                            },
                            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
                        )
                        Text(
                            "Showing ${s.videos.size} · " +
                                "${sp.total - sp.done} awaiting screening…" +
                                if (sp.beyondWindow > 0) " (${sp.beyondWindow} more matches)" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                    if (s.screen is Screen.Playlists) {
                        PlaylistsPage(
                            playlists = s.channelPlaylists,
                            channelName = (s.screen as Screen.Playlists).source.name,
                            isTv = isTv,
                            onOpenPlaylist = vm::openPlaylist
                        )
                    } else if (s.screen is Screen.Queue) {
                        QueueList(
                            s.videos,
                            onPlayFrom = onPlayQueue,
                            onMove = vm::moveQueue,
                            onRemove = vm::removeFromQueue,
                            grabFocus = isTv
                        )
                    } else {
                    VideoGrid(
                        s.videos,
                        onPlay = onPlay,
                        // An all-held source must say so — a silently empty grid
                        // reads as broken to the kid and the parent alike.
                        emptyText = when {
                            // Mid-screening emptiness isn't "held" — results are coming.
                            sp != null -> "Checking these videos for you…"
                            // Kid's line first; the parent's pointer is the
                            // second sentence, not the whole message.
                            s.held > 0 ->
                                "A grown-up is checking these ${s.held} video(s).\n" +
                                    "They'll appear once a parent says OK on their phone."
                            s.screen is Screen.History ->
                                "Nothing watched yet.\nWhatever you watch shows up here."
                            s.screen is Screen.WatchedVideos ->
                                "Nothing watched here yet."
                            // The You tab's words for the same empty shelf, from
                            // the one declaration both read (KidSurface).
                            s.screen is Screen.Watchlist -> KidSurface.surface("favorites").emptyText
                            s.screen is Screen.SearchResults ->
                                "Nothing with that name in your channels.\nTry another word!"
                            else -> "Nothing here yet."
                        },
                        loadingMore = s.loadingMore,
                        watchlisted = s.watchlisted,
                        onToggleWatchlist = vm::toggleWatchlist,
                        watchLater = s.watchLater,
                        onToggleWatchLater = vm::toggleWatchLater,
                        downloadPending = s.downloadPending,
                        downloaded = s.downloaded,
                        // Downloads are phone-only: the TV stays on home Wi-Fi.
                        onToggleDownload = if (isTv) null else vm::toggleDownload,
                        queued = s.queued,
                        onToggleQueue = vm::toggleQueue,
                        onToggleWatched = vm::toggleWatched,
                        castTargets = if (isTv) emptyList() else vm.castTargets(),
                        onCast = vm::castTo,
                        cards = phone,
                        avatarFor = { s.channelAvatars[it] },
                        onOpenChannel = if (phone) vm::openChannelByName else null,
                        grabFocus = isTv,
                        openingFocus = if (isTv && hasChannelBlock) channelOpening else null,
                        onNearEnd = when (s.screen) {
                            is Screen.ChannelVideos -> vm::loadMoreUploads
                            // Scrolling deep extends the screening window — the
                            // AI bill follows what's actually being looked at.
                            is Screen.SearchResults -> vm::screenMoreSearch
                            else -> null
                        },
                        scrollTo = s.scrollTo,
                        onScrolled = vm::scrollHandled,
                        pageSize = s.pageSize,
                        // A channel page's shape, top to bottom: the channel
                        // itself with the three things a kid can press without
                        // reading anything (newest, a favourite, a surprise),
                        // then what is new, then how the channel organises
                        // itself — its playlists as a strip, the parent-picked
                        // ones opened out as rows — then "Videos" with the
                        // kid's sort chips and the way to the ones they have
                        // already seen. Every row of it collapses when it has
                        // nothing to show.
                        header = if (s.screen is Screen.ChannelVideos && s.screen.source.kind == SourceKind.CHANNEL) {
                            val source = s.screen.source
                            val fresh = s.videos.filter { it.progress == null }.take(12)
                            // "Newest" is the newest video the page is holding,
                            // whatever order the kid has the grid in — the card
                            // says newest and must mean it (KidHome.newest, the
                            // date rule a channel's ▶ starts from too).
                            val newest = KidHome.newest(s.videos) { it.video.publishedAt }
                            val favorite = favoriteOf(s.videos, s.watchlisted)
                            val block: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit = {
                                val channelName = source.name
                                channelBlock(
                                    source = source,
                                    meta = channelPageMeta(
                                        videos = s.videos.size,
                                        playlists = s.channelPlaylists.size,
                                        more = s.loadingMore || s.videos.size >= 30
                                    ),
                                    onNewest = newest?.let { { onPlay(it) } },
                                    onFavorite = favorite?.let { { onPlay(it) } },
                                    // Scoped to this channel: a Surprise inside
                                    // a channel that jumped the kid to another
                                    // one reads as the app being broken.
                                    onSurprise = { vm.surpriseMe(source) },
                                    firstFocus = if (isTv) channelOpening else null
                                )
                                // What's new first — that is what a kid came for. The slot is
                                // always there (roadmap 8C.2): two new videos are a short row,
                                // none is a line saying so, and "still loading" is a skeleton in
                                // the keys the real row takes. A rail that comes and goes reads
                                // as the app being broken.
                                newForYouRow(
                                    fresh, isTv, { s.channelAvatars[it] }, onPlay,
                                    loading = s.loading && s.videos.isEmpty()
                                ) { feedMenuFor = it }
                                // Then how the channel organises itself: the strip
                                // of playlists, "See all" for the full list with
                                // counts, and the first few opened out as rows.
                                if (s.channelPlaylists.isNotEmpty()) {
                                    playlistRow(
                                        s.channelPlaylists, isTv, vm::openPlaylist, channelName,
                                        onSeeAll = vm::openPlaylists
                                    )
                                } else if (s.channelPlaylistsPending) {
                                    // Same keys as the real strip: it arrives a second after the
                                    // page paints and must land in a slot that was already there.
                                    playlistRowPending(isTv)
                                }
                                playlistShelves(
                                    s.playlistShelves, isTv, { s.channelAvatars[it] },
                                    onPlay, { feedMenuFor = it }, vm::openPlaylist, channelName
                                )
                                channelVideosHeader(
                                    count = s.videos.size,
                                    watched = s.channelWatched.size,
                                    onWatched = vm::openChannelWatched,
                                    filter = s.channelFilter,
                                    onFilter = vm::setChannelFilter,
                                    isTv = isTv
                                )
                            }
                            block
                        } else null
                    )
                    }
                }
            }
        }
        } // LocalResting
        }
        } // the page beside the rail
        } // rail + page
        // Transient top-center pill, same look as the player's notices — today
        // it says a save-offline request was refused by the check. Slides in
        // and out like the player's, and remembers its last text for the exit.
        var shownNotice by remember { mutableStateOf<String?>(null) }
        if (state.notice != null) shownNotice = state.notice
        androidx.compose.animation.AnimatedVisibility(
            visible = state.notice != null,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 28.dp)
        ) {
            Text(
                shownNotice.orEmpty(),
                color = kidTokens.onArtwork,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .background(
                        kidTokens.artworkScrim,
                        shape = RoundedCornerShape(24.dp)
                    )
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            )
        }
        }
        // Phone: the bottom tabs. Hidden while the whitelist is empty — the
        // first-run screen is the whole story then.
        if (phone && state.channels.isNotEmpty()) {
            val current = tabFor(state.screen)
            val tokens = kidTokens
            // Rolled by hand rather than a NavigationBar: the pill is the whole
            // tab cell here — a rounded rectangle behind icon *and* label —
            // and Material's indicator is a fixed capsule behind the icon
            // alone, sized and shaped by the theme rather than the call site.
            // Same three destinations, same three calls; only the drawing moved.
            Column(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
            ) {
                // The one rule the bar needs: without it the tab strip and the
                // page behind it are two flat blocks of near-identical grey and
                // the bar stops reading as a separate surface.
                Box(
                    Modifier.fillMaxWidth().height(1.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(start = 8.dp, end = 8.dp, top = 9.dp, bottom = 14.dp)
                ) {
                    Tab.entries.forEach { tab ->
                        val selected = current == tab
                        val fg = if (selected) tokens.action
                        else MaterialTheme.colorScheme.onSurfaceVariant
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (selected) MaterialTheme.colorScheme.surfaceContainerHigh
                                    else Color.Transparent
                                )
                                .selectable(
                                    selected = selected,
                                    role = androidx.compose.ui.semantics.Role.Tab
                                ) {
                                    when (tab) {
                                        Tab.Home -> vm.goHome()
                                        Tab.Channels -> vm.openChannels()
                                        Tab.You -> vm.openYou()
                                    }
                                }
                                // 7 + 22 + 3 + label ≈ 53 dp of target, well
                                // clear of the 44 dp floor even before the
                                // bar's own padding.
                                .padding(vertical = 7.dp)
                        ) {
                            Box(Modifier.height(22.dp), contentAlignment = Alignment.Center) {
                                // The You tab is the kid's own face, when they
                                // have one — at the glyph's size, not above it:
                                // a filled disc already reads heavier than a
                                // stroked icon, and any larger it out-shouted
                                // whichever tab was actually selected.
                                if (tab == Tab.You && activeProfile != null) {
                                    ProfileAvatar(activeProfile, size = KidGeometry.TAB_ICON)
                                } else Icon(
                                    tab.icon, contentDescription = null, tint = fg,
                                    modifier = Modifier.size(KidGeometry.TAB_ICON.dp)
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                tab.label,
                                color = fg,
                                maxLines = 1,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = androidx.compose.ui.unit.TextUnit(
                                        10.5f, androidx.compose.ui.unit.TextUnitType.Sp
                                    ),
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
                                )
                            )
                        }
                    }
                }
            }
        }
        }
        }
    }
}
