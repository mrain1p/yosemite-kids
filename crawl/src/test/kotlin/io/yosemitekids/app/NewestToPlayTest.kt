package io.yosemitekids.app

import io.yosemitekids.app.data.KidHome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What a ▶ on a channel plays, on every face: the pinned hero's circle, the
 * Channels tab's row button, the TV's OK on a pinned card and the browser's
 * play disc all ask KidHome.newestToPlay, so the same press starts the same
 * video on a phone, a television and a tablet. Rows here are (name, date,
 * finished) triples; each face passes its own rows and getters.
 */
class NewestToPlayTest {

    private data class Row(val id: String, val published: Long?, val finished: Boolean = false)

    private fun newest(rows: List<Row>) = KidHome.newest(rows) { it.published }?.id

    private fun toPlay(rows: List<Row>) =
        KidHome.newestToPlay(rows, { it.published }, { it.finished })?.id

    @Test
    fun theNewestIsTheNewestDatedOne() {
        assertEquals("c", newest(listOf(Row("a", 100L), Row("c", 900L), Row("b", 500L))))
    }

    @Test
    fun withNoDatesAtAllTheRowsOwnOrderStands() {
        // Caches and the index arrive newest-first, which the NEW badge
        // already assumes; a list of nulls must not reorder itself.
        assertEquals("a", newest(listOf(Row("a", null), Row("b", null))))
    }

    @Test
    fun anUndatedRowNeverOutranksADatedOne() {
        assertEquals("b", newest(listOf(Row("a", null), Row("b", 10L))))
        assertEquals("b", toPlay(listOf(Row("a", null), Row("b", 10L))))
    }

    @Test
    fun theNewestUnfinishedIsWhatPlays() {
        // The newest is done: the press plays the next newest the child has
        // not finished, not the one they just watched to the end.
        val rows = listOf(Row("A", 3L, finished = true), Row("B", 2L), Row("C", 1L))
        assertEquals("B", toPlay(rows))
    }

    @Test
    fun withEverythingFinishedTheNewestPlays() {
        val rows = listOf(Row("A", 3L, finished = true), Row("B", 2L, finished = true))
        assertEquals("A", toPlay(rows))
    }

    @Test
    fun anEmptyChannelHasNothingToPlay() {
        assertNull(newest(emptyList()))
        assertNull(toPlay(emptyList()))
    }
}
