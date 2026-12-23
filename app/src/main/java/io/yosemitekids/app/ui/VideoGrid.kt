package io.yosemitekids.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.yosemitekids.app.data.*

/**
 * A small emoji status light riding a poster corner — never tappable (every
 * action lives in the hold menu; fingertip-sized corner targets were a
 * mis-tap trap for kids). Dark circular scrim for legibility over any
 * thumbnail, and a springy pop whenever the state flips (⏳→✅) — the subtle
 * "got it" feedback that the async download moved along.
 */
@Composable
private fun PosterBadge(
    label: String,
    modifier: Modifier = Modifier
) {
    val scale = remember { androidx.compose.animation.core.Animatable(1f) }
    var previous by remember { mutableStateOf(label) }
    LaunchedEffect(label) {
        if (previous != label) {
            previous = label
            scale.snapTo(1.4f)
            scale.animateTo(
                1f,
                androidx.compose.animation.core.spring(
                    dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy
                )
            )
        }
    }
    Text(
        label,
        style = MaterialTheme.typography.bodyMedium,
        modifier = modifier
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(kidTokens.artworkScrim.copy(alpha = 0.4f))
            .padding(6.dp)
    )
}

/**
 * The Up next screen: play order top to bottom, one row per video. Reordering
 * is explicit ▲▼ buttons — one mechanism that works for touch and D-pad alike,
 * and rows reposition instantly (no drag, no animation).
 */
@Composable
internal fun QueueList(
    videos: List<VideoItem>,
    /** Tap a row (or ▶ Play) → start the queue from that position. */
    onPlayFrom: (Int) -> Unit,
    onMove: (VideoItem, Int) -> Unit,
    onRemove: (VideoItem) -> Unit,
    grabFocus: Boolean = false,
    /** What an empty queue says: the manifest's line (emptyLineFor), never typed here. */
    emptyText: String,
    formFactor: FormFactor = LocalFormFactor.current
) {
    if (videos.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                emptyText,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    val firstRowFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    if (grabFocus) TvOpeningFocus(firstRowFocus, enabled = videos.isNotEmpty())
    // Removing a row takes the focused ✕ with it and would leave a remote
    // pointing at nothing. The ✕ that moves up into its place is given the
    // focus once the shorter list has arrived: (row, length to wait for).
    var refocus by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    TvSnapContainer(listState, formFactor = formFactor) { runway ->
    androidx.compose.foundation.lazy.LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(if (formFactor.isTv) 14.dp else 8.dp),
        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp + runway)
    ) {
        items(videos.size, key = { videos[it].video.url }) { i ->
            val item = videos[i]
            val removeFocus = remember { androidx.compose.ui.focus.FocusRequester() }
            if (refocus == (i to videos.size)) {
                LaunchedEffect(Unit) {
                    runCatching { removeFocus.requestFocus() }
                    refocus = null
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                // On a television a focused ▲▼✕ asks for its whole row.
                modifier = (if (formFactor.isTv) Modifier.tvShelf() else Modifier).fillMaxWidth()
            ) {
            // Only the picture and words are the play button, never the whole
            // row: a remote's arrows look outside whatever has the focus, so
            // buttons nested inside a focused row could not be reached.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .then(if (grabFocus && i == 0) Modifier.focusRequester(firstRowFocus) else Modifier)
                    .tvFocusHighlight()
                    .clickable { onPlayFrom(i) }
            ) {
                // The Box itself must carry the size: WatchedProgressBar fills
                // the parent's max width, and an unconstrained Box in a Row
                // balloons to the whole row once a bar appears — crushing the
                // title and the ▲▼✕ buttons to zero width.
                Box(Modifier.width(120.dp).aspectRatio(16f / 9f)) {
                    PosterImage(
                        url = item.video.thumbnailUrl,
                        contentDescription = item.video.title,
                        modifier = Modifier.fillMaxSize()
                    )
                    item.progress?.takeIf { !item.isFinished() }
                        ?.let { fraction -> WatchedProgressBar(fraction) }
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    CardTitle(item.video.title, feedCardTitleStyle())
                    CardMetaRow(
                        meta = videoMeta(item.video.channelName, item.video.publishedAt),
                        watched = item.isFinished()
                    )
                }
            }
                // Ends are no-ops (the store clamps) — buttons stay in place so
                // the D-pad landscape doesn't shift under the kid's focus.
                IconButton(
                    onClick = { onMove(item, -1) },
                    modifier = Modifier.tvFocusHighlight()
                ) { Text("▲") }
                IconButton(
                    onClick = { onMove(item, +1) },
                    modifier = Modifier.tvFocusHighlight()
                ) { Text("▼") }
                IconButton(
                    onClick = {
                        val left = videos.size - 1
                        if (formFactor.isTv && left > 0) refocus = i.coerceAtMost(left - 1) to left
                        onRemove(item)
                    },
                    modifier = Modifier.focusRequester(removeFocus).tvFocusHighlight()
                ) { Text("✕") }
            }
        }
    }
    }
}

/**
 * The gap between a television video grid's tiles, both ways: wider than the
 * lead line (TvScroll.kt), so a row settled there leaves no sliver above it.
 */
internal val TV_VIDEO_GRID_GAP = 20.dp

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun VideoGrid(
    videos: List<VideoItem>,
    onPlay: (VideoItem) -> Unit,
    emptyText: String = NOTHING_HERE_YET,
    /** The picture above [emptyText]: 🔎 while videos are being checked, else the shelf. */
    emptyGlyph: String = "🗂️",
    loadingMore: Boolean = false,
    watchlisted: Set<String> = emptySet(),
    onToggleWatchlist: ((VideoItem) -> Unit)? = null,
    watchLater: Set<String> = emptySet(),
    onToggleWatchLater: ((VideoItem) -> Unit)? = null,
    downloadPending: Set<String> = emptySet(),
    downloaded: Set<String> = emptySet(),
    /** Non-null on phones: adds the download row to the hold menu and the
     *  passive ⏳/✅ status light on posters. */
    onToggleDownload: ((VideoItem) -> Unit)? = null,
    queued: Set<String> = emptySet(),
    onToggleQueue: ((VideoItem) -> Unit)? = null,
    /** Hold-menu row that marks a video watched, or puts it back. */
    onToggleWatched: ((VideoItem) -> Unit)? = null,
    /**
     * Paired devices this (parent) phone can send a video to — one "Play on
     * <name>" row each. Empty on kid devices and TVs.
     */
    castTargets: List<PairedDevice> = emptyList(),
    onCast: (VideoItem, PairedDevice) -> Unit = { _, _ -> },
    /**
     * Phones and tablets draw YouTube-style [VideoCard]s in two columns
     * (adaptive on wide screens); TV keeps the square focus-ring tiles the
     * remote needs. [avatarFor] feeds the card's channel avatar.
     */
    cards: Boolean = false,
    avatarFor: (String) -> String? = { null },
    onOpenChannel: ((String) -> Unit)? = null,
    grabFocus: Boolean = false,
    onNearEnd: (() -> Unit)? = null,
    /** One-shot jump, see [UiState.scrollTo]. Report back via [onScrolled]. */
    scrollTo: Int? = null,
    onScrolled: (() -> Unit)? = null,
    /** The parent's page size: videos before a "Show more" button; null = all. */
    pageSize: Int? = null,
    /**
     * Full-width rows above the grid — the channel's playlist shelves. Emitted
     * into the same lazy grid so the page scrolls as one, not as a row of rows
     * stuck above a grid.
     */
    header: (androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit)? = null,
    formFactor: FormFactor = LocalFormFactor.current,
    /**
     * The header's opening target on a television, e.g. a channel's first
     * action card; null means the first tile. A first tile below a header is
     * not composed on arrival, which is how a channel page used to open with
     * the remote on the rail's Home (tv-07).
     */
    openingFocus: androidx.compose.ui.focus.FocusRequester? = null
) {
    // A channel whose every video has been watched still needs its page: the
    // grid is empty, but the header carries the block, the rails and the
    // Watched pill, which is the way to the ones they have already seen.
    if (videos.isEmpty() && header == null) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxSize().padding(24.dp)
        ) {
            // A picture first: an empty shelf with only a line of small text
            // looks like a loading screen that never finished.
            Text(
                emptyGlyph,
                fontSize = androidx.compose.ui.unit.TextUnit(56f, androidx.compose.ui.unit.TextUnitType.Sp)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                emptyText,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    // TV: land focus on the header's opening target, or on the first tile when
    // the grid gets content — never the cog.
    val firstTileFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    if (grabFocus) {
        TvOpeningFocus(
            openingFocus ?: firstTileFocus,
            enabled = openingFocus != null || videos.isNotEmpty()
        )
    }
    // Which video's action menu is open (null = none). One gesture on every
    // form factor — touch long-press or held OK on the remote — and every
    // action is a big labeled row, not a fingertip-sized poster corner. A
    // menu is also more forgiving than the old silent long-press toggle: an
    // accidental hold now shows choices instead of quietly unsaving a video.
    var menuFor by remember { mutableStateOf<VideoItem?>(null) }
    menuFor?.let { item ->
        VideoActionMenu(
            item = item,
            watchlisted = watchlisted, onToggleWatchlist = onToggleWatchlist,
            watchLater = watchLater, onToggleWatchLater = onToggleWatchLater,
            queued = queued, onToggleQueue = onToggleQueue,
            onToggleWatched = onToggleWatched,
            downloadPending = downloadPending, downloaded = downloaded,
            onToggleDownload = onToggleDownload,
            castTargets = castTargets, onCast = onCast,
            onDismiss = { menuFor = null }
        )
    }
    val gridState = rememberLazyGridState()

    /**
     * Has the child moved this grid themselves?
     *
     * **The whole fix for the page jumping under their thumb.** A channel's
     * playlist rows arrive a second or two after the page paints, and both the
     * ViewModel's `scrollTo = 0` and the header snap below then yank the grid
     * back to the top — so a kid who started scrolling is thrown back to the
     * header, with no chip pressed and nothing to blame. It was reported twice.
     *
     * `DragInteraction.Start` and not the scroll position, because that is the
     * only signal that separates *the child moved this* from *we moved it*: a
     * programmatic `scrollToItem` changes the position and emits no drag, so a
     * position-watcher would set this flag on the very snap it is meant to
     * suppress.
     *
     * Keyed to [gridState], so it resets when the screen does. That is what
     * keeps the DELIBERATE jumps working — opening a channel, and landing back
     * on the tile you left through — while stopping the involuntary ones.
     */
    var childScrolled by remember(gridState) { mutableStateOf(false) }
    LaunchedEffect(gridState) {
        gridState.interactionSource.interactions.collect {
            if (it is androidx.compose.foundation.interaction.DragInteraction.Start) {
                childScrolled = true
            }
        }
    }

    // Instant, never animated: the kid didn't ask for the trip, they asked to
    // be somewhere. Runs after the new list is in place, so the index means
    // what the caller intended.
    //
    // Skipped once the child has scrolled — but still ACKNOWLEDGED, because
    // scrollTo is a one-shot the ViewModel clears on report. Dropping the
    // report instead of the scroll would leave it set, and the next list that
    // arrived would obey a jump the kid had already overruled.
    LaunchedEffect(scrollTo) {
        if (scrollTo != null) {
            if (!childScrolled) runCatching { gridState.scrollToItem(scrollTo) }
            onScrolled?.invoke()
        }
    }
    // The header rows arrive after the grid is on screen, and a lazy grid
    // keeps its anchor on the item that was first — so they would land just
    // above the fold, invisible. Snap to the top the moment they appear, unless
    // the child is already reading somewhere else: an invisible row is a
    // smaller problem than a page that moves while they are looking at it.
    val hasHeader = header != null
    LaunchedEffect(hasHeader) {
        if (hasHeader && !childScrolled) runCatching { gridState.scrollToItem(0) }
    }
    if (onNearEnd != null) {
        // Fire on every scroll-position change, not on a boolean edge: if one page
        // fetch fails, the next nudge of the scroll retries instead of going dead.
        LaunchedEffect(gridState) {
            snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                .collect { lastVisible ->
                    if (lastVisible >= 0 && lastVisible >= gridState.layoutInfo.totalItemsCount - 6) {
                        onNearEnd()
                    }
                }
        }
    }
    val menuOpener: ((VideoItem) -> Unit)? =
        if (onToggleWatchlist != null) ({ menuFor = it }) else null
    // The parent's page size: the grid stops after this many and offers a
    // button for the next batch, so a scroll has an end. Reset whenever the
    // list identity changes (a new screen, a new sort), never mid-scroll.
    var shown by remember(pageSize, videos.firstOrNull()?.video?.url) {
        mutableIntStateOf(pageSize ?: Int.MAX_VALUE)
    }
    val paged = if (pageSize == null) videos else videos.take(shown)
    val more = videos.size - paged.size
    // Phone: two columns portrait, more on a tablet; the card's own padding
    // sets the gutters. TV: the 240 dp adaptive tiles as before.
    val columns = if (cards) GridCells.Adaptive(minSize = KidGeometry.GRID_MIN_WIDTH.dp) else GridCells.Adaptive(minSize = 240.dp)
    TvSnapContainer(gridState, Modifier.fillMaxSize(), formFactor) { runway ->
    LazyVerticalGrid(
        state = gridState,
        columns = columns,
        horizontalArrangement = Arrangement.spacedBy(if (cards) KidGeometry.GRID_GAP_X.dp else TV_VIDEO_GRID_GAP),
        verticalArrangement = Arrangement.spacedBy(if (cards) KidGeometry.GRID_GAP_Y.dp else TV_VIDEO_GRID_GAP),
        // Room for the focus glow on edge tiles — more of it on a TV, where
        // the ring is thicker and the tiles sit closer to the panel edge.
        contentPadding = if (cards) PaddingValues(8.dp)
        else PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp + runway),
        // Held D-pad browsing (any direction) advances at a readable, steady
        // pace instead of one step per ~50ms key repeat, which outruns both the
        // reader and tile composition (worst going up/left — nothing behind the
        // pivot is pre-composed, so unpaced steps stick mid-scroll).
        modifier = Modifier.dpadHeldScrollThrottle()
    ) {
        header?.invoke(this)
        items(paged, key = { it.video.url }) { item ->
            if (cards) VideoCard(
                item = item,
                avatarUrl = avatarFor(item.video.channelName),
                onPlay = onPlay,
                onOpenMenu = menuOpener,
                onOpenChannel = onOpenChannel,
                statusBadge = if (onToggleDownload != null) {
                    { DownloadStatusBadge(item, downloadPending, downloaded) }
                } else null
            ) else VideoTile(
                item = item,
                focusRequester = firstTileFocus.takeIf { grabFocus && openingFocus == null && item == paged.first() },
                onPlay = onPlay,
                onOpenMenu = menuOpener,
                downloadPending = downloadPending,
                downloaded = downloaded,
                showDownloadStatus = onToggleDownload != null
            )
        }
        // The end of a page: a button, not more scroll. Only the last one
        // loads further pages from the network — until then "more" is what
        // this device already has.
        if (more > 0) {
            item(key = "show-more", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                    YosemiteChip(
                        "Show more ($more)",
                        selected = false,
                        icon = YosemiteIcons.ExpandMore,
                        onClick = { shown += (pageSize ?: 20) }
                    )
                }
            }
        }
        if (loadingMore) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(
                    Modifier.fillMaxWidth().padding(16.dp),
                    contentAlignment = Alignment.Center
                ) { CircularProgressIndicator(Modifier.size(28.dp)) }
            }
        }
    }
    }
}

/**
 * Status light on a poster corner, never a control (all actions live in the
 * hold menu). Downloads are the one async flow — ask, parent approves, fetch
 * — and with no visible ⏳/✅ a kid who sees nothing happen just asks again
 * and again. Shared by the TV tile and the phone card.
 */
@Composable
internal fun BoxScope.DownloadStatusBadge(
    item: VideoItem,
    downloadPending: Set<String>,
    downloaded: Set<String>
) {
    val active by DownloadEvents.progress.collectAsState()
    val fraction = active?.takeIf { it.first == item.video.url }?.second
    when {
        item.video.url in downloaded -> PosterBadge(
            label = "✅",
            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
        )
        fraction != null -> Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(kidTokens.artworkScrim.copy(alpha = 0.4f))
                .padding(6.dp)
        ) {
            CircularProgressIndicator(
                progress = { fraction },
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = kidTokens.onArtwork,
                trackColor = kidTokens.onArtwork.copy(alpha = 0.25f)
            )
        }
        item.video.url in downloadPending -> PosterBadge(
            label = "⏳",
            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
        )
    }
}

/** One poster in the grid. Extracted so a non-video tile can sit among them. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun VideoTile(
    item: VideoItem,
    focusRequester: androidx.compose.ui.focus.FocusRequester?,
    onPlay: (VideoItem) -> Unit,
    onOpenMenu: ((VideoItem) -> Unit)?,
    downloadPending: Set<String>,
    downloaded: Set<String>,
    showDownloadStatus: Boolean,
    formFactor: FormFactor = LocalFormFactor.current
) {
    // Tap/OK plays; hold (touch long-press or held OK on the remote)
    // opens the action menu.
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val focusMod = focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier
    val cardModifier = if (onOpenMenu != null) {
        focusMod
            .pressScale(interaction)
            .tvFocusHighlight { focused = it }
            .dpadLongPress { onOpenMenu(item) }
            .combinedClickable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current,
                onClick = { onPlay(item) },
                onLongClick = {
                    // The one buzz on the home side: the hold "took", the
                    // menu is coming — without it a kid holds again, harder.
                    haptics.performHapticFeedback(
                        androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress
                    )
                    onOpenMenu(item)
                }
            )
    } else {
        focusMod
            .pressScale(interaction)
            .tvFocusHighlight { focused = it }
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current
            ) { onPlay(item) }
    }
    // Watched videos stay browsable (kids rewatch) but recede: dimmed to 48%
    // unless focused, and saying so beside the meta line. A resting page
    // sits every video back the same way (cardDim).
    val finished = item.isFinished()
    val dim = cardDim(finished, focused)
    Card(
        shape = androidx.compose.ui.graphics.RectangleShape,
        modifier = cardModifier.graphicsLayer { alpha = dim }
    ) {
        Column {
            Box {
                PosterImage(
                    url = item.video.thumbnailUrl,
                    contentDescription = item.video.title,
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                )
                if (showDownloadStatus) DownloadStatusBadge(item, downloadPending, downloaded)
                // The part-watched signal. Finished videos carry the WATCHED
                // tag instead — see [CardMetaRow]; a card is never both.
                item.progress?.takeIf { !finished }?.let { fraction -> WatchedProgressBar(fraction) }
            }
            Column(Modifier.padding(8.dp)) {
                CardTitle(item.video.title, feedCardTitleStyle(formFactor))
                CardMetaRow(
                    meta = videoMeta(item.video.channelName, item.video.publishedAt),
                    watched = finished,
                    style = cardMetaStyle(formFactor)
                )
            }
        }
    }
}

/**
 * Every kid dialog — the hold menus behind posters and channel tiles, and
 * Keep watching's "Done with this one?" — so none of them can drift from the
 * others. Rounded at [KidGeometry.DIALOG_RADIUS] on a phone, the number the
 * browser's hold sheet reads too. Square on the television, deliberately:
 * its focus ring is a hard rectangle, and a rounded container leaves the
 * ring cutting the corner of the top row. [thumb] puts the poster above the
 * title, so a child knows which video the menu is about before reading a
 * word. It does not end a picture-in-picture window (YieldPip): a child
 * keeps watching small while they open a menu. Guard 97 keeps every kid
 * dialog a KidDialog.
 */
@Composable
internal fun KidDialog(
    title: String,
    onDismiss: () -> Unit,
    heading: String? = null,
    thumb: String? = null,
    closeLabel: String? = null,
    formFactor: FormFactor = LocalFormFactor.current,
    rows: @Composable ColumnScope.() -> Unit
) {
    val tv = formFactor.isTv
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = if (tv) androidx.compose.ui.graphics.RectangleShape
        else RoundedCornerShape(KidGeometry.DIALOG_RADIUS.dp),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                heading?.let { Text(it, style = MaterialTheme.typography.headlineSmall) }
                thumb?.let { url ->
                    PosterImage(
                        url = url,
                        contentDescription = null,
                        // Narrower on a television: full width, a five-row
                        // menu ran from the top of the panel to the bottom,
                        // into the overscan.
                        modifier = Modifier.fillMaxWidth(if (tv) 0.55f else 1f).aspectRatio(16f / 9f).then(
                            if (tv) Modifier else Modifier.clip(RoundedCornerShape(KidGeometry.POSTER_RADIUS.dp))
                        )
                    )
                }
                TileName(title, MaterialTheme.typography.titleSmall, lines = 2, keepHeight = false)
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                // The hold that opened this menu is still in flight; its
                // release belongs to nothing here. Scrolls, so a ten-foot
                // screen's short height never strands a row out of reach.
                modifier = Modifier.ignoreSelectUntilRelease().verticalScroll(rememberScrollState()),
                content = rows
            )
        },
        confirmButton = {},
        // Close in the quiet text colour, as the browser's sheet draws it:
        // the teal carries no meaning, so it is not the colour of "close".
        dismissButton = closeLabel?.let { label ->
            {
                TextButton(
                    onClick = onDismiss,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                    modifier = Modifier.tvFocusHighlight()
                ) { Text(label) }
            }
        }
    )
}

/**
 * One row of a kid dialog: an icon, then what it does. [on] marks the state
 * the row would undo (already a favourite, already watched), its icon in the
 * action colour so a glance says which way the row goes. [primary] is the
 * row the dialog is for — Favorites in a hold menu, "Yes" in the Done
 * dialog — drawn as a filled tonal button, first and focused first. The
 * rest are plain rows in the ordinary text colour: the brand teal carries no
 * meaning, so it is not the colour of every action either.
 */
@Composable
internal fun KidMenuRow(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    on: Boolean = false,
    primary: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    formFactor: FormFactor = LocalFormFactor.current,
    onClick: () -> Unit
) {
    val tint = if (on) kidTokens.action else if (primary) LocalContentColor.current
    else MaterialTheme.colorScheme.onSurfaceVariant
    val content: @Composable RowScope.() -> Unit = {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
    }
    if (primary) {
        val tv = formFactor.isTv
        FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            shape = if (tv) androidx.compose.ui.graphics.RectangleShape else RoundedCornerShape(12.dp),
            // The plain rows' padding, so every icon in the menu sits in one column.
            contentPadding = ButtonDefaults.TextButtonContentPadding,
            modifier = modifier.fillMaxWidth().heightIn(min = 52.dp)
                .tvFocusHighlight(cornerRadius = if (tv) 0.dp else 12.dp),
            content = content
        )
    } else {
        TextButton(
            onClick = onClick,
            enabled = enabled,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
            modifier = modifier.fillMaxWidth().tvFocusHighlight(),
            content = content
        )
    }
}

/**
 * The hold menu behind every poster — grid tiles, feed cards, keep-watching
 * alike: one gesture on every form factor (touch long-press or held OK on
 * the remote), every action a big labeled row. A menu is also more forgiving
 * than a silent long-press toggle: an accidental hold shows choices instead
 * of quietly unsaving a video. The three lists come in KidSurface.YOU_SHELVES
 * order, the browser's sheet's order too, and Favorites — the row the menu
 * is mostly for — is filled and focused first.
 */
@Composable
internal fun VideoActionMenu(
    item: VideoItem,
    watchlisted: Set<String>,
    onToggleWatchlist: ((VideoItem) -> Unit)?,
    watchLater: Set<String>,
    onToggleWatchLater: ((VideoItem) -> Unit)?,
    queued: Set<String>,
    onToggleQueue: ((VideoItem) -> Unit)?,
    onToggleWatched: ((VideoItem) -> Unit)?,
    downloadPending: Set<String>,
    downloaded: Set<String>,
    onToggleDownload: ((VideoItem) -> Unit)?,
    castTargets: List<PairedDevice>,
    onCast: (VideoItem, PairedDevice) -> Unit,
    onDismiss: () -> Unit
) {
    val firstAction = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(item) { runCatching { firstAction.requestFocus() } }
    KidDialog(title = item.video.title, onDismiss = onDismiss, thumb = item.video.thumbnailUrl) {
        KidMenuRow(
            if (item.video.url in watchlisted) "Remove from Favorites" else "Add to Favorites",
            if (item.video.url in watchlisted) YosemiteIcons.Favorite else YosemiteIcons.FavoriteBorder,
            on = item.video.url in watchlisted,
            primary = true,
            modifier = Modifier.focusRequester(firstAction)
        ) { onToggleWatchlist?.invoke(item); onDismiss() }
        KidMenuRow(
            if (item.video.url in watchLater) "Remove from Watch later" else "Add to Watch later",
            YosemiteIcons.WatchLater,
            on = item.video.url in watchLater
        ) { onToggleWatchLater?.invoke(item); onDismiss() }
        KidMenuRow(
            if (item.video.url in queued) "Remove from Up next" else "Add to Up next",
            YosemiteIcons.UpNext,
            on = item.video.url in queued
        ) { onToggleQueue?.invoke(item); onDismiss() }
        if (onToggleWatched != null) {
            // Two jobs, one row: retire a video the kid is done with (it
            // leaves the grid for the Watched shelf), and undo a stray mark
            // or a video the app called finished because it was left running.
            val seen = item.isFinished()
            KidMenuRow(
                if (seen) "Move back to not watched" else "Mark as watched",
                if (seen) YosemiteIcons.History else YosemiteIcons.Check,
                on = seen
            ) { onToggleWatched(item); onDismiss() }
        }
        // The parent browsing on their own phone: send it to the TV (or the
        // kid's tablet) and it starts playing there.
        castTargets.forEach { device ->
            KidMenuRow("Play on ${device.name}", YosemiteIcons.Channels) {
                onCast(item, device); onDismiss()
            }
        }
        if (onToggleDownload != null) {
            val url = item.video.url
            KidMenuRow(
                when {
                    url in downloaded -> "Downloaded"
                    url in downloadPending -> "Cancel download request"
                    else -> "Ask to download"
                },
                YosemiteIcons.Download,
                on = url in downloaded,
                // Deleting a finished download is the parent's job in
                // settings — the row goes inert, not hidden, so the state is
                // still readable here.
                enabled = url !in downloaded
            ) { onToggleDownload(item); onDismiss() }
        }
    }
}

/**
 * The hold menu for a CHANNEL tile: one row, the heart. A favourite channel
 * floats to the front of every channel order on every face (orderChannels
 * in :crawl), and that is all it does — no feed, no subscription, no badge.
 * Same gesture and same furniture as [VideoActionMenu] so a child who has
 * learned one has learned the other.
 *
 * Held on a pinned card, [onOpen] is set and the menu leads with "See all
 * of <name>": on that card OK and the circle play the channel's newest
 * video, so the way into the channel is here, first, and hold still means
 * "menu" on every tile.
 */
@Composable
internal fun ChannelActionMenu(
    source: Source,
    isFavourite: Boolean,
    onToggleFavourite: (Source) -> Unit,
    onDismiss: () -> Unit,
    onOpen: ((Source) -> Unit)? = null
) {
    val firstAction = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(source) { runCatching { firstAction.requestFocus() } }
    KidDialog(title = source.name, onDismiss = onDismiss, closeLabel = "Close") {
        if (onOpen != null) {
            KidMenuRow(
                KidWords.seeAllOf(source.name),
                YosemiteIcons.Channels,
                primary = true,
                modifier = Modifier.focusRequester(firstAction)
            ) { onOpen(source); onDismiss() }
        }
        KidMenuRow(
            if (isFavourite) "Remove from favourite channels" else "Add to favourite channels",
            if (isFavourite) YosemiteIcons.Favorite else YosemiteIcons.FavoriteBorder,
            on = isFavourite,
            primary = onOpen == null,
            modifier = if (onOpen == null) Modifier.focusRequester(firstAction) else Modifier
        ) { onToggleFavourite(source); onDismiss() }
    }
}
