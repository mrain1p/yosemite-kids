package io.yosemitekids.app.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first

// ---------------------------------------------------------------------------
// HOW A TELEVISION PAGE MOVES VERTICALLY.
//
// The column used to settle the focused TILE a quarter of the way down the
// screen, and whatever filled the space above it was the previous row cut at
// an arbitrary line, through its art (build/shots/tv-03, tv-06). Now the unit
// is the SHELF — its rule, its heading and its row — and the focused shelf's
// top settles at the lead line, so everything above it has left whole. A cut
// only ever happens at the bottom edge, where it says "there is more".
//
// Guard 103 holds the wiring: every page a child browses on a television
// calls TvSnapContainer.
// ---------------------------------------------------------------------------

/**
 * The one spring every television scroll glides on. Spring, not tween:
 * holding the D-pad interrupts the animation on every step, and a tween
 * restarts from zero velocity each time (a pulsing, stop-start feel); a
 * no-bounce spring carries its velocity into the new target.
 */
internal val TV_SCROLL_SPRING: AnimationSpec<Float> =
    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

/**
 * Where a focused shelf's top settles, from the top of the page. At least a
 * focused tile's lift ([tvFocusOverflow] of a 240 dp tile is about 10 dp), and
 * no wider than any snapping container's gap between units, so the unit above
 * is gone rather than showing a sliver.
 */
internal val TV_SNAP_LEAD = 12.dp

/** The shortest unit the end runway must still be able to lift to the lead line. */
internal val TV_SNAP_FLOOR = 64.dp

/**
 * How far to scroll so a unit at [offset] of [size] settles at [lead] in a
 * container of [container]: its top at the lead line, or, when it is taller
 * than the room below the lead, its end at the bottom (where the focus is).
 */
internal fun shelfSnapDistance(offset: Float, size: Float, container: Float, lead: Float): Float {
    val target = if (size > container - lead) container - size else lead
    return offset - target
}

/**
 * The blank space under a long page's last row, so that row can rise to the
 * lead line too. A page that fits on one screen gets none, so it never moves.
 */
internal fun tvSnapRunway(viewport: Dp, long: Boolean): Dp =
    if (!long) 0.dp else (viewport - TV_SNAP_LEAD - TV_SNAP_FLOOR).coerceAtLeast(0.dp)

/**
 * The column's spec: always the lead line. The target never depends on where
 * the unit is now, because the scroll container recomputes it on every frame
 * of the animation, and a "move only if it is not fully visible" rule stops
 * halfway, the moment the unit becomes visible.
 */
@OptIn(ExperimentalFoundationApi::class)
internal class TvShelfSnap(private val leadPx: Float) : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = TV_SCROLL_SPRING
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        shelfSnapDistance(offset, size, containerSize, leadPx)
}

/**
 * How far a television row scrolls so the focused tile settles a whole number
 * of tiles in from the row's lead: the tile before it starts exactly where the
 * row's first tile rests, so the left edge never shows a sliver of a card
 * ("MMER TRAVELS"). One tile in rather than none, because a pivot hugging the
 * edge leaves nothing composed to the left and a held Left stutters (see
 * TvRowPivot); further in when the row is wide enough to hold the 25% pivot.
 * The focused tile is always whole. A row's tiles are one width, so the
 * focused tile's own size is the period. The right end of a row may still
 * show part of the next card: that is the row saying it goes on.
 */
internal fun rowTileDistance(offset: Float, size: Float, container: Float, lead: Float, gap: Float): Float {
    val period = size + gap
    if (period <= 0f || lead + size > container) return offset - lead
    var k = Math.round((TV_ROW_PIVOT * container - lead) / period).coerceAtLeast(1)
    while (k > 0 && lead + k * period + size > container) k--
    return offset - (lead + k * period)
}

/** The fraction of a row's width the focused tile aims for ([rowTileDistance]). */
internal const val TV_ROW_PIVOT = 0.25f

/** [rowTileDistance] for one row, with its lead (start padding) and gap in px. */
@OptIn(ExperimentalFoundationApi::class)
internal class TvRowSnap(private val leadPx: Float, private val gapPx: Float) : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = TV_SCROLL_SPRING
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        rowTileDistance(offset, size, containerSize, leadPx, gapPx)
}

/**
 * A television row that scrolls in whole tiles ([TvRowSnap]): [gap] is the
 * row's spacedBy, [lead] its start padding. On the phone, just the row.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvWholeTileRow(
    gap: Dp,
    lead: Dp = TV_FOCUS_EDGE,
    formFactor: FormFactor = LocalFormFactor.current,
    content: @Composable () -> Unit
) {
    if (!formFactor.isTv) {
        content()
        return
    }
    val density = LocalDensity.current
    val spec = remember(gap, lead, density) { with(density) { TvRowSnap(lead.toPx(), gap.toPx()) } }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/**
 * Anything inside asking to be seen asks for the whole unit instead, plus
 * [extendUp] px above it (a grid's first row taking the head above it along).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.tvShelf(extendUp: () -> Int = { 0 }): Modifier {
    val height = remember { intArrayOf(0) }
    val up by rememberUpdatedState(extendUp)
    val responder = remember {
        object : BringIntoViewResponder {
            override fun calculateRectForParent(localRect: Rect): Rect =
                Rect(localRect.left, -up().toFloat(), localRect.right, height[0].toFloat())

            // Nothing of its own to scroll: the unit only widens the request.
            override suspend fun bringChildIntoView(localRect: () -> Rect?) {}
        }
    }
    return this.onSizeChanged { height[0] = it.height }.bringIntoViewResponder(responder)
}

/**
 * One shelf of a television page: its rule, heading and row, moved as one
 * ([tvShelf]). Inside it a row glides on [TvRowPivot], not on the page's
 * snap. On the phone it is a plain column.
 */
@Composable
internal fun TvShelfUnit(
    modifier: Modifier = Modifier,
    extendUp: () -> Int = { 0 },
    spacing: Dp = 2.dp,
    formFactor: FormFactor = LocalFormFactor.current,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!formFactor.isTv) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing), content = content)
        return
    }
    @OptIn(ExperimentalFoundationApi::class)
    Column(modifier.tvShelf(extendUp), verticalArrangement = Arrangement.spacedBy(spacing)) {
        CompositionLocalProvider(LocalBringIntoViewSpec provides TvRowPivot) { content() }
    }
}

/**
 * A television page that settles a whole shelf at the lead line ([TvShelfSnap])
 * and hands its scroller a bottom [runway][tvSnapRunway] once the page has
 * proved long. A page that fits on one screen never moves. On the phone it is
 * the content with no runway.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvSnapContainer(
    state: ScrollableState,
    modifier: Modifier = Modifier,
    formFactor: FormFactor = LocalFormFactor.current,
    content: @Composable (runway: Dp) -> Unit
) {
    if (!formFactor.isTv) {
        content(0.dp)
        return
    }
    val leadPx = with(LocalDensity.current) { TV_SNAP_LEAD.toPx() }
    val spec = remember(leadPx) { TvShelfSnap(leadPx) }
    // Latched: once the page has been scrollable it keeps its runway, or the
    // runway's own arrival and departure would make the page jump.
    var long by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        snapshotFlow { state.canScrollForward || state.canScrollBackward }.first { it }
        long = true
    }
    BoxWithConstraints(modifier) {
        CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
            content(tvSnapRunway(maxHeight, long))
        }
    }
}
