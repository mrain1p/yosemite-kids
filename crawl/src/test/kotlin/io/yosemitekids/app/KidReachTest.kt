package io.yosemitekids.app

import io.yosemitekids.app.data.KidReach
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which cached tiles a kid can reach. The tile cache is the whole family's,
 * so a reader that skips this join reaches a sibling's channels — the
 * player's Similar row and its autoplay source both did. Then the two
 * narrower questions the same join answers: what of a channel's own
 * playlist a kid may see, and which downloads on a shared device are a
 * sibling's.
 */
class KidReachTest {

    private val u1 = "https://www.youtube.com/@bluey"
    private val u2 = "https://www.youtube.com/channel/UCeveryone0000000000000"

    private val config = Whitelist(
        sources = listOf(
            WhitelistEntry("@bluey", u1, "Bluey for Emma", SourceKind.CHANNEL, profileIds = setOf("emma")),
            WhitelistEntry("UCeveryone0000000000000", u2, null, SourceKind.CHANNEL)
        ),
        blockedVideoIds = emptySet()
    )

    // Resolution canonicalized the handle to a UC id, and the parent's label
    // renamed the tile: neither the id nor the name matches the entry.
    private val emmas = Source("UCbluey00000000000000000", u1, "Bluey for Emma", null, SourceKind.CHANNEL)
    private val everyones = Source("UCeveryone0000000000000", u2, "Everyone TV", null, SourceKind.CHANNEL)
    private val orphan = Source("UCgone000000000000000000", "https://www.youtube.com/@gone", "Gone", null, SourceKind.CHANNEL)

    @Test
    fun `tiles are joined to the whitelist by URL, not by id or name`() {
        val tiles = listOf(emmas, everyones, orphan)
        assertEquals(listOf(emmas, everyones), KidReach.tilesFor(config, "emma", tiles))
        assertEquals(listOf(everyones), KidReach.tilesFor(config, "leo", tiles))
    }

    @Test
    fun `tile order is kept`() {
        assertEquals(
            listOf(everyones, emmas),
            KidReach.tilesFor(config, "emma", listOf(everyones, orphan, emmas))
        )
    }

    // --- a channel's own playlist ---------------------------------------

    private fun v(id: String, by: String) = Video(Video.watchUrl(id), "Video $id", by, null, 600)

    private val mineChannel = Source("UCmine000000000000000000", "https://www.youtube.com/@mine", "Mine (label)", null, SourceKind.CHANNEL)
    private val minePlaylist = Source("PLmine", "https://www.youtube.com/playlist?list=PLmine", "Songs", null, SourceKind.PLAYLIST)

    @Test
    fun `a channel's own playlist keeps this kid's uploaders and no stranger's`() {
        // The uploader comes from the channel's cached rows, not its tile name,
        // which the parent's label replaced.
        val reach = KidReach.of(listOf(mineChannel to listOf(v("mine0000001", "Mine"))))
        assertTrue(reach.keeps(v("mine0000002", "Mine")))
        assertFalse(reach.keeps(v("strange0001", "Stranger")))
        assertFalse("the label is not an uploader", reach.keeps(v("mine0000003", "Mine (label)")))
    }

    @Test
    fun `a row already on the kid's shelves is kept whoever uploaded it`() {
        val reach = KidReach.of(
            listOf(
                mineChannel to listOf(v("mine0000001", "Mine")),
                // A playlist the parent added: its rows are the kid's by id,
                // but its uploaders vouch for nothing else.
                minePlaylist to listOf(v("strange0001", "Stranger"))
            )
        )
        assertTrue(reach.keeps(v("strange0001", "Stranger")))
        assertFalse(reach.keeps(v("strange0002", "Stranger")))
    }

    @Test
    fun `a blank uploader name reaches nothing`() {
        val reach = KidReach.of(listOf(mineChannel to listOf(v("mine0000001", ""))))
        assertFalse(reach.keeps(v("other000001", "")))
        // ...though the row itself, by id, is still the kid's.
        assertTrue(reach.keeps(v("mine0000001", "")))
    }

    // --- a sibling's downloads ------------------------------------------

    @Test
    fun `siblingTiles is what tilesFor is not`() {
        val tiles = listOf(emmas, everyones, orphan)
        assertEquals(listOf(emmas), KidReach.siblingTiles(config, "leo", tiles))
        assertEquals(emptyList<Source>(), KidReach.siblingTiles(config, "emma", tiles))
        // Two entries for one channel, one restricted to Emma and one for
        // everybody: Leo has that channel, so it is not a sibling's.
        val doubled = config.copy(sources = config.sources + WhitelistEntry("UCbluey00000000000000000", u1, null, SourceKind.CHANNEL))
        assertEquals(emptyList<Source>(), KidReach.siblingTiles(doubled, "leo", tiles))
    }

    @Test
    fun `a download a sibling's source holds is hidden, unless the kid's own source holds it too`() {
        assertEquals(
            setOf("a"),
            KidReach.siblingsOnly(setOf("a", "b", "c"), theirs = sequenceOf("a", "b", "x"), mine = sequenceOf("b", "y"))
        )
    }

    @Test
    fun `a download no source holds stays`() {
        assertTrue(KidReach.siblingsOnly(setOf("z"), theirs = sequenceOf("a"), mine = emptySequence()).isEmpty())
        // Nothing to place reads neither side: they are cache and index files.
        val untouchable = sequence<String> { throw AssertionError("read a sequence it did not need") }
        assertTrue(KidReach.siblingsOnly(emptySet(), untouchable, untouchable).isEmpty())
        // Nothing a sibling holds never reads the kid's own side.
        assertTrue(KidReach.siblingsOnly(setOf("z"), sequenceOf("a"), untouchable).isEmpty())
    }
}
