package io.yosemitekids.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/**
 * Reordering a short list by a handle: the pinned cards and the home's rows.
 *
 * Both editors moved a row with a pair of chevrons, so taking the sixth row
 * to third was six taps, each a save. A drag is one gesture and one save. But
 * a drag is also a gesture some parents cannot make - TalkBack, a switch
 * device, a tremor - and the chevrons served every one of them. So the handle
 * carries the chevrons' moves twice over: as accessibility actions for a
 * screen reader, and as a menu that a plain tap or a long press opens, for a
 * sighted parent who cannot drag (guard 98 keeps both). The console's
 * `dragHandle` is the same control, with the arrow keys for a keyboard.
 */

/**
 * Where a row dragged [dy] pixels from [from] lands, among rows of [heights]
 * spaced [gap] apart: it steps to a neighbour each time it has crossed more
 * than half of that row plus the gap, and stops at either end of the list.
 * Pure, so the arithmetic is tested without a pointer (ReorderTest); the
 * console's `dropIndexAt` is the same steps.
 */
internal fun dropIndex(from: Int, dy: Float, heights: List<Int>, gap: Int = 0): Int {
    if (heights.isEmpty()) return from
    var to = from.coerceIn(0, heights.lastIndex)
    var crossed = 0f
    if (dy > 0f) {
        while (to < heights.lastIndex) {
            val next = heights[to + 1]
            if (dy <= crossed + next / 2f + gap) break
            crossed += next + gap
            to++
        }
    } else if (dy < 0f) {
        while (to > 0) {
            val next = heights[to - 1]
            if (-dy <= crossed + next / 2f + gap) break
            crossed += next + gap
            to--
        }
    }
    return to
}

/** The item at [from] taken out and put back at [to]; everything else keeps its order. */
internal fun <T> List<T>.moved(from: Int, to: Int): List<T> {
    if (from !in indices || to !in indices || from == to) return this
    return toMutableList().also { it.add(to, it.removeAt(from)) }
}

/**
 * The moves a row at [index] of a list ending at [last] can make without a
 * drag, each with the place it ends up. One list, so the screen reader's
 * actions and the tap menu cannot offer different things. "Move to top" only
 * from the third row down: from the second it is "Move up" said twice.
 */
internal fun reorderMoves(index: Int, last: Int): List<Pair<String, Int>> = listOfNotNull(
    if (index > 1) "Move to top" to 0 else null,
    if (index > 0) "Move up" to index - 1 else null,
    if (index < last) "Move down" to index + 1 else null
)

/**
 * A column of [items] a parent reorders by each row's handle. [row] draws one
 * item and places the handle it is given, first in the row by convention.
 * [onMove] is called once per drop, menu pick or accessibility action, with
 * the item's index and where it goes, so an editor saves once per move.
 */
@Composable
internal fun <T> ReorderableColumn(
    items: List<T>,
    key: (T) -> Any,
    name: (T) -> String,
    onMove: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    gap: Dp = 9.dp,
    row: @Composable (item: T, index: Int, handle: @Composable () -> Unit) -> Unit
) {
    val heights = remember { mutableStateMapOf<Any, Int>() }
    var draggingKey by remember { mutableStateOf<Any?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    val gapPx = with(LocalDensity.current) { gap.roundToPx() }

    fun heightList() = items.map { heights[key(it)] ?: 0 }
    val from = draggingKey?.let { k -> items.indexOfFirst { key(it) == k } } ?: -1
    // Where the dragged row would land now: the rows between there and where
    // it started step aside by its height, so the gap it will drop into opens
    // under the finger rather than only after the drop.
    val target = if (from >= 0) dropIndex(from, offset, heightList(), gapPx) else -1
    val shift = if (from >= 0) (heights[draggingKey] ?: 0) + gapPx else 0

    Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
        items.forEachIndexed { i, item ->
            val k = key(item)
            // The runtime's key, spelled out: this function's own [key] parameter shadows it.
            androidx.compose.runtime.key(k) {
                val dy = when {
                    from < 0 -> 0f
                    i == from -> offset
                    i in (from + 1)..target -> -shift.toFloat()
                    i in target until from -> shift.toFloat()
                    else -> 0f
                }
                Box(
                    Modifier
                        .onSizeChanged { heights[k] = it.height }
                        .zIndex(if (i == from) 1f else 0f)
                        .graphicsLayer { translationY = dy }
                ) {
                    row(item, i) {
                        ReorderHandle(
                            index = i,
                            count = items.size,
                            name = name(item),
                            dragKey = k,
                            onMove = onMove,
                            onDragStart = { draggingKey = k; offset = 0f },
                            onDrag = { offset += it },
                            onDragEnd = {
                                val at = items.indexOfFirst { key(it) == k }
                                val to = if (at >= 0) dropIndex(at, offset, heightList(), gapPx) else at
                                draggingKey = null
                                offset = 0f
                                if (at >= 0 && to != at) onMove(at, to)
                            },
                            onDragCancel = { draggingKey = null; offset = 0f }
                        )
                    }
                }
            }
        }
    }
}

/**
 * The handle: six dots in a 44 dp target. Dragged, it moves the row; tapped
 * or long-pressed, it opens the moves as a menu; to a screen reader it offers
 * them as actions. The pointer block is keyed on the row's identity, index and
 * the list's size, or a drag begun after an earlier move would commit with
 * the index the row had before it. Its gesture coroutine outlives
 * recompositions with the same keys (a tap starts it), so it reads every
 * callback through rememberUpdatedState: a drop then commits against the
 * list and the kid on screen now, not the ones there at the first touch.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReorderHandle(
    index: Int,
    count: Int,
    name: String,
    dragKey: Any,
    onMove: (Int, Int) -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    val start by rememberUpdatedState(onDragStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    val cancel by rememberUpdatedState(onDragCancel)
    val moves = reorderMoves(index, count - 1)
    Box {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                // Before the clickable: it watches the focus targets after it.
                .tvFocusHighlight(cornerRadius = 8.dp)
                .clip(RoundedCornerShape(8.dp))
                .semantics {
                    contentDescription = "Move $name"
                    customActions = moves.map { (label, to) ->
                        CustomAccessibilityAction(label) { onMove(index, to); true }
                    }
                }
                .pointerInput(dragKey, index, count) {
                    detectVerticalDragGestures(
                        onDragStart = {
                            menu = false
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            start()
                        },
                        onDragEnd = { end() },
                        onDragCancel = { cancel() },
                        onVerticalDrag = { change, dy -> change.consume(); drag(dy) }
                    )
                }
                .combinedClickable(
                    enabled = moves.isNotEmpty(),
                    onClick = { menu = true },
                    onLongClick = { menu = true }
                )
        ) {
            Icon(
                YosemiteIcons.DragHandle,
                contentDescription = null,
                tint = if (moves.isEmpty()) SettingsPlaceholder else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            moves.forEach { (label, to) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = { menu = false; onMove(index, to) }
                )
            }
        }
    }
}
