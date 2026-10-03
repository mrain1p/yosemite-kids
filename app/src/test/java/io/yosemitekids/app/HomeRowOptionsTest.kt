package io.yosemitekids.app

import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.WhitelistEntry
import io.yosemitekids.app.ui.HomeSection
import io.yosemitekids.app.ui.HomeShelf
import io.yosemitekids.app.ui.RowOption
import io.yosemitekids.app.ui.addableRows
import io.yosemitekids.app.ui.rowNotShown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The phone's row editor offers a kid only the rows that kid can see, and
 * says so of a saved row that will not draw - the honest half of
 * `HomeRows.withOrder` failing closed, as the pins editor already does it.
 */
class HomeRowOptionsTest {

    private val one = WhitelistEntry("UC1", "https://www.youtube.com/channel/UC1", "One", SourceKind.CHANNEL)
    private val two = WhitelistEntry("UC2", "https://www.youtube.com/channel/UC2", "Two", SourceKind.CHANNEL, profileIds = setOf("mia"))
    private val entries = listOf(one, two)
    private val options = listOf(
        RowOption("channel:UC1", "One", "UC1"),
        RowOption("playlist:PL1", "Songs · One", "UC1"),
        RowOption("channel:UC2", "Two", "UC2"),
        RowOption("playlist:PL2", "Stories · Two", "UC2")
    )

    @Test
    fun theAddListOffersOnlyRowsThisKidCanSee() {
        val home = listOf(HomeSection(HomeShelf.VIDEOS), HomeSection("channel:UC1"))
        assertEquals(listOf("playlist:PL1"), addableRows(options, home, entries, "leo").map { it.id })
        assertEquals(
            "Mia sees both channels",
            listOf("playlist:PL1", "channel:UC2", "playlist:PL2"),
            addableRows(options, home, entries, "mia").map { it.id }
        )
    }

    @Test
    fun aSavedRowThatWillNotDrawSaysWhy() {
        assertEquals("Not shown — this kid can’t see it any more", rowNotShown("channel:UC2", options, entries, "leo"))
        assertEquals("Not shown — this kid can’t see it any more", rowNotShown("playlist:PL2", options, entries, "leo"))
        assertEquals("That channel is no longer on the list", rowNotShown("channel:UC9", options, entries, "leo"))
        assertNull(rowNotShown("channel:UC1", options, entries, "leo"))
        assertNull("a playlist no option names is not judged here", rowNotShown("playlist:PL9", options, entries, "leo"))
    }
}
