package io.yosemitekids.app

import io.yosemitekids.app.data.KidReach
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which cached tiles a kid can reach. The tile cache is the whole family's,
 * so a reader that skips this join reaches a sibling's channels — the
 * player's Similar row and its autoplay source both did.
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
}
