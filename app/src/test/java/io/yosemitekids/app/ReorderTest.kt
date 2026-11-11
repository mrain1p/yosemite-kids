package io.yosemitekids.app

import io.yosemitekids.app.ui.dropIndex
import io.yosemitekids.app.ui.moved
import io.yosemitekids.app.ui.reorderMoves
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The arithmetic under the parent editors' drag handle (Reorder.kt): where a
 * drop lands, what a move leaves, and what a parent who cannot drag is offered.
 */
class ReorderTest {

    private val rows = listOf(100, 100, 100, 100)

    @Test
    fun aDragUnderHalfARowStaysPut() {
        assertEquals(2, dropIndex(2, 20f, rows, 9))
        assertEquals(2, dropIndex(2, -20f, rows, 9))
        assertEquals(2, dropIndex(2, 0f, rows, 9))
    }

    @Test
    fun pastHalfMovesOnePlace() {
        assertEquals(3, dropIndex(2, 60f, rows, 9))
        assertEquals(1, dropIndex(2, -60f, rows, 9))
        // Half of the next row plus the gap is the line, and the line itself stays.
        assertEquals(2, dropIndex(2, 59f, rows, 9))
        assertEquals(0, dropIndex(2, -170f, rows, 9))
    }

    @Test
    fun aFarDragClamps() {
        assertEquals(0, dropIndex(1, -1000f, rows, 9))
        assertEquals(3, dropIndex(1, 1000f, rows, 9))
        assertEquals(0, dropIndex(0, 5f, emptyList(), 9))
    }

    @Test
    fun rowsOfDifferentHeightsAreCrossedByTheirOwnHalf() {
        // Dragging the first row down past a tall second row needs half of it.
        assertEquals(0, dropIndex(0, 150f, listOf(60, 300, 60), 0))
        assertEquals(1, dropIndex(0, 151f, listOf(60, 300, 60), 0))
    }

    @Test
    fun movedKeepsTheRestInOrder() {
        assertEquals(listOf("a", "d", "b", "c"), listOf("a", "b", "c", "d").moved(3, 1))
        assertEquals(listOf("b", "c", "a", "d"), listOf("a", "b", "c", "d").moved(0, 2))
        assertEquals(listOf("a", "b"), listOf("a", "b").moved(1, 1))
        assertEquals(listOf("a", "b"), listOf("a", "b").moved(0, 5))
    }

    @Test
    fun aParentWhoCannotDragIsOfferedEveryMoveOnce() {
        assertEquals(listOf("Move down" to 1), reorderMoves(0, 3))
        // From the second row, the top is one place up: offered once, as "Move up".
        assertEquals(listOf("Move up" to 0, "Move down" to 2), reorderMoves(1, 3))
        assertEquals(listOf("Move to top" to 0, "Move up" to 2), reorderMoves(3, 3))
        assertEquals(emptyList<Pair<String, Int>>(), reorderMoves(0, 0))
    }

    /**
     * A handle's drag coroutine starts at the first touch (a tap that opens
     * the menu counts) and survives recompositions with the same keys, so a
     * drop that called the lambdas captured then would save an old copy of the
     * rows, for the kid who was selected then. Every gesture callback is read
     * through rememberUpdatedState instead.
     */
    @Test
    fun aDragCommitsThroughTheCallbacksOnScreenNow() {
        val src = listOf(File("src/main/java/io/yosemitekids/app/ui/Reorder.kt"),
            File("app/src/main/java/io/yosemitekids/app/ui/Reorder.kt")).first { it.exists() }.readText()
        for (cb in listOf("onDragStart", "onDrag", "onDragEnd", "onDragCancel")) {
            assertTrue("$cb read through rememberUpdatedState", src.contains("rememberUpdatedState($cb)"))
        }
        val block = src.substringAfter(".pointerInput(").substringBefore(".combinedClickable")
        assertFalse(block.contains("onDragEnd = onDragEnd"))
        assertFalse(block.contains("onDragCancel = onDragCancel"))
        assertTrue(block.contains("end()"))
    }
}
