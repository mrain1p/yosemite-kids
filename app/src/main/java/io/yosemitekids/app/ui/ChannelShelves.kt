package io.yosemitekids.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Video

// ---------------------------------------------------------------------------
// The Channels tab and the channel page.
//
// A CONSIDERED CONTAINER SPLIT, NOT DRIFT. The phone's Channels tab is a
// LazyColumn of full-width rows; the television's is a LazyVerticalGrid four
// across. Two reasons, and neither is "two people wrote it twice":
//
//  * They are different objects in the design, because the input is
//    different. Under a thumb a channel is a row with TWO tap targets — the
//    left region opens the channel, a round button plays its newest video —
//    and it can afford to carry that video's title and age. Under a remote a
//    channel is a picture tile with a name and nothing else: a video title at
//    ten feet is a smudge, and a second focusable control inside a tile is
//    the wrong shape for a d-pad.
//  * The sticky filter row is not optional and not portable. Compose's
//    `LazyGridScope` has NO `stickyHeader` — only `LazyListScope` does — so
//    the phone screen could not be a grid and still pin its filters. That is
//    why this screen stopped being a LazyVerticalGrid on both shapes.
//
// The two containers meet again at [ChannelCard], which is the one place a
// channel is drawn. Change what a channel says and both shapes change.
//
// TV GEOMETRY IS PROVISIONAL, exactly as in HomeShelves.kt: every TV dp here
// is the handoff's design unit through [tvUnits] — its "×1.5 at 1080p" column
// is 720p review pixels and misleads. Nobody has held a remote in front of the
// real television with these numbers on it; they are a starting point, not a
// measurement.
// ---------------------------------------------------------------------------

/**
 * A ten-foot design unit in dp.
 *
 * The handoff's TV frames are drawn at 1280×720 for review and ship at
 * 1920×1080; a 1080p Android television is xhdpi, so it is 960 dp wide. That
 * makes the conversion 960/1280 — three quarters — for *type and geometry
 * alike*, which is why the type here is smaller than the numbers written in
 * the handoff's "TV" column.
 */
internal fun tvUnits(units: Float): Dp = (units * 0.75f).dp

/** The same conversion for type, which is sp rather than dp. */
internal fun tvTypeUnits(units: Float) = (units * 0.75f).sp

/** The dp the two channel screens take on this form factor. */
internal data class ChannelMetrics(
    /**
     * A channel's art. A 68 dp logo beside a phone row; on a television the
     * art *is* the tile, so this is the picture tile's height.
     */
    val art: Dp,
    /** A pinned card on the Pinned rail. */
    val pinnedWidth: Dp,
    val pinnedHeight: Dp,
    /** Between rail cards, and between grid tiles. */
    val gap: Dp,
    /** The dot marking a channel with new videos. Television only — a phone
     *  row has room for the number, and "3 NEW" beats a dot when it fits. */
    val newDot: Dp,
    /** The phone row's round play button: the second of its two tap targets. */
    val rowPlay: Dp,
    /**
     * The gap between the phone row's two tap targets. Twenty, and the design
     * means it: any closer and a thumb aimed at "open the channel" lands on
     * "play the newest video", which is a different screen and a kid cannot
     * tell you which one they meant to press.
     */
    val rowTargetGap: Dp,
    /** The channel page: the channel's own art at the top of its page. */
    val pageArt: Dp,
    /** The channel page: the height of the three square action cards. */
    val actionCard: Dp
)

internal fun channelMetrics(formFactor: FormFactor): ChannelMetrics =
    if (formFactor.isTv) ChannelMetrics(
        art = tvUnits(158f),
        pinnedWidth = tvUnits(214f), pinnedHeight = tvUnits(120f),
        gap = tvUnits(20f),
        newDot = tvUnits(22f),
        // A television row has neither: no thumb, no second target.
        rowPlay = 0.dp, rowTargetGap = 0.dp,
        pageArt = tvUnits(108f), actionCard = tvUnits(104f)
    ) else ChannelMetrics(
        art = 68.dp,
        pinnedWidth = 108.dp, pinnedHeight = 72.dp,
        gap = 12.dp,
        newDot = 14.dp,
        rowPlay = 44.dp, rowTargetGap = 20.dp,
        pageArt = 76.dp, actionCard = 88.dp
    )

/**
 * What a channel row says beyond its name: how much has landed since the kid
 * last looked, and the newest thing there is to play.
 *
 * Held per source in [UiState] rather than looked up at the call site: the
 * answer is a disk read of that channel's cache, and a row on a fifty-channel
 * list must not do one during composition.
 */
data class ChannelPreview(val newCount: Int, val latest: VideoItem?)


/**
 * How many videos have landed on a channel since this kid last looked: the
 * rows above the last-seen video in the cache, newest-first.
 *
 * The cache is merged now, never cut back to page 1, so the seen video is
 * still there unless the channel pulled it (or it fell past the cache's
 * cap, or the cache was lost). Then its upload date places it: everything
 * above the first row no newer than it. With neither, no number — a made-up
 * count is worse than none, and the NEW badge still says yes or no. Zero
 * for a channel never opened: "everything is new" is not worth shouting.
 */
internal fun newSinceSeen(cached: List<Video>, seenUrl: String?, seenAt: Long?): Int {
    if (seenUrl == null || cached.isEmpty()) return 0
    val at = cached.indexOfFirst { it.url == seenUrl }
    if (at >= 0) return at
    if (seenAt == null) return 0
    val boundary = cached.indexOfFirst { v -> v.publishedAt?.let { it <= seenAt } == true }
    return if (boundary < 0) 0 else boundary
}

/**
 * "3 NEW" beside a channel's name, or nothing at all.
 *
 * Never "0 NEW": a channel with nothing new says nothing, the way the hero's
 * mono line does. Uppercase because it is a flag, not a sentence.
 */
internal fun newCountLabel(newCount: Int): String =
    if (newCount > 0) "$newCount NEW" else ""

/**
 * The mono line under a channel page's name: how much is here.
 *
 * "30+ VIDEOS · 29 PLAYLISTS", and it degrades to whichever halves it has —
 * a channel whose playlists have not loaded says only the videos, and one
 * whose cache has not landed says nothing rather than "0 VIDEOS". The "+"
 * means "at least": the grid holds one page and there are more behind it.
 */
internal fun channelPageMeta(videos: Int, playlists: Int, more: Boolean): String =
    listOf(
        if (videos > 0) "$videos${if (more) "+" else ""} video${if (videos == 1) "" else "s"}" else "",
        if (playlists > 0) "$playlists playlist${if (playlists == 1) "" else "s"}" else ""
    ).filter { it.isNotEmpty() }.joinToString(" · ")

// --- the Channels tab ------------------------------------------------------

/**
 * The Channels tab, both shapes.
 *
 * Phone: a Surprise me card, the parent's pinned sources as a rail, a sticky
 * filter row, then one row per channel. Television: the sort chips, the
 * pinned row, a rule, and a four-across grid of picture tiles whose FIRST
 * cell is Surprise me — so the d-pad never has to leave the grid to find it,
 * and so the opening focus has somewhere to land that is always there.
 */
@Composable
internal fun ChannelsScreen(
    state: UiState,
    onOpen: (Source) -> Unit,
    /** The phone row's round button: play this channel's newest video. */
    onPlay: (VideoItem) -> Unit,
    onSurprise: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenWatchLater: () -> Unit,
    onOpenDownloads: () -> Unit,
    onSort: ((String) -> Unit)? = null,
    /** A long press on a channel (a held OK on the remote): the channel's menu. */
    onHoldChannel: ((Source) -> Unit)? = null,
    formFactor: FormFactor = LocalFormFactor.current
) {
    val metrics = channelMetrics(formFactor)
    // The kid's own shelves. They used to be tiles in this grid, and the
    // design has no room for them among the channels — so they ride the chip
    // row instead, the way the television's home carries its only door to the
    // You tab in [FeedControlRow]'s extras. Each appears only once it has
    // something in it: an empty shelf is a dead end for a kid.
    val shelfChips: (@Composable RowScope.() -> Unit) = {
        if (state.queued.isNotEmpty()) {
            YosemiteChip("Up next", selected = false, icon = YosemiteIcons.UpNext, onClick = onOpenQueue)
        }
        if (state.watchLater.isNotEmpty()) {
            YosemiteChip("Watch later", selected = false, icon = YosemiteIcons.WatchLater, onClick = onOpenWatchLater)
        }
        if (state.downloaded.isNotEmpty()) {
            YosemiteChip("Downloads", selected = false, icon = YosemiteIcons.Download, onClick = onOpenDownloads)
        }
    }
    if (formFactor.isTv) TvChannelsGrid(state, metrics, onOpen, onSurprise, onSort, shelfChips, onHoldChannel)
    else PhoneChannelsList(state, metrics, onOpen, onPlay, onSurprise, onSort, shelfChips, onHoldChannel)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PhoneChannelsList(
    state: UiState,
    metrics: ChannelMetrics,
    onOpen: (Source) -> Unit,
    onPlay: (VideoItem) -> Unit,
    onSurprise: () -> Unit,
    onSort: ((String) -> Unit)?,
    shelfChips: @Composable RowScope.() -> Unit,
    onHold: ((Source) -> Unit)? = null
) {
    // No horizontal contentPadding: the sticky bar is full-bleed (it is a
    // surface of its own, like the tab bar) and everything else pays its own
    // gutter. The note here used to say that 4 dp "puts it at the design's
    // 16 dp gutter once the page's own 12 dp is counted" - there is no outer
    // 12 dp anywhere above this screen, so every row on it had been sitting at
    // 4 dp since that was written, a third of the way in from where the top bar
    // above it starts.
    LazyColumn(
        contentPadding = PaddingValues(bottom = 16.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "surprise") {
            Box(Modifier.padding(horizontal = shelfGutter())) { SurpriseCard(onSurprise) }
        }
        if (state.pinned.isNotEmpty()) {
            item(key = "pinned-head") {
                Box(Modifier.padding(horizontal = shelfGutter())) {
                    ShelfHeader("Pinned", state.pinned.size)
                }
            }
            item(key = "pinned") { PinnedSourceRail(state.pinned, metrics, onOpen) }
        }
        // The one thing on this screen that must not scroll away: a kid two
        // thirds down a fifty-channel list still has to be able to re-sort it
        // without scrolling back to the top. This is why the phone screen is
        // a LazyColumn — see the note at the top of this file.
        stickyHeader(key = "filters") {
            ChannelFilterBar(state.channelSort, onSort, shelfChips)
        }
        // The channels that have settled; the rest are one line at the end,
        // as on the home rail, rather than rows that arrive and push.
        val listed = state.channels.filterNot { it.id in state.waitingIds }
        items(listed.size, key = { listed[it].id }) { i ->
            val channel = listed[i]
            ChannelCard(
                channel = channel,
                preview = state.channelPreviews[channel.id],
                isNew = channel.id in state.newBadges,
                metrics = metrics,
                onOpen = onOpen,
                onPlay = onPlay,
                modifier = Modifier.padding(horizontal = shelfGutter()),
                isFavourite = channel.url in state.favouriteChannels,
                onHold = onHold
            )
        }
        if (state.channelTally.waiting > 0) item(key = "more-loading") {
            Row(Modifier.padding(horizontal = shelfGutter())) {
                MoreLoadingChip(KidWords.moreLoading(state.channelTally.waiting), metrics.art, metrics.art * 1.6f)
            }
        }
    }
}

@Composable
private fun TvChannelsGrid(
    state: UiState,
    metrics: ChannelMetrics,
    onOpen: (Source) -> Unit,
    onSurprise: () -> Unit,
    onSort: ((String) -> Unit)?,
    shelfChips: @Composable RowScope.() -> Unit,
    onHold: ((Source) -> Unit)? = null
) {
    // Opening focus. This screen had none: a kid pressing "See all" from the
    // home landed on a page where the remote appeared not to work at all,
    // because focus was nowhere. It goes on the Surprise cell — the first
    // cell of the grid, and the one cell that is always there whatever the
    // whitelist holds. TvOpeningFocus says why it retries.
    val firstCell = remember { FocusRequester() }
    TvOpeningFocus(firstCell)
    val gridState = rememberLazyGridState()
    // The head (sort chips, the Pinned row) rides with the grid's first row:
    // a focused first-row cell asks for itself and the head above it, so the
    // opening focus on Surprise me keeps the chips and the pins on screen.
    var headPx by remember { mutableIntStateOf(0) }
    val gapPx = with(LocalDensity.current) { metrics.gap.roundToPx() }
    TvSnapContainer(gridState, Modifier.fillMaxSize()) { runway ->
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(TV_CHANNEL_COLUMNS),
        horizontalArrangement = Arrangement.spacedBy(metrics.gap),
        verticalArrangement = Arrangement.spacedBy(metrics.gap),
        // Room for the focus ring and lift, which reach tvFocusOverflow() past
        // a tile and would otherwise be clipped by the grid's own bounds: at
        // 4 dp the first column lost the "S" of "Surprise me" (tv-06).
        contentPadding = PaddingValues(start = TV_FOCUS_EDGE, end = TV_FOCUS_EDGE, top = 8.dp, bottom = 8.dp + runway),
        modifier = Modifier.fillMaxSize().dpadHeldScrollThrottle()
    ) {
        // Sort chips above everything, not sticky: a d-pad has no "scroll back
        // to the top" problem, and a band pinned over the grid would eat a
        // row of a ten-foot layout for the whole visit. One item with the
        // Pinned row, so the page moves them as one.
        if (onSort != null || state.pinned.isNotEmpty()) item(key = "head", span = { GridItemSpan(maxLineSpan) }) {
            TvShelfUnit(Modifier.onSizeChanged { headPx = it.height }) {
                if (onSort != null) ChannelSortChips(state.channelSort, onSort, extras = shelfChips)
                if (state.pinned.isNotEmpty()) {
                    ShelfHeader("Pinned", state.pinned.size)
                    PinnedSourceRail(state.pinned, metrics, onOpen, edge = TV_FOCUS_EDGE)
                    ShelfRule()
                }
            }
        }
        val withHead: () -> Int = { if (headPx > 0) headPx + gapPx else 0 }
        item(key = "surprise") {
            SurpriseCell(metrics, onSurprise, Modifier.focusRequester(firstCell).tvShelf(withHead))
        }
        val listed = state.channels.filterNot { it.id in state.waitingIds }
        items(listed.size, key = { listed[it].id }) { i ->
            val channel = listed[i]
            ChannelCard(
                channel = channel,
                preview = state.channelPreviews[channel.id],
                isNew = channel.id in state.newBadges,
                metrics = metrics,
                onOpen = onOpen,
                onPlay = {},
                modifier = if (i < TV_CHANNEL_COLUMNS - 1) Modifier.tvShelf(withHead) else Modifier,
                isFavourite = channel.url in state.favouriteChannels,
                onHold = onHold
            )
        }
        // A grid cell, not a focus stop: nothing is behind it yet.
        if (state.channelTally.waiting > 0) item(key = "more-loading") {
            Box(contentAlignment = Alignment.Center) {
                MoreLoadingChip(KidWords.moreLoading(state.channelTally.waiting), metrics.art, metrics.art * 1.6f)
            }
        }
    }
    }
}

/** Four across, and the design means four: wider and a name stops being readable
 *  from the couch, narrower and a fifty-channel whitelist is a long scroll. */
internal const val TV_CHANNEL_COLUMNS = 4

/** The label under a television channel tile and the Surprise cell. */
@Composable
private fun tvTileLabelStyle(): TextStyle =
    MaterialTheme.typography.titleSmall.copy(fontSize = tvTypeUnits(20f), fontWeight = FontWeight.Bold)

/** Inside the focus ring with air on every side: at the edge it was clipped (tv-06). */
private val TvTileLabelPadding = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 10.dp)

/**
 * ONE channel, in whichever shape the page is.
 *
 * The two containers above are deliberately different; this is where they
 * meet again, so that "what a channel says" is one decision rather than two.
 */
@Composable
internal fun ChannelCard(
    channel: Source,
    preview: ChannelPreview?,
    isNew: Boolean,
    metrics: ChannelMetrics,
    onOpen: (Source) -> Unit,
    onPlay: (VideoItem) -> Unit,
    modifier: Modifier = Modifier,
    formFactor: FormFactor = LocalFormFactor.current,
    /** A heart on the tile: this channel is one of the kid's favourites. */
    isFavourite: Boolean = false,
    /** A long press (a held OK on the remote) opens the channel's menu. Null = no menu. */
    onHold: ((Source) -> Unit)? = null
) {
    if (formFactor.isTv) {
        ChannelPictureTile(channel, isNew, metrics, onOpen, modifier, formFactor, isFavourite, onHold)
    } else {
        ChannelListRow(channel, preview, metrics, onOpen, onPlay, modifier, formFactor, isFavourite, onHold)
    }
}

/**
 * A channel under a thumb: a hairline-bottomed row with two tap targets.
 *
 * The left region — logo, name, what is new, and the newest video's title —
 * opens the channel. The round button on the right, wearing that video's own
 * artwork, plays it. They are twenty dp apart because they go to different
 * places (see [ChannelMetrics.rowTargetGap]).
 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun ChannelListRow(
    channel: Source,
    preview: ChannelPreview?,
    metrics: ChannelMetrics,
    onOpen: (Source) -> Unit,
    onPlay: (VideoItem) -> Unit,
    modifier: Modifier,
    formFactor: FormFactor,
    isFavourite: Boolean = false,
    onHold: ((Source) -> Unit)? = null
) {
    val tokens = kidTokens
    val latest = preview?.latest
    val newLabel = newCountLabel(preview?.newCount ?: 0)
    Column(modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
        ) {
            val interaction = remember { MutableInteractionSource() }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .pressScale(interaction)
                    .tvFocusHighlight(cornerRadius = 12.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .combinedClickable(
                        interactionSource = interaction,
                        indication = LocalIndication.current,
                        onClick = { onOpen(channel) },
                        onLongClick = onHold?.let { hold -> { hold(channel) } }
                    )
                    .then(if (onHold != null) Modifier.dpadLongPress { onHold(channel) } else Modifier)
                    // Vertical only. The 4 dp of horizontal inset this used to
                    // add sat INSIDE the page gutter, so a channel row started
                    // 4 dp right of the Surprise card and the sort chips above
                    // it - the one step left on this page once the gutter was
                    // one number, and visible as a ragged left edge on a real
                    // phone. The ripple still has its rounded corners and its
                    // vertical breathing room.
                    .padding(vertical = 4.dp)
            ) {
                ChannelArt(channel.avatarUrl, channel.name, size = metrics.art)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            channel.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = if (formFactor.isTv) tvTypeUnits(18f) else 15.5.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        // Its own word, after the name rather than inside its
                        // ellipsis, so a long name cannot cut it off.
                        if (channel.kind == SourceKind.PLAYLIST) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "playlist",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                style = monoLabelStyle(formFactor)
                            )
                        }
                        if (newLabel.isNotEmpty()) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                newLabel,
                                color = tokens.action,
                                maxLines = 1,
                                style = monoLabelStyle(formFactor)
                            )
                        }
                    }
                    if (latest != null) {
                        // The rail card's title, in the rail card's two-line
                        // box, so every row on this list is the same height
                        // whether a title takes one line or two.
                        CardTitle(
                            latest.video.title,
                            style = railCardTitleStyle(formFactor)
                        )
                        // No channel name here: the line above already is the
                        // channel. Through videoMeta so the parent's "show when
                        // a video came out" switch still governs it.
                        val age = videoAgeMeta(latest.video.publishedAt)
                        if (age.isNotEmpty() || latest.isFinished()) {
                            CardMetaRow(age, watched = latest.isFinished(), style = cardMetaStyle(formFactor))
                        }
                    }
                }
            }
            // Hidden while the page rests: a ▶ on a break is a promise the
            // player would refuse. The row itself stays a door to the channel.
            if (latest != null && !LocalResting.current) {
                Spacer(Modifier.width(metrics.rowTargetGap))
                NewestPlayButton(latest, metrics.rowPlay) { onPlay(latest) }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/**
 * The round button on a channel row: the newest video's own artwork under a
 * scrim, with a play triangle on it.
 *
 * The artwork rather than a plain accent circle because it is the one thing on
 * the row that says *what* pressing it plays — and a five-year-old reads the
 * picture long before the title beside it.
 */
@Composable
private fun NewestPlayButton(item: VideoItem, size: Dp, onPlay: () -> Unit) {
    val tokens = kidTokens
    val interaction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .pressScale(interaction)
            .tvFocusHighlight(cornerRadius = size / 2)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(interactionSource = interaction, indication = LocalIndication.current) { onPlay() }
    ) {
        PosterImage(item.video.thumbnailUrl, "Play ${item.video.title}", Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(tokens.artworkScrim.copy(alpha = 0.42f)))
        PlayTriangle(size, tokens.onArtwork)
    }
}

/**
 * The play mark, drawn rather than set as "▶".
 *
 * Same fractions as the launcher tile and the hero card's circle: the glyph's
 * side bearings and line-height padding put it visibly off-centre, and these
 * put the triangle's centroid — not its bounding box — on the middle, which is
 * what the eye reads as centred.
 */
@Composable
private fun PlayTriangle(size: Dp, color: androidx.compose.ui.graphics.Color) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val triangle = Path().apply {
            moveTo(w * 0.38f, h * 0.28f)
            lineTo(w * 0.76f, h * 0.50f)
            lineTo(w * 0.38f, h * 0.72f)
            close()
        }
        drawPath(triangle, color)
    }
}

/**
 * A channel under a remote: its art as a wide picture tile, the name beneath,
 * and a dot in the action colour when something new has landed.
 *
 * Wide rather than the square a logo actually is, because the design's grid is
 * wide and because the pinned hero already crops channel art this way on the
 * home screen — one crop rule, not two.
 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun ChannelPictureTile(
    channel: Source,
    isNew: Boolean,
    metrics: ChannelMetrics,
    onOpen: (Source) -> Unit,
    modifier: Modifier,
    formFactor: FormFactor,
    isFavourite: Boolean = false,
    onHold: ((Source) -> Unit)? = null
) {
    val interaction = remember { MutableInteractionSource() }
    // No rounded clip on the column itself, only on the art inside it: a
    // corner radius here is a mask over the NAME as well, and an 18 dp arc
    // takes the first letter's left edge off every tile whose label sits near
    // the bottom. The focus ring is already drawn rounded. The label is also
    // inset from the tile's edge (TileName's padding), so it sits inside the
    // ring with air around it rather than on it.
    Column(
        modifier
            .pressScale(interaction)
            .tvFocusHighlight(cornerRadius = 18.dp)
            .combinedClickable(
                interactionSource = interaction, indication = LocalIndication.current,
                onClick = { onOpen(channel) },
                onLongClick = onHold?.let { hold -> { hold(channel) } }
            )
            .then(if (onHold != null) Modifier.dpadLongPress { onHold(channel) } else Modifier)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(metrics.art)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            // The channel's letter in place of a picture the crawl has not
            // fetched yet (channelInitial in :core, as every face draws it).
            // Instead of PosterImage, not under it: its placeholder would
            // paint over the letter.
            if (channel.avatarUrl.isNullOrBlank()) Text(
                channelInitial(channel.name),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center)
            ) else PosterImage(channel.avatarUrl, channel.name, Modifier.fillMaxSize())
            if (isFavourite) Text("❤️", Modifier.align(Alignment.TopStart).padding(10.dp))
            if (isNew) Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .size(metrics.newDot)
                    .background(kidTokens.action, CircleShape)
            )
        }
        // Two lines in a fixed box, so every grid row is the same height.
        TileName(
            channel.name,
            tvTileLabelStyle(),
            TvTileLabelPadding,
            marker = if (channel.kind == SourceKind.PLAYLIST) "playlist" else null
        )
    }
}

/**
 * "Surprise me" as a card, at the top of the phone's Channels tab: a raised
 * surface, a 52 dp tile in the action colour, and a line saying what it does.
 * Bigger than the home's outlined pill on purpose — here it is the first thing
 * on the page rather than one control among several above a feed.
 */
@Composable
private fun SurpriseCard(onSurprise: () -> Unit, formFactor: FormFactor = LocalFormFactor.current) {
    val tokens = kidTokens
    val interaction = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .pressScale(interaction)
            // KidGeometry's SURPRISE_* numbers: the browser draws this card from them too.
            .tvFocusHighlight(cornerRadius = KidGeometry.SURPRISE_RADIUS.dp)
            .clip(RoundedCornerShape(KidGeometry.SURPRISE_RADIUS.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(interactionSource = interaction, indication = LocalIndication.current) { onSurprise() }
            .padding(KidGeometry.SURPRISE_PAD.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(KidGeometry.SURPRISE_ART.dp)
                .background(tokens.action, RoundedCornerShape(KidGeometry.SURPRISE_ART_RADIUS.dp))
        ) {
            Icon(
                YosemiteIcons.Dice, contentDescription = null, tint = tokens.onAction,
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(
                KidSurface.surface("surprise").title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = if (formFactor.isTv) tvTypeUnits(22f) else 17.sp,
                    fontWeight = FontWeight.Bold
                )
            )
            // The browser's card says the same line under the same title.
            Text(
                KidWords.SURPRISE_LINE,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = cardMetaStyle(formFactor)
            )
        }
    }
}

/**
 * "Surprise me" as the first cell of the television's grid.
 *
 * First on purpose: the d-pad never has to leave the grid to find it, and the
 * opening focus has a cell that exists whatever the whitelist holds.
 */
@Composable
private fun SurpriseCell(
    metrics: ChannelMetrics,
    onSurprise: () -> Unit,
    modifier: Modifier = Modifier,
    formFactor: FormFactor = LocalFormFactor.current
) {
    val tokens = kidTokens
    val interaction = remember { MutableInteractionSource() }
    // No rounded clip on the column — see [ChannelPictureTile].
    Column(
        modifier
            .pressScale(interaction)
            .tvFocusHighlight(cornerRadius = 18.dp)
            .clickable(interactionSource = interaction, indication = LocalIndication.current) { onSurprise() }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(metrics.art)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(tvUnits(64f)).background(tokens.action, RoundedCornerShape(14.dp))
            ) {
                Icon(
                    YosemiteIcons.Dice, contentDescription = null, tint = tokens.onAction,
                    modifier = Modifier.size(tvUnits(34f))
                )
            }
        }
        // The same label box as a channel's, so the first row lines up.
        TileName("Surprise me", tvTileLabelStyle(), TvTileLabelPadding)
    }
}

/**
 * The parent's pinned sources on the Channels tab: art with a CHANNEL or
 * PLAYLIST badge and the name underneath.
 *
 * The badge says the *kind* rather than repeating "PINNED", which the heading
 * directly above it has already said — what a kid cannot tell from the picture
 * is whether pressing it opens a channel or a fixed list of videos.
 */
@Composable
private fun PinnedSourceRail(
    items: List<PinnedItem<Source>>,
    metrics: ChannelMetrics,
    onOpen: (Source) -> Unit,
    /**
     * The padding of the grid it sits in, if any: the rail reaches past it to
     * the grid's clip, so its first tile lines up with the cells below and its
     * ring is not cut ([bleedHorizontally]).
     */
    edge: Dp = 0.dp
) {
    TvWholeTileRow(gap = metrics.gap, lead = if (edge > 0.dp) edge else shelfGutter()) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(metrics.gap),
            contentPadding = PaddingValues(horizontal = if (edge > 0.dp) edge else shelfGutter(), vertical = 6.dp),
            modifier = Modifier
                .then(if (edge > 0.dp) Modifier.bleedHorizontally(edge) else Modifier)
                .dpadHeldScrollThrottle(keys = DPAD_HORIZONTAL)
        ) {
            items(items.size, key = { items[it].source.id }) { i ->
                PinnedSourceTile(items[i], metrics, onOpen)
            }
        }
    }
}

@Composable
private fun PinnedSourceTile(
    item: PinnedItem<Source>,
    metrics: ChannelMetrics,
    onOpen: (Source) -> Unit,
    formFactor: FormFactor = LocalFormFactor.current
) {
    val tokens = kidTokens
    val interaction = remember { MutableInteractionSource() }
    // No rounded clip on the column — see [ChannelPictureTile].
    Column(
        Modifier
            .width(metrics.pinnedWidth)
            .pressScale(interaction)
            .tvFocusHighlight(cornerRadius = 14.dp)
            .clickable(interactionSource = interaction, indication = LocalIndication.current) {
                onOpen(item.source)
            }
    ) {
        Box(
            Modifier
                .width(metrics.pinnedWidth)
                .height(metrics.pinnedHeight)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            PosterImage(item.source.avatarUrl, item.source.name, Modifier.fillMaxSize())
            Text(
                (if (item.source.kind == SourceKind.PLAYLIST) "playlist" else "channel").uppercase(),
                color = tokens.onArtwork,
                maxLines = 1,
                // The design's smallest micro-label, not the count's: the tile
                // is 108 dp wide and the badge at count size very nearly fills
                // it, which turns a corner flag into a caption.
                style = monoLabelStyle(formFactor).copy(
                    fontSize = if (formFactor.isTv) tvTypeUnits(11.5f) else 9.5.sp
                ),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .background(tokens.artworkScrim, RoundedCornerShape(5.dp))
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            )
        }
        TileName(
            item.source.name,
            channelNameStyle(formFactor).copy(fontWeight = FontWeight.Bold),
            Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 8.dp)
        )
    }
}

/**
 * The sticky filter bar on the phone's Channels tab.
 *
 * A surface of its own rather than a transparent band: the page behind it is
 * a wash on "My colour", and a flat rectangle of the ground colour scrolling
 * over a gradient shows a seam. The tab bar solves the same problem the same
 * way — a raised container plus one hairline rule.
 */
@Composable
private fun ChannelFilterBar(
    sort: String,
    onSort: ((String) -> Unit)?,
    shelfChips: @Composable RowScope.() -> Unit
) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)) {
        Box(Modifier.padding(horizontal = shelfGutter(), vertical = 6.dp)) {
            ChannelSortChips(sort, onSort ?: {}, extras = shelfChips)
        }
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

// --- the channel page ------------------------------------------------------

/**
 * The top of a channel's page: the channel's art and name over a mono line of
 * what is here, then the three things a kid can do without reading anything —
 * play the newest video, play one they loved, or be surprised.
 *
 * Emitted into the grid that draws the rest of the page, so the whole thing
 * scrolls as one rather than as a block bolted above a scrolling grid.
 */
internal fun LazyGridScope.channelBlock(
    source: Source,
    meta: String,
    onNewest: (() -> Unit)?,
    onFavorite: (() -> Unit)?,
    onSurprise: () -> Unit,
    /** Where the remote lands when the page opens: the first card drawn. */
    firstFocus: FocusRequester? = null
) {
    item(key = "ch:block", span = { GridItemSpan(maxLineSpan) }) {
        TvShelfUnit { ChannelHeadBlock(source, meta, onNewest, onFavorite, onSurprise, firstFocus) }
    }
}

@Composable
private fun ChannelHeadBlock(
    source: Source,
    meta: String,
    onNewest: (() -> Unit)?,
    onFavorite: (() -> Unit)?,
    onSurprise: () -> Unit,
    firstFocus: FocusRequester?,
    formFactor: FormFactor = LocalFormFactor.current
) {
    val metrics = channelMetrics(formFactor)
    // A television has the width to put the actions beside the channel; a
    // phone stacks them, which is what the design draws on each.
    if (formFactor.isTv) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
        ) {
            Column(Modifier.weight(1f)) {
                ChannelIdentity(source, meta, metrics, formFactor)
                ChannelAbout(source.about, formFactor)
            }
            Spacer(Modifier.width(24.dp))
            // Three cards a shade wider than they are tall, plus their two
            // gaps: "square-ish" is what the design draws, and a weight here
            // would give each of them a third of the panel.
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.width(metrics.actionCard * 3.4f)
            ) {
                ChannelActionCards(metrics, onNewest, onFavorite, onSurprise, firstFocus)
            }
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            ChannelIdentity(source, meta, metrics, formFactor)
            ChannelAbout(source.about, formFactor)
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ChannelActionCards(metrics, onNewest, onFavorite, onSurprise, firstFocus)
            }
        }
    }
}

/**
 * What the channel says about itself, in the channel's own words — three
 * lines of it, and the rest behind "More".
 *
 * The words are the channel's; the *routes* in them are not. Everything that
 * could take a child somewhere a parent did not allow — links, bare domains,
 * @handles, e-mail addresses — is gone before this ever sees the string
 * ([Source.about] is stripped at the extractor boundary by
 * `SafeText.forKids`, and guard 52 holds it there). So this composable can be
 * what it looks like: a paragraph.
 *
 * Collapsed by default because a channel description is nearly always longer
 * than a kid will read, and the three things they came to press sit directly
 * underneath it. The toggle appears only when there is actually more — a
 * "More" that reveals nothing is worse than no More at all.
 */
@Composable
private fun ChannelAbout(
    text: String?,
    formFactor: FormFactor = LocalFormFactor.current
) {
    if (text.isNullOrBlank()) return
    var expanded by remember(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = if (formFactor.isTv) tvUnits(14f) else 10.dp)
    ) {
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_ABOUT_LINES,
            overflow = TextOverflow.Ellipsis,
            // Only the collapsed pass can tell us whether there is more; the
            // expanded one never overflows, so its answer must not be taken.
            onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = if (formFactor.isTv) tvTypeUnits(19f) else 13.5.sp,
                lineHeight = if (formFactor.isTv) tvTypeUnits(26f) else 19.sp
            )
        )
        if (overflows || expanded) {
            Text(
                if (expanded) "Less" else "More",
                color = kidTokens.action,
                maxLines = 1,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = if (formFactor.isTv) tvTypeUnits(18f) else 13.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                modifier = Modifier
                    .padding(top = 2.dp)
                    // A remote has to be able to reach it, and a thumb has to
                    // be able to hit it: the 44 dp floor comes from the height,
                    // not from the two words.
                    .heightIn(min = 44.dp)
                    .tvFocusHighlight(cornerRadius = 8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(
                        interactionSource = interaction,
                        indication = LocalIndication.current
                    ) { expanded = !expanded }
                    .padding(horizontal = 8.dp, vertical = 11.dp)
            )
        }
    }
}

/** Three lines: enough for what the channel is, short of the link list that follows it. */
private const val COLLAPSED_ABOUT_LINES = 3

@Composable
private fun ChannelIdentity(
    source: Source,
    meta: String,
    metrics: ChannelMetrics,
    formFactor: FormFactor
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ChannelArt(source.avatarUrl, source.name, size = metrics.pageArt)
        Spacer(Modifier.width(if (formFactor.isTv) 20.dp else 14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                source.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontSize = if (formFactor.isTv) tvTypeUnits(30f) else 21.sp,
                    lineHeight = if (formFactor.isTv) tvTypeUnits(34f) else 26.sp,
                    fontWeight = FontWeight.Bold
                )
            )
            if (meta.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    meta.uppercase(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = monoLabelStyle(formFactor)
                )
            }
        }
    }
}

/** The channel page's action cards, in the order they are drawn. */
internal enum class ChannelAction(val label: String) {
    NEWEST("Newest"),
    FAVORITE("Favorite"),
    SURPRISE("Surprise")
}

/** The row has room for three cards, each a third of it, whichever are drawn. */
internal const val CHANNEL_ACTION_SLOTS = 3

/**
 * The cards a channel page draws, in order: Newest when the page holds a
 * video, Favorite when the kid has hearted one here, and Surprise always.
 * The same on every face that draws the row.
 */
internal fun channelActions(hasNewest: Boolean, hasFavorite: Boolean): List<ChannelAction> =
    listOfNotNull(
        ChannelAction.NEWEST.takeIf { hasNewest },
        ChannelAction.FAVORITE.takeIf { hasFavorite },
        ChannelAction.SURPRISE
    )

/**
 * The three square action cards ([channelActions]).
 *
 * Equal width, by weight, so they stay equal on a panel that is not the one
 * this was drawn against. Favorite appears only when the kid actually has a
 * favourite on this channel — an empty shelf collapses without trace
 * everywhere else in this app, and a card that does nothing is worse than a
 * card that is not there, especially for a five-year-old who will press it.
 *
 * A missing card gives up its slot at the END of the row: the cards that are
 * there sit together from the start, each still a third of the row, because
 * two cards stretched across three slots are a different and worse row. The
 * hole it used to leave between Newest and Surprise read as broken (ux-10).
 * The first card drawn is where the remote lands when the page opens (tv-07),
 * so OK on arrival plays the newest video.
 */
@Composable
private fun RowScope.ChannelActionCards(
    metrics: ChannelMetrics,
    onNewest: (() -> Unit)?,
    onFavorite: (() -> Unit)?,
    onSurprise: () -> Unit,
    firstFocus: FocusRequester?
) {
    val tokens = kidTokens
    val actions = channelActions(onNewest != null, onFavorite != null)
    actions.forEachIndexed { i, action ->
        val m = Modifier.weight(1f)
            .then(if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier)
        when (action) {
            ChannelAction.NEWEST -> ChannelActionCard(action.label, metrics, m, onNewest!!) {
                PlayTriangle(metrics.actionCard * 0.34f, tokens.action)
            }
            ChannelAction.FAVORITE -> ChannelActionCard(action.label, metrics, m, onFavorite!!) {
                Icon(
                    YosemiteIcons.Favorite, contentDescription = null, tint = tokens.action,
                    modifier = Modifier.size(metrics.actionCard * 0.26f)
                )
            }
            ChannelAction.SURPRISE -> ChannelActionCard(action.label, metrics, m, onSurprise) {
                Icon(
                    YosemiteIcons.Dice, contentDescription = null, tint = tokens.action,
                    modifier = Modifier.size(metrics.actionCard * 0.26f)
                )
            }
        }
    }
    repeat(CHANNEL_ACTION_SLOTS - actions.size) { Spacer(Modifier.weight(1f)) }
}

@Composable
private fun ChannelActionCard(
    label: String,
    metrics: ChannelMetrics,
    modifier: Modifier,
    onClick: () -> Unit,
    formFactor: FormFactor = LocalFormFactor.current,
    glyph: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .height(metrics.actionCard)
            .pressScale(interaction)
            .tvFocusHighlight(cornerRadius = 16.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(interactionSource = interaction, indication = LocalIndication.current) { onClick() }
            .padding(horizontal = 6.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(metrics.actionCard * 0.42f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        ) { glyph() }
        Spacer(Modifier.height(8.dp))
        Text(
            label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleSmall.copy(
                fontSize = if (formFactor.isTv) tvTypeUnits(18f) else 14.sp,
                fontWeight = FontWeight.Bold
            )
        )
    }
}

/**
 * The rule, the "Videos" heading with its mono count and the Watched pill, and
 * the kid's sort chips under it.
 *
 * The pill replaces the History tile that used to sit at the head of the grid:
 * same destination, same count, but in the header where the design puts it and
 * where it does not have to be scrolled past to reach the videos.
 */
internal fun LazyGridScope.channelVideosHeader(
    count: Int,
    watched: Int,
    onWatched: (() -> Unit)?,
    filter: String,
    onFilter: ((String) -> Unit)?,
    title: String = "Videos",
    isTv: Boolean = false
) {
    // One item: the rule, the heading and the chips are one shelf's head, and
    // a television settles them as one (TvShelfUnit).
    item(key = "all:head", span = { GridItemSpan(maxLineSpan) }) {
        TvShelfUnit(spacing = channelShelfGap(isTv)) {
            ShelfRule()
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(Modifier.weight(1f)) { ShelfHeader(title, count) }
                if (watched > 0 && onWatched != null) WatchedPill(watched, onWatched)
            }
            if (onFilter != null) Box(Modifier.padding(bottom = 6.dp)) { VideoFilterChips(filter, onFilter) }
        }
    }
}

/** "Watched 2": the way to this channel's own history, and back. */
@Composable
private fun WatchedPill(
    count: Int,
    onOpen: () -> Unit,
    formFactor: FormFactor = LocalFormFactor.current
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .height(if (formFactor.isTv) 40.dp else 36.dp)
            .tvFocusHighlight(cornerRadius = 18.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(interactionSource = interaction, indication = LocalIndication.current) { onOpen() }
            .padding(horizontal = 12.dp)
    ) {
        Icon(
            YosemiteIcons.History, contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(7.dp))
        Text(
            "Watched $count",
            maxLines = 1,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = if (formFactor.isTv) tvTypeUnits(16f) else 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        )
    }
}

/**
 * The kid's favourite on this channel, if they have one.
 *
 * Pure so the "which one" rule is a test rather than a guess: the first
 * hearted video in the list the page is already showing, which is the channel's
 * own order — so the card plays something the kid can see, not a random pick
 * out of a set they cannot inspect.
 */
internal fun favoriteOf(items: List<VideoItem>, watchlisted: Set<String>): VideoItem? =
    items.firstOrNull { it.video.url in watchlisted }
