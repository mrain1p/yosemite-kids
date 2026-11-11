package io.yosemitekids.app.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.VIDEO_FILTERS

// ---------------------------------------------------------------------------
// The home is ONE list of shelves, drawn on both form factors.
//
// It used to be two screens — PhoneHome and TvHomeRows — with the same five
// shelves written out twice, in two orders, with two spellings of every
// heading. Anything the parent will one day be able to reorder or switch off
// had to be edited in both, and the two had already drifted (the phone's
// chips were a row, the TV's were one cycling chip; the phone had no history
// rail; the headings differed).
//
// So order and enabled-ness are DATA now — [UiState.homeSections], a list of
// stable string ids — and the future parent editor is a ViewModel change
// rather than a rewrite of this file.
//
// What is genuinely not a parameter stays two named renderers behind one
// contract ([HomePage]): the page container itself (a phone scrolls a grid
// whose cells ARE the feed; a television scrolls a column of rails), the
// pinned hero (a snap carousel with dots under a thumb; a static row of three
// under a remote), and the feed's own layout. Everything else — the channels
// rail, Keep watching, More like what you watch, Watched lately — is the same
// container at different sizes, and those sizes are [HomeMetrics].
//
// TV GEOMETRY IS PROVISIONAL. Every TV dp below is the handoff's design unit
// times 0.75 (its "×1.5 at 1080p" column is in 720p review pixels and
// misleads). Nobody has held a remote in front of the real television with
// these numbers on it; they are a starting point, not a measurement.
// ---------------------------------------------------------------------------

/** The dp a shelf takes on this form factor. The "different sizes" half of the merge. */
internal data class HomeMetrics(
    /** The channel rail: the art square, and the column it sits in. */
    val channelArt: Dp,
    val channelColumn: Dp,
    /** The dot marking a channel with new videos. */
    val newDot: Dp,
    /** Keep watching / suggestions / history cards. */
    val railCard: Dp,
    /** A hero card. */
    val heroWidth: Dp,
    val heroHeight: Dp,
    val heroGap: Dp,
    /** The play circle on a hero card. */
    val heroPlay: Dp
)

/**
 * The gutter for the face in front of the kid.
 *
 * The phone's is [PhoneGutter], shared with the top bar so a shelf heading
 * lines up with the page title above it. On a television it is
 * [TV_FOCUS_EDGE]: the room a focused tile's lift and ring need inside the
 * row that clips it. The panel's own safe band is not this gutter's job — the
 * page host already stands inside it (TV_SAFE_H / TV_SAFE_V in FormFactor.kt).
 */
@Composable
internal fun shelfGutter(formFactor: FormFactor = LocalFormFactor.current): Dp =
    if (formFactor.isTv) TV_FOCUS_EDGE else PhoneGutter

internal fun homeMetrics(formFactor: FormFactor): HomeMetrics =
    if (formFactor.isTv) HomeMetrics(
        channelArt = 93.dp, channelColumn = 98.dp, newDot = 15.dp,
        railCard = 188.dp,
        // Three weighted cards beside the band rail: the handoff's 258 assumed
        // a page 46 dp wider than the safe band leaves (TvNavRailTest).
        heroWidth = 244.dp, heroHeight = 146.dp, heroGap = 15.dp, heroPlay = 40.dp
    ) else HomeMetrics(
        channelArt = 68.dp, channelColumn = 74.dp, newDot = 14.dp,
        railCard = 176.dp,
        // The circle is KidGeometry's, the size the browser's play disc reads:
        // on both it plays the channel's newest video, so it is one object.
        heroWidth = 348.dp, heroHeight = 176.dp, heroGap = 12.dp, heroPlay = KidGeometry.HERO_PLAY.dp
    )

/** Everything a shelf can ask the home to do. One bundle, because the walk
 *  passes them all and a dozen positional lambdas is unreadable at both ends. */
internal class HomeActions(
    val onPlay: (VideoItem) -> Unit,
    val onOpen: (Source) -> Unit,
    /** A pinned card's play circle (on a TV, OK on the card): the channel's newest video. */
    val onPlayNewest: (Source) -> Unit = {},
    /** A held pinned card: the channel's hold menu, led by "See all of …". */
    val onHoldChannel: ((Source) -> Unit)? = null,
    val onDismissKeepWatching: (VideoItem) -> Unit,
    val onOpenMenu: ((VideoItem) -> Unit)?,
    val onOpenChannelByName: (String) -> Unit,
    val onShowAllChannels: () -> Unit,
    val onOpenHistory: () -> Unit,
    val onSurprise: () -> Unit,
    val onHomeFilter: ((String) -> Unit)?,
    /** The ways in that are not shelves — the TV's only door to the You tab. */
    val extras: (@Composable RowScope.() -> Unit)? = null
)

/**
 * Where a shelf puts itself: the seam between the one list of shelves and the
 * two pages that draw them.
 *
 * [block] is what almost everything needs and is the same on both. [hero] and
 * [feed] are the two that are genuinely different containers, and they are
 * methods here — rather than one function with a branch inside it — so that
 * the branch is taken *once*, when the page is chosen, instead of being
 * re-decided in the middle of every shelf.
 */
internal interface HomePage {
    val metrics: HomeMetrics

    /**
     * A full-width block at the page gutter: a heading, a control row, a rule.
     *
     * The gutter is paid HERE and not by the container, so that [bleed] can
     * exist beside it. One `block` that did for both is what put a heading at
     * 8 dp and the rail under it at 16: the container paid, and the rail paid
     * again in its own contentPadding.
     */
    fun block(key: String, content: @Composable () -> Unit)

    /**
     * A full-width block that reaches the screen edge: a rail.
     *
     * A rail pays the gutter as its own `contentPadding` instead, which looks
     * identical at rest and is not the same thing — content padding insets
     * the cards without insetting the viewport, so the last card scrolls off
     * the edge of the screen rather than stopping short of it. A rail inside a
     * [block] is a rail in a box, and a kid can see where the box ends.
     */
    fun bleed(key: String, content: @Composable () -> Unit)

    /**
     * The pinned hero. Snap carousel under a thumb, static row under a remote.
     * [newest] is what each card's circle plays, by source id.
     */
    fun hero(
        items: List<PinnedItem<Source>>,
        firstFocus: FocusRequester?,
        actions: HomeActions,
        newest: Map<String, VideoItem>
    )

    /** The feed. One card; the phone's page IS the grid, the TV's arrives as rows of three. */
    fun feed(items: List<VideoItem>, card: @Composable (VideoItem) -> Unit)

    /**
     * The feed's placeholders while the caches warm. Through the same
     * container as the feed itself, deliberately: a skeleton laid out as one
     * full-width block on a television is a grey wall the height of the panel,
     * which is a worse answer than the spinner it replaced.
     */
    fun skeleton(count: Int)
}

/**
 * The one walk over the shelves. Order and enabled-ness come from [sections];
 * an empty shelf collapses without trace, which is how every shelf in this app
 * behaves and is why a fresh install with nothing pinned shows no hero at all
 * rather than an "ask a grown-up" tile.
 */
private fun HomePage.drawShelves(
    state: UiState,
    actions: HomeActions,
    firstFocus: FocusRequester?,
    focusShelf: String?
) {
    val counts = homeShelfCounts(state)
    var drawn = 0
    fun rule() {
        if (drawn++ > 0) block("rule-$drawn") { ShelfRule() }
    }
    for (section in state.homeSections) {
        if (!section.enabled) continue
        val count = counts[section.id] ?: 0
        // The channels shelf stays while its channels are still loading: it
        // says how many are coming rather than appearing when they land.
        val loadingChannels = section.id == HomeShelf.CHANNELS && state.channelTally.waiting > 0
        if (count == 0 && section.id != HomeShelf.VIDEOS && !loadingChannels) continue
        val focus = firstFocus.takeIf { section.id == focusShelf }
        when (section.id) {
            HomeShelf.PINNED -> {
                // No heading: the hero IS the top of the page, and a "Pinned"
                // title over cards that each say PINNED is the label twice.
                rule()
                hero(state.pinned, focus, actions, state.pinnedNewest)
            }
            HomeShelf.CHANNELS -> {
                rule()
                // The number is every channel this kid can see, pinned ones
                // included, and it is said once they have all settled
                // (KidHome.tally); a number that moves is worse than none.
                block("channels-head") {
                    ShelfHeader("Channels", state.channelTally.count, "See all", actions.onShowAllChannels)
                }
                bleed("channels") {
                    ChannelRail(
                        state.channels.filterNot { it.id in state.waitingIds },
                        state.newBadges, metrics, focus, actions.onOpen,
                        more = state.channelTally.waiting.takeIf { it > 0 }?.let(KidWords::moreLoading)
                    )
                }
            }
            HomeShelf.KEEP_WATCHING -> {
                rule()
                block("kw-head") { ShelfHeader("Keep watching", count) }
                bleed("kw") {
                    KeepWatchingRow(
                        state.keepWatching,
                        onPlay = actions.onPlay,
                        onDismiss = actions.onDismissKeepWatching,
                        rounded = true,
                        width = metrics.railCard,
                        firstFocus = focus
                    )
                }
            }
            HomeShelf.SUGGESTED -> {
                rule()
                block("sg-head") { ShelfHeader("More like what you watch", count) }
                bleed("sg") {
                    KeepWatchingRow(
                        state.suggested,
                        onPlay = actions.onPlay,
                        // A view over the channels, not a list the kid owns:
                        // a hold here has nothing to take the video off.
                        onDismiss = null,
                        rounded = true,
                        width = metrics.railCard,
                        firstFocus = focus
                    )
                }
            }
            HomeShelf.VIDEOS -> {
                rule()
                block("feed-head") { ShelfHeader("Videos", count) }
                block("feed-controls") {
                    FeedControlRow(
                        filter = state.homeFilter,
                        onFilter = actions.onHomeFilter,
                        onSurprise = actions.onSurprise,
                        extras = actions.extras
                    )
                }
                if (state.feed.isEmpty()) {
                    // The caches are still warming (first launch, or a new
                    // channel): breathing placeholders read as "coming", a
                    // spinner reads as "stuck".
                    skeleton(6)
                } else {
                    feed(state.feed) { item ->
                        VideoCard(
                            item = item,
                            avatarUrl = state.channelAvatars[item.video.channelName],
                            onPlay = actions.onPlay,
                            onOpenMenu = actions.onOpenMenu,
                            onOpenChannel = actions.onOpenChannelByName
                        )
                    }
                }
            }
            HomeShelf.HISTORY -> {
                rule()
                block("history-head") {
                    ShelfHeader("Watched lately", count, "See all", actions.onOpenHistory)
                }
                bleed("history") {
                    KeepWatchingRow(
                        state.recentHistory,
                        onPlay = actions.onPlay,
                        onDismiss = null,
                        rounded = true,
                        width = metrics.railCard,
                        firstFocus = focus
                    )
                }
            }
            else -> if (HomeRowKind.isCustom(section.id)) {
                // A row the parent added (a playlist or a channel as a home row):
                // the ViewModel resolved its name and videos (customRows), and
                // the hub does the same for the browser from its index.
                rule()
                block("${section.id}-head") {
                    ShelfHeader(state.customRowTitles[section.id] ?: "Playlist", count)
                }
                bleed(section.id) {
                    KeepWatchingRow(
                        state.customRows[section.id].orEmpty(),
                        onPlay = actions.onPlay,
                        onDismiss = null,
                        rounded = true,
                        width = metrics.railCard,
                        firstFocus = focus
                    )
                }
            }
        }
    }
}

/**
 * The home before its first publish: the page's own sections, in its own
 * order, as placeholders under the real header — so the hero, the rail and
 * the feed land where their shapes already were, and nothing moves under a
 * finger. A spinner says "something is happening somewhere"; this says what
 * is coming and where. Only the shelves the first publish fills are drawn:
 * the hero (when a parent pinned one), the channels rail and the feed. The
 * rest arrive with content or not at all, which is how every shelf here
 * behaves.
 */
private fun HomePage.drawSkeleton(state: UiState) {
    for (section in state.homeSections) {
        if (!section.enabled) continue
        when (section.id) {
            HomeShelf.PINNED -> if (state.heroExpected) block("skeleton-hero") { SkeletonHero() }
            HomeShelf.CHANNELS -> {
                block("skeleton-channels-head") { SkeletonHeading() }
                bleed("skeleton-channels") { SkeletonChannelRow(metrics) }
            }
            HomeShelf.VIDEOS -> {
                block("skeleton-feed-head") { SkeletonHeading() }
                block("skeleton-feed-controls") { SkeletonChipRow() }
                skeleton(6)
            }
            else -> Unit
        }
    }
}

/**
 * The home screen, both shapes.
 *
 * The empty cases come first and are the same on both: no channels at all, or
 * channels the kid cannot see any of. Everything below that is the shelf list
 * — or, before the first publish, its skeleton under the real header.
 */
@Composable
internal fun KidHome(
    state: UiState,
    actions: HomeActions,
    header: @Composable () -> Unit,
    onOpenSettings: () -> Unit,
    formFactor: FormFactor = LocalFormFactor.current
) {
    if (!state.loading && state.channels.isEmpty()) {
        EmptyHome(onOpenSettings, state.allHeld)
        return
    }
    val metrics = homeMetrics(formFactor)
    if (formFactor.isTv) TvHomeColumn(state, actions, header, metrics)
    else PhoneHomeGrid(state, actions, header, metrics)
}

// --- the two pages ---------------------------------------------------------

private class GridPage(
    private val scope: LazyGridScope,
    override val metrics: HomeMetrics
) : HomePage {
    override fun block(key: String, content: @Composable () -> Unit) =
        scope.item(key = key, span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.padding(horizontal = PhoneGutter)) { content() }
        }

    override fun bleed(key: String, content: @Composable () -> Unit) =
        scope.item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }

    // The carousel pays its own gutter and snaps to it, so it bleeds.
    override fun hero(
        items: List<PinnedItem<Source>>,
        firstFocus: FocusRequester?,
        actions: HomeActions,
        newest: Map<String, VideoItem>
    ) = bleed("hero") { PinnedHeroCarousel(items, metrics, firstFocus, actions, newest) }

    // The phone's page is itself the feed's grid — one card to a line, or as
    // many as fit on a tablet — so the feed's items are the page's own cells,
    // and each pays the gutter the way a block does.
    override fun feed(items: List<VideoItem>, card: @Composable (VideoItem) -> Unit) =
        scope.items(items, key = { it.video.url }) {
            Box(Modifier.padding(horizontal = PhoneGutter)) { card(it) }
        }

    override fun skeleton(count: Int) =
        scope.items(count, key = { "skeleton-$it" }) {
            Box(Modifier.padding(horizontal = PhoneGutter)) { SkeletonCard() }
        }
}

private class ColumnPage(
    private val scope: LazyListScope,
    override val metrics: HomeMetrics,
    private val feedColumns: Int,
    header: @Composable () -> Unit
) : HomePage {
    // On a television a shelf's furniture — its rule, its heading, its
    // controls — waits for the row it names, and the two are emitted as ONE
    // lazy item (TvShelfUnit), so the remote moves them as one and the page
    // settles the whole shelf at the lead line (TvScroll.kt). The header rides
    // with the first shelf, so the top of the page is never a header alone.
    //
    // The page host already stands inside the panel's safe band; a block pays
    // only shelfGutter(), the focus edge, so headings line up with the first
    // card of the rail under them, as GridPage's do on the phone.
    private val pending = mutableListOf<@Composable () -> Unit>(
        { Box(Modifier.padding(horizontal = shelfGutter())) { header() } }
    )

    private fun unit(key: String, row: @Composable () -> Unit) {
        val parts = pending.toList()
        pending.clear()
        scope.item(key = key) {
            TvShelfUnit {
                parts.forEach { it() }
                row()
            }
        }
    }

    override fun block(key: String, content: @Composable () -> Unit) {
        pending += { Box(Modifier.padding(horizontal = shelfGutter())) { content() } }
    }

    override fun bleed(key: String, content: @Composable () -> Unit) = unit(key, content)

    override fun hero(
        items: List<PinnedItem<Source>>,
        firstFocus: FocusRequester?,
        actions: HomeActions,
        newest: Map<String, VideoItem>
    ) = unit("hero") { PinnedHeroRow(items, metrics, firstFocus, actions, newest) }

    // A column has no cells, so the grid is built: chunks of three, each chunk
    // one lazy row, the first taking the Videos heading and controls along.
    // Partial rows are padded with empty weights, otherwise the last two cards
    // would stretch to fill the line.
    private fun cells(count: Int, key: (Int) -> Any, cell: @Composable (Int) -> Unit) {
        (0 until count).chunked(feedColumns).forEach { chunk ->
            unit("cells-${key(chunk.first())}") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = shelfGutter(), vertical = 7.dp)
                ) {
                    chunk.forEach { i -> Box(Modifier.weight(1f)) { cell(i) } }
                    repeat(feedColumns - chunk.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }

    override fun feed(items: List<VideoItem>, card: @Composable (VideoItem) -> Unit) =
        cells(items.size, { items[it].video.url }) { card(items[it]) }

    override fun skeleton(count: Int) = cells(count, { "skeleton-$it" }) { SkeletonCard() }

    /** Whatever furniture no row came to take (a heading over nothing yet). */
    fun flush() {
        if (pending.isNotEmpty()) unit("tail") {}
    }
}

@Composable
private fun PhoneHomeGrid(
    state: UiState,
    actions: HomeActions,
    header: @Composable () -> Unit,
    metrics: HomeMetrics
) {
    BoxWithConstraints {
        // One card to a row on a phone, like YouTube's feed: a poster the
        // width of the screen is what a kid recognises as "a video to watch".
        // Two-up was cramped on phones with display scaling, which is most.
        // KidGeometry's numbers, which the browser's feed is generated from.
        val columns = if (maxWidth < KidGeometry.FEED_ONE_UP_BELOW.dp) GridCells.Fixed(1)
        else GridCells.Adaptive(minSize = KidGeometry.FEED_MIN_WIDTH.dp)
        LazyVerticalGrid(
            columns = columns,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            // No horizontal inset: every child draws itself at PhoneGutter, and
            // a container that paid as well would double it - which is exactly
            // what put this page's title 20 dp in and its headings at 8.
            contentPadding = PaddingValues(top = 0.dp, bottom = 16.dp)
        ) {
            item(key = "app-header", span = { GridItemSpan(maxLineSpan) }) { header() }
            val page = GridPage(this, metrics)
            if (state.loading) page.drawSkeleton(state)
            else page.drawShelves(state, actions, firstFocus = null, focusShelf = null)
        }
    }
}

@Composable
private fun TvHomeColumn(
    state: UiState,
    actions: HomeActions,
    header: @Composable () -> Unit,
    metrics: HomeMetrics
) {
    // Initial focus lands on the first tile of the topmost populated shelf, so
    // one OK press from a cold start does something (TvOpeningFocus).
    val firstTileFocus = remember { FocusRequester() }
    val focusShelf = firstFocusableShelf(state.homeSections, homeShelfCounts(state))
    // Not while loading: the skeleton has nothing to focus, and the retries
    // must run when the shelves arrive, not expire on the placeholders.
    TvOpeningFocus(firstTileFocus, enabled = !state.loading)
    val listState = rememberLazyListState()
    TvSnapContainer(listState) { runway ->
        LazyColumn(
            state = listState,
            // Inside a shelf the rhythm is TvShelfUnit's 2 dp; between shelves
            // it is the lead line, so the shelf above a settled one is gone.
            verticalArrangement = Arrangement.spacedBy(TV_SNAP_LEAD),
            contentPadding = PaddingValues(top = 0.dp, bottom = 8.dp + runway)
        ) {
            // The skeleton goes through the same units, under the same header,
            // so the real shelves land where their shapes already were.
            ColumnPage(this, metrics, feedColumns = 3, header).apply {
                if (state.loading) drawSkeleton(state)
                else drawShelves(state, actions, firstTileFocus, focusShelf)
                flush()
            }
        }
    }
}

// --- shelf furniture -------------------------------------------------------

/**
 * A shelf's heading: the title, a mono count, and the link out.
 *
 * The count is mono because it is read as digits rather than as a word, and it
 * is the same micro-label the top bar's subtitle uses. "See all" is a link in
 * the action colour and not a button: it is the one thing on the line that
 * goes somewhere, and a filled pill beside a heading reads as the heading's
 * own control.
 */
@Composable
internal fun ShelfHeader(
    title: String,
    count: Int? = null,
    action: String? = null,
    onAction: (() -> Unit)? = null,
    formFactor: FormFactor = LocalFormFactor.current
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp)
    ) {
        Text(
            title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = if (formFactor.isTv) 22.sp else 17.sp,
                fontWeight = FontWeight.Bold
            )
        )
        if (count != null && count > 0) {
            Spacer(Modifier.width(10.dp))
            Text(
                count.toString(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // The one mono label with no tracking: letter-spaced digits
                // read as two numbers ("3 5"), which is exactly the mistake a
                // count must not invite.
                style = monoLabelStyle(formFactor).copy(letterSpacing = TextUnit(0f, TextUnitType.Em))
            )
        }
        Spacer(Modifier.weight(1f))
        if (action != null && onAction != null) {
            Text(
                action,
                color = kidTokens.action,
                maxLines = 1,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = if (formFactor.isTv) 16.sp else 14.5.sp,
                    fontWeight = FontWeight.Bold
                ),
                modifier = Modifier
                    .tvFocusHighlight(cornerRadius = 8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onAction() }
                    // 44 dp of target around a link that draws smaller — the
                    // hit area is the platform minimum, the type is the design's.
                    .padding(horizontal = 10.dp, vertical = 11.dp)
            )
        }
    }
}

/** The mono micro-label: counts, meta, badges. One spelling, both shapes. */
@Composable
internal fun monoLabelStyle(formFactor: FormFactor = LocalFormFactor.current): TextStyle =
    MaterialTheme.typography.labelSmall.copy(
        fontSize = if (formFactor.isTv) 13.sp else 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = TextUnit(0.12f, TextUnitType.Em),
        fontFamily = FontFamily.Monospace
    )

/**
 * The 1 dp rule between two shelves, inset to the gutter.
 *
 * Rows of different shapes ran into one another and a kid scanning for one had
 * no edge to find it by.
 */
@Composable
internal fun ShelfRule() {
    HorizontalDivider(
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
        // No inset of its own: the block it sits in is already at the page
        // gutter, so the rule runs exactly the width of the shelves it parts.
        modifier = Modifier.padding(top = 4.dp)
    )
}

/**
 * The one control row above the feed: Surprise me, a rule, then the order.
 *
 * The chips keep the app's own vocabulary — New, Random, Popular — and not the
 * handoff's New / Favorites / Most watched. "Favorites" there is a filter over
 * data this app holds per kid on the device and does not sort a cross-channel
 * feed by; inventing it here would be a new feature wearing a restyle's
 * clothes. The pill and the chips are the design's; the words are ours.
 */
@Composable
internal fun FeedControlRow(
    filter: String,
    onFilter: ((String) -> Unit)?,
    onSurprise: () -> Unit,
    extras: (@Composable RowScope.() -> Unit)? = null,
    formFactor: FormFactor = LocalFormFactor.current
) {
    // Tight on purpose. This row sits between the page title and the feed,
    // and on a phone the three controls plus their gaps pushed the first
    // poster most of a thumb's width down the screen — the owner's words were
    // "too much padding between them", looking at a real phone. The
    // television keeps its own breathing room through the chip height, which
    // is what a focus ring needs; what shrinks here is the space BETWEEN.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 4.dp)
            // No gutter of its own: this is drawn through HomePage.block,
            // which pays it, and a second inset here would put the first pill
            // further in than the "Videos" heading directly above it.
            .horizontalScroll(rememberScrollState())
    ) {
        SurprisePill(onSurprise, formFactor)
        Box(
            Modifier
                .width(1.dp)
                .height(20.dp)
                .background(MaterialTheme.colorScheme.outlineVariant)
        )
        if (onFilter != null) {
            VIDEO_FILTERS.forEach { value ->
                val (label, icon) = videoFilterLabel(value)
                YosemiteChip(label, selected = filter == value, icon = icon, onClick = { onFilter(value) })
            }
        }
        extras?.invoke(this)
    }
}

/** The one outlined control in the app: a pill in the action colour, on nothing. */
@Composable
private fun SurprisePill(onSurprise: () -> Unit, formFactor: FormFactor) {
    val tokens = kidTokens
    val interaction = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .height(36.dp)
            .tvFocusHighlight(cornerRadius = 18.dp)
            .clip(RoundedCornerShape(18.dp))
            .border(1.5.dp, tokens.action, RoundedCornerShape(18.dp))
            .clickable(interactionSource = interaction, indication = LocalIndication.current) { onSurprise() }
            .padding(horizontal = 11.dp)
    ) {
        androidx.compose.material3.Icon(
            YosemiteIcons.Dice,
            contentDescription = null,
            tint = tokens.action,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            "Surprise me",
            color = tokens.action,
            maxLines = 1,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = if (formFactor.isTv) 15.sp else 13.sp,
                fontWeight = FontWeight.Bold
            )
        )
    }
}

// --- the channels rail -----------------------------------------------------

/**
 * The channels shelf. The same rail on both, at [HomeMetrics]' two sizes —
 * this is what "collapses to a parameter" looks like, and it is why the two
 * home screens could be merged at all.
 */
@Composable
private fun ChannelRail(
    channels: List<Source>,
    newBadges: Set<String>,
    metrics: HomeMetrics,
    firstFocus: FocusRequester?,
    onOpen: (Source) -> Unit,
    /** "N more loading…", ending the rail while channels still settle. */
    more: String? = null
) {
    TvWholeTileRow(gap = 6.dp) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            // Inset like the rest of the page, from the same number: a first tile
            // flush against the edge looked cut off, and on a television the focus
            // ring needs somewhere to go.
            contentPadding = PaddingValues(horizontal = shelfGutter(), vertical = 4.dp),
            modifier = Modifier.dpadHeldScrollThrottle(keys = DPAD_HORIZONTAL)
        ) {
            items(channels.size, key = { channels[it].id }) { i ->
                val channel = channels[i]
                ChannelChip(
                    name = channel.name,
                    marker = if (channel.kind == SourceKind.PLAYLIST) "playlist" else null,
                    avatarUrl = channel.avatarUrl,
                    isNew = channel.id in newBadges,
                    art = metrics.channelArt,
                    column = metrics.channelColumn,
                    newDot = metrics.newDot,
                    onClick = { onOpen(channel) },
                    modifier = if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus)
                    else Modifier
                )
            }
            if (more != null) item(key = "more-loading") {
                MoreLoadingChip(more, metrics.channelArt, metrics.channelColumn)
            }
        }
    }
}

/**
 * The end of a channel list that is still settling: a breathing placeholder
 * in a channel tile's shape and how many more are coming. Not a button and
 * not a focus stop — there is nothing behind it yet, and a remote that lands
 * on nothing reads as broken. The home rail, the phone's Channels list and
 * the television's grid all end with it.
 */
@Composable
internal fun MoreLoadingChip(text: String, art: Dp, column: Dp, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.width(column).padding(vertical = 6.dp, horizontal = 4.dp)
    ) {
        SkeletonBlock(Modifier.size(art), RoundedCornerShape(art / 3.6f))
        Spacer(Modifier.height(6.dp))
        Text(
            text,
            maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

// --- the skeleton -----------------------------------------------------------

/** One breathing placeholder: the skeleton's single shape, in the surface-variant tone. */
@Composable
private fun SkeletonBlock(modifier: Modifier, shape: androidx.compose.ui.graphics.Shape) {
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "skeletonBlock")
    val alpha by pulse.animateFloat(
        initialValue = 0.35f, targetValue = 0.75f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(900),
            androidx.compose.animation.core.RepeatMode.Reverse
        ),
        label = "skeletonBlockAlpha"
    )
    Box(
        modifier
            .graphicsLayer { this.alpha = alpha }
            .background(MaterialTheme.colorScheme.surfaceVariant, shape)
    )
}

/** The hero's place: its aspect, not a card's, at the hero's own corner. */
@Composable
private fun SkeletonHero(formFactor: FormFactor = LocalFormFactor.current) {
    SkeletonBlock(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .aspectRatio(if (formFactor.isTv) 16f / 5f else 16f / 7f),
        RoundedCornerShape(18.dp)
    )
}

/** A shelf heading's place, at a heading's height rather than a card's. */
@Composable
private fun SkeletonHeading() {
    SkeletonBlock(
        Modifier.padding(top = 10.dp, bottom = 4.dp).fillMaxWidth(0.45f).height(20.dp),
        RoundedCornerShape(6.dp)
    )
}

/** The feed's chip row. */
@Composable
private fun SkeletonChipRow() {
    SkeletonBlock(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(36.dp), RoundedCornerShape(18.dp))
}

/** The channels rail's place: six tiles in the rail's own geometry. */
@Composable
private fun SkeletonChannelRow(metrics: HomeMetrics) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(horizontal = shelfGutter(), vertical = 4.dp)
    ) {
        repeat(6) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.width(metrics.channelColumn).padding(vertical = 6.dp, horizontal = 4.dp)
            ) {
                SkeletonBlock(Modifier.size(metrics.channelArt), RoundedCornerShape(metrics.channelArt / 3.6f))
                Spacer(Modifier.height(6.dp))
                SkeletonBlock(Modifier.fillMaxWidth(0.8f).height(12.dp), RoundedCornerShape(4.dp))
            }
        }
    }
}

// --- the pinned hero -------------------------------------------------------

/**
 * The hero under a thumb: full-width cards that snap, and dots below.
 *
 * Snap because the card is nearly the whole width of the phone — a free
 * scroll leaves two half-cards, which is exactly the state a five-year-old
 * cannot get out of. The dots say how many there are, which a snapped
 * carousel otherwise hides.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PinnedHeroCarousel(
    items: List<PinnedItem<Source>>,
    metrics: HomeMetrics,
    firstFocus: FocusRequester?,
    actions: HomeActions,
    newest: Map<String, VideoItem>
) {
    if (items.isEmpty()) return
    val listState = rememberLazyListState()
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        LazyRow(
            state = listState,
            flingBehavior = androidx.compose.foundation.gestures.snapping
                .rememberSnapFlingBehavior(listState),
            horizontalArrangement = Arrangement.spacedBy(metrics.heroGap),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
        ) {
            items(items.size, key = { items[it].source.id }) { i ->
                PinnedHeroCard(
                    item = items[i],
                    width = metrics.heroWidth,
                    height = metrics.heroHeight,
                    play = metrics.heroPlay,
                    actions = actions,
                    newest = newest[items[i].source.id],
                    modifier = if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus)
                    else Modifier
                )
            }
        }
        if (items.size > 1) HeroDots(items.size, listState.firstVisibleItemIndex)
    }
}

/** Which card the carousel is on. 7 dp, the current one in the action colour. */
@Composable
private fun HeroDots(count: Int, current: Int) {
    val tokens = kidTokens
    val idle = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp)
    ) {
        repeat(count) { i ->
            Box(
                Modifier
                    .size(7.dp)
                    .background(if (i == current) tokens.action else idle, CircleShape)
            )
        }
    }
}

/**
 * The hero under a remote: three equal cards, side by side, none of them
 * scrolling.
 *
 * A carousel is the wrong object here — a d-pad has no fling, and a row that
 * scrolls sideways under focus would move the two cards the kid can already
 * see. [Modifier.weight] rather than a fixed width so the three stay equal on
 * a panel that is not the 960 dp this was drawn against.
 */
@Composable
private fun PinnedHeroRow(
    items: List<PinnedItem<Source>>,
    metrics: HomeMetrics,
    firstFocus: FocusRequester?,
    actions: HomeActions,
    newest: Map<String, VideoItem>
) {
    if (items.isEmpty()) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(metrics.heroGap),
        modifier = Modifier.fillMaxWidth().padding(horizontal = shelfGutter(), vertical = 8.dp)
    ) {
        items.forEachIndexed { i, item ->
            PinnedHeroCard(
                item = item,
                width = null,
                height = metrics.heroHeight,
                play = metrics.heroPlay,
                actions = actions,
                newest = newest[item.source.id],
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus)
                        else Modifier
                    )
            )
        }
        // Two pinned items must not become two half-width cards: the third
        // slot stays empty rather than the row stretching to fill it.
        repeat((HOME_PINS_MAX - items.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
    }
}

/**
 * One hero card, both shapes: the source's art, a PINNED badge, and its name
 * over a gradient with a mono line saying what is waiting.
 *
 * **The circle plays and the art opens.** The circle is the biggest "press
 * me" on the home, and it used to open a list; now it plays the channel's
 * newest video this kid has not finished ([newest], KidHome.newestToPlay —
 * the browser's play disc plays the same one). The rest of the card opens
 * the channel, and holding it opens the channel's hold menu.
 *
 * **On the television, OK plays and hold opens the menu.** A second focus
 * stop inside a card is the wrong shape for a d-pad, so the whole card plays
 * when it shows the circle; holding OK opens the same menu as every other
 * held tile, led by "See all of <name>", so hold means "menu" everywhere and
 * the channel is still one press away. The hero takes first focus, so one OK
 * on arrival plays the parent's first pick — deliberately.
 *
 * While the page rests the circle hides — on a break there is nothing to
 * play — and the card opens the channel on every face: it is a door, and
 * browsing still works (KidSurface "time-block").
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PinnedHeroCard(
    item: PinnedItem<Source>,
    /** Null on the television, where the three cards share the row by weight. */
    width: Dp?,
    height: Dp,
    play: Dp,
    actions: HomeActions,
    /** What the circle plays; null when the channel has nothing cached to play. */
    newest: VideoItem?,
    modifier: Modifier = Modifier,
    formFactor: FormFactor = LocalFormFactor.current
) {
    val tokens = kidTokens
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(if (formFactor.isTv) 20.dp else 18.dp)
    val playable = newest != null && !LocalResting.current
    val hold = actions.onHoldChannel
    val press: Modifier = if (formFactor.isTv) {
        Modifier
            .then(if (hold != null) Modifier.dpadLongPress { hold(item.source) } else Modifier)
            .clickable(interactionSource = interaction, indication = LocalIndication.current) {
                if (playable) actions.onPlayNewest(item.source) else actions.onOpen(item.source)
            }
    } else {
        Modifier.combinedClickable(
            interactionSource = interaction,
            indication = LocalIndication.current,
            onClick = { actions.onOpen(item.source) },
            onLongClick = hold?.let { h -> { h(item.source) } }
        )
    }
    Box(
        modifier
            .then(if (width == null) Modifier else Modifier.width(width))
            .height(height)
            .pressScale(interaction)
            .tvFocusHighlight(cornerRadius = if (formFactor.isTv) 20.dp else 18.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(press)
    ) {
        // The channel's banner is the hero's artwork where YouTube has one; the
        // avatar, upscaled, was the weakest thing on the home screen.
        PosterImage(item.source.bannerUrl ?: item.source.avatarUrl, item.source.name, Modifier.fillMaxSize())
        // The wash that makes white text legible on any artwork — bottom-up,
        // because that is where the name is.
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.45f to Color.Transparent,
                        1f to tokens.artworkScrim
                    )
                )
        )
        Text(
            "pinned".uppercase(),
            color = tokens.onArtwork,
            style = monoLabelStyle(formFactor),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp)
                .background(tokens.artworkScrim, RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        )
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(start = 14.dp, end = play + 22.dp, bottom = 14.dp)
        ) {
            Text(
                item.source.name,
                color = tokens.onArtwork,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = if (formFactor.isTv) 22.sp else 19.sp,
                    fontWeight = FontWeight.Bold
                )
            )
            if (item.meta.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    item.meta.uppercase(),
                    color = tokens.onArtwork,
                    maxLines = 1,
                    style = monoLabelStyle(formFactor)
                )
            }
        }
        if (playable) Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(KidGeometry.HERO_PLAY_INSET.dp)
                .size(play)
                .clip(CircleShape)
                .background(tokens.action, CircleShape)
                // Its own target under a thumb; on a television the card is
                // the one focus stop and OK on it already plays.
                .then(
                    if (formFactor.isTv) Modifier
                    else Modifier
                        .clickable { newest?.let { actions.onPlay(it) } }
                        .semantics { contentDescription = "Play ${newest?.video?.title.orEmpty()}" }
                )
        ) {
            // Drawn, not the "▶" glyph: the font's side bearings put that mark
            // visibly off-centre in a circle this size. Same fractions as the
            // launcher tile, so the triangle's centroid lands on the middle.
            androidx.compose.foundation.Canvas(Modifier.size(play)) {
                val w = size.width
                val h = size.height
                val triangle = Path().apply {
                    moveTo(w * 0.38f, h * 0.28f)
                    lineTo(w * 0.76f, h * 0.50f)
                    lineTo(w * 0.38f, h * 0.72f)
                    close()
                }
                drawPath(triangle, tokens.onAction)
            }
        }
    }
}
