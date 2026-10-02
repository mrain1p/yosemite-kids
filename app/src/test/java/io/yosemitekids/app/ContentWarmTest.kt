package io.yosemitekids.app

import io.yosemitekids.app.data.ContentWarm
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.WhitelistEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The tile a home paints before it asks YouTube anything.
 *
 * A refresh no longer resolves every channel, so the cached tile is what a
 * kid sees and what the player drains at — and the drain rate is the
 * parent's, not YouTube's. Which channels a walk asks for, and how it walks
 * them, is `WarmPaceTest` in `:crawl`.
 */
class ContentWarmTest {

    private fun cached(id: String = "UCreal", avatar: String? = "https://img/x", percent: Int = 100) =
        Source(id, "https://www.youtube.com/@real", "Real", avatar, SourceKind.CHANNEL, percent, about = "About")

    private fun entry(label: String? = null, percent: Int = 100) =
        WhitelistEntry("@real", "https://www.youtube.com/@real", label, SourceKind.CHANNEL, percent)

    @Test
    fun `a cached tile wears the entry's multiplier and label`() {
        val tile = ContentWarm.tileFor(entry(label = "Custom", percent = 50), cached())
        assertEquals("Custom", tile.name)
        assertEquals(50, tile.timeMultiplierPercent)
        assertEquals("https://img/x", tile.avatarUrl)
        // The resolved identity stays: the cache key is the canonical UC id,
        // not the @handle the parent pasted.
        assertEquals("UCreal", tile.id)
        assertEquals("About", tile.about)
    }

    @Test
    fun `with no label the resolved name stays`() {
        assertEquals("Real", ContentWarm.tileFor(entry(label = null), cached()).name)
    }

    @Test
    fun `an entry with no tile gets a bare one at its own multiplier`() {
        val tile = ContentWarm.tileFor(entry(percent = 50), null)
        assertEquals(50, tile.timeMultiplierPercent)
        assertNull(tile.avatarUrl)
        assertEquals("@real", tile.name)
        assertEquals("@real", tile.id)
    }

    @Test
    fun `a tile needs resolving only with no row or no picture`() {
        assertTrue(ContentWarm.needsTile(null))
        assertTrue(ContentWarm.needsTile(cached(avatar = null)))
        assertFalse(ContentWarm.needsTile(cached()))
    }
}
