package io.yosemitekids.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** How much a focused tile grows on a television ([tvFocusHighlight]). */
internal const val TV_FOCUS_SCALE = 1.06f

/** The width of the accent ring around a focused tile ([tvFocusHighlight]). */
internal val TV_FOCUS_RING = 3.dp

/**
 * The room a container that clips leaves around its tiles on a television, so
 * a focused tile's lift and ring are never cut: at least [tvFocusOverflow] of
 * the widest tile it holds (`TvNavRailTest` checks each surface).
 */
internal val TV_FOCUS_EDGE = 12.dp

/**
 * How far a focused tile's edge and ring reach past its own box: half the
 * growth on each side plus the ring. A container that clips must inset its
 * tiles at least this much, or the ring (and a label at the tile's edge) is cut.
 */
internal fun tvFocusOverflow(tile: Dp): Dp = tile * ((TV_FOCUS_SCALE - 1f) / 2f) + TV_FOCUS_RING

/**
 * Lets a row reach [by] past each side of its parent. A rail inside a padded
 * grid then reaches the grid's own clip, so its first tile lines up with the
 * cells (its own content padding puts it back in line) and its ring is not cut.
 */
internal fun Modifier.bleedHorizontally(by: Dp): Modifier = layout { m, c ->
    if (!c.hasBoundedWidth) {
        val p = m.measure(c)
        return@layout layout(p.width, p.height) { p.place(0, 0) }
    }
    val px = by.roundToPx()
    val p = m.measure(c.copy(minWidth = c.minWidth + 2 * px, maxWidth = c.maxWidth + 2 * px))
    layout(c.maxWidth, p.height) { p.place(-px, 0) }
}

/**
 * Where the remote is: the focused item grows a little, lifts on a shadow,
 * and takes a thin ring in the kid's accent colour, following its own corner
 * radius. Motion carries the signal and the ring confirms it — a thick white
 * box did all the work before, and read as a wireframe laid over the art
 * whatever it sat on. [onFocusChange] lets tiles react (e.g. a dimmed card
 * that lights up).
 *
 * The scale is a render-layer transform, so layout never moves and
 * neighbouring rows stay put.
 */
@Composable
internal fun Modifier.tvFocusHighlight(
    /**
     * The item's own corner radius, so the ring follows its shape. First in
     * the list on purpose: callers pass [onFocusChange] as a trailing lambda.
     */
    cornerRadius: androidx.compose.ui.unit.Dp = 14.dp,
    onFocusChange: ((Boolean) -> Unit)? = null
): Modifier {
    var focused by remember { mutableStateOf(false) }
    // Motion first, ring second. A TV tells you where you are the way a
    // streaming app does: the thing you're on grows and lifts, and the ring
    // is a thin accent that confirms it — not a thick white box doing all
    // the work regardless of what it sits on.
    val scale by androidx.compose.animation.core.animateFloatAsState(
        if (focused) TV_FOCUS_SCALE else 1f,
        androidx.compose.animation.core.spring(
            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioLowBouncy,
            stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow
        ),
        label = "focusScale"
    )
    val ring by androidx.compose.animation.core.animateDpAsState(
        if (focused) TV_FOCUS_RING else 0.dp,
        androidx.compose.animation.core.tween(120), label = "focusRing"
    )
    val accent = MaterialTheme.colorScheme.primary
    val shape = RoundedCornerShape(cornerRadius)
    return this
        .onFocusChanged {
            val now = it.isFocused || it.hasFocus
            focused = now
            onFocusChange?.invoke(now)
        }
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            // Lifts the focused item over its neighbours so the ring and the
            // shadow are never clipped by the tile drawn after it.
            shadowElevation = if (focused) 16f else 0f
            this.shape = shape
            clip = false
        }
        .border(width = ring, color = if (focused) accent else Color.Transparent, shape = shape)
}

/** How many times [TvOpeningFocus] asks, and how long it waits between asks. */
internal const val OPENING_FOCUS_TRIES = 20
internal const val OPENING_FOCUS_RETRY_MS = 150L

/**
 * Where the remote lands when a television page opens: [target], once.
 *
 * IT RETRIES, AND THE RETRY IS LOAD-BEARING: a lazy container composes its
 * cells during its next measure, so the first request can land before the
 * requester is attached — and an unattached requestFocus() throws. Short
 * retries cover it; a slow TV needs a couple of seconds. Without them focus
 * resolves to the first focusable in the tree, the rail's Home, which
 * compiles, passes every unit test, and is visible only on a device (tv-07).
 *
 * IT FIRES ONCE per composition: shelves appear and disappear as the kid
 * watches, and a second request would yank focus away from wherever the
 * remote had since put it. [enabled] holds it back until there is something
 * to land on (a loading page's skeleton has nothing).
 */
@Composable
internal fun TvOpeningFocus(target: FocusRequester, enabled: Boolean = true) {
    var landed by remember(target) { mutableStateOf(false) }
    LaunchedEffect(target, enabled) {
        if (!enabled || landed) return@LaunchedEffect
        repeat(OPENING_FOCUS_TRIES) {
            if (runCatching { target.requestFocus() }.isSuccess) {
                landed = true
                return@LaunchedEffect
            }
            kotlinx.coroutines.delay(OPENING_FOCUS_RETRY_MS)
        }
    }
}

/**
 * How often a *held* D-pad key may advance focus in a throttled list, per step.
 * 2.5 steps/sec: fast enough to traverse a long channel, slow enough that titles
 * are readable in flight and each new tile gets a full composition budget.
 * The single knob for held-scroll speed — raise to scroll slower.
 */
internal const val HELD_DPAD_STEP_MS = 400L

/**
 * A low-emphasis action in the settings form. The default TextButton's min
 * height + horizontal padding read as a bare hyperlink and crowd dense rows;
 * this keeps it a real focusable button (TV D-pad, ripple, content desc) at a
 * tighter footprint. Dialog confirm/cancel keeps the standard TextButton.
 */
@Composable
internal fun CompactButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    androidx.compose.material3.TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.tvFocusHighlight(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 10.dp, vertical = 2.dp
        ),
        content = content
    )
}

/** All four directions — for grids, where any held direction moves focus. */
internal val DPAD_ALL_DIRECTIONS =
    setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

/** Horizontal only — for rows, whose vertical moves belong to the outer column. */
internal val DPAD_HORIZONTAL = setOf(Key.DirectionLeft, Key.DirectionRight)

/**
 * Held D-pad speed governor for long lists. The OS auto-repeats a held key every
 * ~50 ms; each repeat moves focus a whole row, which (a) outruns what a TV GPU
 * can compose per frame — the source of held-scroll jank — and (b) flies past
 * content faster than anyone can read. This lets the first press through
 * instantly, then passes at most one repeat per [intervalMs], swallowing the
 * rest; releases and taps are never touched, so deliberate single steps stay
 * instant. Applies only to [keys]; harmless on touch devices (no key events).
 *
 * The pacing matters most for *backward* motion (left/up): the pivot keeps the
 * focused tile near the leading edge, so almost nothing is pre-composed behind
 * it and every backward step must compose its target synchronously — at the raw
 * repeat rate that composition can't keep up and focus visibly sticks.
 */
@Composable
internal fun Modifier.dpadHeldScrollThrottle(
    intervalMs: Long = HELD_DPAD_STEP_MS,
    keys: Set<Key> = DPAD_ALL_DIRECTIONS
): Modifier {
    var lastStepAt by remember { mutableLongStateOf(0L) }
    return this.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || event.key !in keys) {
            return@onPreviewKeyEvent false
        }
        val at = event.nativeKeyEvent.eventTime
        when {
            // A fresh press (or a repeat after the gap) passes and stamps the clock.
            event.nativeKeyEvent.repeatCount == 0 -> { lastStepAt = at; false }
            at - lastStepAt >= intervalMs -> { lastStepAt = at; false }
            else -> true // swallow: focus holds still, the animation keeps its pace
        }
    }
}

/**
 * Guards a menu that a *hold* just opened against the tail of that same hold.
 *
 * Firing the long-press while OK is still down means the rest of the key
 * stream — the remaining auto-repeats and the release — lands on whatever the
 * new window focuses, and Compose's `clickable` reads that repeat-plus-release
 * as a deliberate press: the menu appears and instantly picks its first row.
 * Swallowing the release at the tile can't help, because by then the tile is no
 * longer the focus owner and never sees it.
 *
 * So the menu ignores select entirely until the remote has been let go. A
 * fresh press — [android.view.KeyEvent.getRepeatCount] back at 0, which the
 * tail of an in-flight hold can never produce — opens the gate and passes
 * through, so the first *intentional* press still works with no dead period.
 * Put this on an ancestor of whatever the menu focuses: previews run from the
 * root down, so it sees the event before the button does.
 */
@Composable
internal fun Modifier.ignoreSelectUntilRelease(): Modifier {
    var open by remember { mutableStateOf(false) }
    return this.onPreviewKeyEvent { event ->
        if (open) return@onPreviewKeyEvent false
        val isSelect = event.key == Key.DirectionCenter ||
            event.key == Key.Enter || event.key == Key.NumPadEnter
        if (!isSelect) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
            open = true
            return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyUp) open = true
        true
    }
}

/**
 * TV remote hold-to-act: holding the OK/select button fires [onLongPress] once
 * (and swallows the release so the normal click doesn't also fire). Short
 * presses pass through to the regular clickable.
 *
 * It fires on the *first auto-repeat* — the OS's own hold threshold — while the
 * button is still down, matching touch long-press, where the menu appears under
 * a finger that hasn't lifted yet. Waiting for the release instead reads as a
 * delayed click and leaves the hold with no feedback. The release is then
 * swallowed; even if focus has already moved into the menu by then, a KeyUp
 * with no matching KeyDown can't activate anything.
 */
@Composable
internal fun Modifier.dpadLongPress(onLongPress: () -> Unit): Modifier {
    var fired by remember { mutableStateOf(false) }
    return this.onPreviewKeyEvent { event ->
        val isSelect = event.key == Key.DirectionCenter ||
            event.key == Key.Enter || event.key == Key.NumPadEnter
        if (!isSelect) return@onPreviewKeyEvent false
        when {
            event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 1 -> {
                fired = true
                onLongPress()
                true
            }
            event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount > 1 -> true
            event.type == KeyEventType.KeyUp && fired -> {
                fired = false
                true
            }
            else -> false
        }
    }
}
