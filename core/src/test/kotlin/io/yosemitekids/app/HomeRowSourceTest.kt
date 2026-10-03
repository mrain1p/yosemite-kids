package io.yosemitekids.app

import io.yosemitekids.app.data.HomeRows
import io.yosemitekids.app.data.RowSource
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.WhitelistEntry
import io.yosemitekids.app.ui.HomeShelf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The one join both faces resolve a parent-added home row through. Null is
 * the answer that matters: the row is not drawn and, on the phone, not
 * fetched - which is what the phone did for any playlist ref before, while
 * the hub skipped it.
 */
class HomeRowSourceTest {

    private fun channel(id: String, vararg picks: String) =
        WhitelistEntry(id, "https://www.youtube.com/channel/$id", id, SourceKind.CHANNEL, playlistIds = picks.toList())
    private val uc1 = channel("UC1")
    private val listings = mapOf("UC1" to listOf("PL1"), "UC2" to listOf("PL9"))
    private val listed: (WhitelistEntry) -> Collection<String> = { listings[it.id].orEmpty() }
    private val nothingListed: (WhitelistEntry) -> Collection<String> = { emptyList() }

    @Test
    fun `a channel row resolves to the visible entry and to nothing otherwise`() {
        assertEquals(RowSource(uc1, null), HomeRows.rowSource("channel:UC1", listOf(uc1), listed))
        assertNull(HomeRows.rowSource("channel:UC2", listOf(uc1), listed))
    }

    @Test
    fun `a playlist row resolves to the visible channel that lists it`() {
        assertEquals(RowSource(uc1, "PL1"), HomeRows.rowSource("playlist:PL1", listOf(uc1), listed))
    }

    @Test
    fun `a playlist only a hidden channel lists resolves to nothing`() {
        // UC2 lists PL9, but UC2 is not among the channels this kid can see.
        assertNull(HomeRows.rowSource("playlist:PL9", listOf(uc1), listed))
    }

    @Test
    fun `a playlist nobody lists resolves to nothing, so no face fetches it`() {
        assertNull(HomeRows.rowSource("playlist:PL1", listOf(uc1), nothingListed))
    }

    @Test
    fun `a playlist the parent pinned on a visible channel counts as listed`() {
        val picked = channel("UC1", "PL5")
        assertEquals(RowSource(picked, "PL5"), HomeRows.rowSource("playlist:PL5", listOf(picked), nothingListed))
    }

    @Test
    fun `a row naming a whitelisted playlist draws that source, and a shelf resolves to nothing`() {
        val plw = WhitelistEntry("PLW", "https://www.youtube.com/playlist?list=PLW", "W", SourceKind.PLAYLIST)
        assertEquals(RowSource(plw, null), HomeRows.rowSource("playlist:PLW", listOf(uc1, plw), listed))
        assertNull(HomeRows.rowSource(HomeShelf.VIDEOS, listOf(uc1, plw), listed))
    }
}
