package io.yosemitekids.app

import androidx.compose.ui.unit.dp
import io.yosemitekids.app.ui.FormFactor
import io.yosemitekids.app.ui.TV_SNAP_FLOOR
import io.yosemitekids.app.ui.TV_SNAP_LEAD
import io.yosemitekids.app.ui.TV_VIDEO_GRID_GAP
import io.yosemitekids.app.ui.channelMetrics
import io.yosemitekids.app.ui.shelfSnapDistance
import io.yosemitekids.app.ui.tvFocusOverflow
import io.yosemitekids.app.ui.tvSnapRunway
import org.junit.Assert.assertEquals
import io.yosemitekids.app.ui.rowTileDistance
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a television page settles a shelf, as values (TvScroll.kt).
 *
 * The column used to settle the focused tile a quarter of the way down, so
 * the row above it was cut through its art (tv-03, tv-06). The rule is now
 * "the focused shelf's top at the lead line", and these are its edges.
 */
class TvScrollTest {

    @Test
    fun `a shelf below the fold rises to the lead line`() {
        assertEquals(288f, shelfSnapDistance(offset = 300f, size = 200f, container = 486f, lead = 12f), 0.001f)
    }

    @Test
    fun `a shelf already on the lead line stays put`() {
        assertEquals(0f, shelfSnapDistance(12f, 200f, 486f, 12f), 0.001f)
    }

    @Test
    fun `a shelf above the screen comes back down whole`() {
        assertEquals(-262f, shelfSnapDistance(-250f, 200f, 486f, 12f), 0.001f)
    }

    @Test
    fun `a shelf taller than the room shows its end, where the focus is`() {
        assertEquals(214f, shelfSnapDistance(100f, 600f, 486f, 12f), 0.001f)
    }

    @Test
    fun `the lead clears a focused tile's lift and is no wider than any gap between units`() {
        // The home column and You use TV_SNAP_LEAD itself as their gap.
        assertTrue(tvFocusOverflow(240.dp) <= TV_SNAP_LEAD)
        assertTrue(TV_SNAP_LEAD <= channelMetrics(FormFactor.Tv).gap)
        assertTrue(TV_SNAP_LEAD <= TV_VIDEO_GRID_GAP)
    }

    @Test
    fun `a page that fits on one screen gets no runway, so it never moves`() {
        assertEquals(0.dp, tvSnapRunway(486.dp, long = false))
    }

    @Test
    fun `a long page's shortest row can still reach the lead line`() {
        for (v in listOf(300.dp, 426.dp, 486.dp)) {
            assertEquals(TV_SNAP_FLOOR, v - tvSnapRunway(v, true) - TV_SNAP_LEAD)
        }
    }

    /** A row settles whole tiles at its left edge: the tile before focus starts where the first rests. */
    @Test
    fun aRowSettlesWholeTilesAtItsLead() {
        val lead = 12f; val gap = 14f; val size = 236f; val container = 1200f
        val period = size + gap
        // The fifth tile, wherever it is now, settles k whole tiles in.
        val offset = 900f
        val target = offset - rowTileDistance(offset, size, container, lead, gap)
        val k = (target - lead) / period
        assertEquals(k.toDouble(), Math.round(k).toDouble(), 1e-4)
        assert(k >= 1f) { "one tile in, so a held Left has a tile composed behind focus" }
        assert(target + size <= container) { "the focused tile is whole" }
        // A row too narrow for one tile before focus puts focus at the lead.
        assertEquals(500f - lead, rowTileDistance(500f, 236f, 400f, lead, gap), 1e-3f)
    }
}
