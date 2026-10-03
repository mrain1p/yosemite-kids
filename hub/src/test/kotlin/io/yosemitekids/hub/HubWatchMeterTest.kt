package io.yosemitekids.hub

import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.ScreenTime
import io.yosemitekids.app.data.UsageLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Counting minutes for a viewer that can lie.
 *
 * Every device in this project counts its own time and is believed, because
 * the counter lives inside an app a child cannot reach. A browser is not that:
 * a number a page reports is a number a page can choose. So the three
 * properties below are the whole design, and each is a way of cheating that
 * has to fail — spending a minute twice, winding one back, and rotating an
 * identity to get a fresh budget.
 */
class HubWatchMeterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 2026-09-07T09:00:00Z — 2026-09-07 in Auckland, which is the point. */
    private val start = 1_788_771_600_000L
    private var at = start

    private lateinit var dir: File
    private lateinit var usage: HubUsage

    private fun meter(zone: String? = "Pacific/Auckland"): HubWatchMeter {
        dir = tmp.newFolder()
        usage = HubUsage(dir, homeZone = { zone }, now = { at })
        return HubWatchMeter(usage) { at }
    }

    private val kid = "aaaa1111"

    // --- the hub does the timing ----------------------------------------

    @Test
    fun `the first beat plants the mark and credits nothing`() {
        val m = meter()
        assertEquals(0, m.beat("session-a", kid))
        assertEquals("nothing was watched yet", 0, usage.minutesFor(kid, "2026-09-07"))
    }

    @Test
    fun `minutes come from the hub's own clock between beats`() {
        val m = meter()
        m.beat("session-a", kid)
        at += 60_000
        assertEquals(1, m.beat("session-a", kid))
        at += 60_000
        assertEquals(2, m.beat("session-a", kid))
        assertEquals(2, usage.minutesFor(kid, "2026-09-07"))
    }

    @Test
    fun `a replayed beat spends nothing, however many times it arrives`() {
        // The mark moves on every beat, so the same request repeated credits
        // the gap once. A page hammering this cannot buy itself minutes, and
        // — more usefully — cannot be charged for them either.
        val m = meter()
        m.beat("session-a", kid)
        at += 60_000
        assertEquals(1, m.beat("session-a", kid))
        repeat(20) { assertEquals(1, m.beat("session-a", kid)) }
        assertEquals(1, usage.minutesFor(kid, "2026-09-07"))
    }

    @Test
    fun `a long silence credits at most one gap, never the whole of it`() {
        // A closed laptop is the ordinary explanation for a page that stops
        // reporting, and crediting an hour to it would take time from a child
        // who was not watching. The residual — a page that deliberately stops
        // beating and keeps playing — is the media half's problem, not this
        // one's, and it is named in HubWatchMeter's KDoc.
        val m = meter()
        m.beat("session-a", kid)
        at += 60 * 60_000
        assertEquals((HubWatchMeter.MAX_GAP_MS / 60_000L).toInt(), m.beat("session-a", kid))
    }

    @Test
    fun `a clock that steps backwards credits nothing and takes nothing away`() {
        val m = meter()
        m.beat("session-a", kid)
        at += 60_000
        assertEquals(1, m.beat("session-a", kid))
        at -= 30 * 60_000
        assertEquals("a rewound clock must not lower a credited minute", 1, m.beat("session-a", kid))
        assertEquals(1, usage.minutesFor(kid, "2026-09-07"))
    }

    @Test
    fun `the credited figure only ever rises within a day`() {
        val m = meter()
        m.beat("session-a", kid)
        at += 120_000
        assertEquals(2, m.beat("session-a", kid))
        // A second meter for the same browser — the shape a hub restart makes
        // — starts its own accrual, and the ledger's per-cell max means the
        // stored figure cannot fall behind what was already counted.
        val fresh = HubWatchMeter(usage) { at }
        fresh.beat("session-a", kid)
        at += 60_000
        fresh.beat("session-a", kid)
        assertTrue(usage.minutesFor(kid, "2026-09-07") >= 2)
    }

    // --- identity --------------------------------------------------------

    @Test
    fun `a browser's cell is namespaced, so it can never be a device's`() {
        val m = meter()
        val id = m.ledgerId("session-a")
        assertTrue(id, UsageLedger.isWeb(id))
        // And it is derived, not carried: the session string does not appear
        // in the id, so a page that knows another viewer's session still
        // cannot say which cell to look at — or write to one.
        assertFalse(id.contains("session-a"))
        assertEquals("stable for the life of the process", id, m.ledgerId("session-a"))
        assertNotEquals(id, m.ledgerId("session-b"))
        assertNotEquals("a per-process salt, or the id would be guessable", id, meter().ledgerId("session-a"))
    }

    @Test
    fun `switching kid starts a new cell rather than moving minutes`() {
        val m = meter()
        m.beat("session-a", kid)
        at += 60_000
        assertEquals(1, m.beat("session-a", kid))
        // The same browser now watching as a sibling: the accrual restarts, or
        // one child's minutes would land on the other's budget.
        assertEquals(0, m.beat("session-a", "bbbb2222"))
        at += 60_000
        assertEquals(1, m.beat("session-a", "bbbb2222"))
        assertEquals(1, usage.minutesFor(kid, "2026-09-07"))
        assertEquals(1, usage.minutesFor("bbbb2222", "2026-09-07"))
    }

    @Test
    fun `a new day starts a new cell`() {
        val m = meter()
        m.beat("session-a", kid)
        at += 60_000
        assertEquals(1, m.beat("session-a", kid))
        at += 24 * 60 * 60_000
        assertEquals("a fresh day plants a fresh mark", 0, m.beat("session-a", kid))
        assertEquals(1, usage.minutesFor(kid, "2026-09-07"))
        assertEquals(0, usage.minutesFor(kid, "2026-09-08"))
    }

    @Test
    fun `live meters are bounded, because a home network allocates them`() {
        val m = meter()
        repeat(HubWatchMeter.MAX_LIVE + 50) { m.beat("session-$it", kid) }
        assertEquals(HubWatchMeter.MAX_LIVE, m.liveCount())
    }

    // --- the day the hub may not guess ------------------------------------

    @Test
    fun `with no home zone nothing is counted, and the refusal is distinguishable`() {
        // The same answer HubPolicy gives, and the two agree by construction:
        // a kid with rules is not allowed to start, so there are no minutes to
        // file; a kid without them has no budget to file them against. A
        // container that guessed UTC would file a household in Auckland's
        // evening under yesterday, every day, and nothing would throw.
        val m = meter(zone = null)
        assertEquals(-1, m.beat("session-a", kid))
        at += 60_000
        assertEquals(-1, m.beat("session-a", kid))
        assertEquals(0, m.liveCount())
    }

    @Test
    fun `nothing but a browser id can be written through this path`() {
        val m = meter()
        m.beat("session-a", kid)
        at += 60_000
        m.beat("session-a", kid)
        val cells = UsageLedger.parse(usage.exportJson())!!.cells.getValue(kid).getValue("2026-09-07")
        assertEquals(1, cells.size)
        assertTrue(cells.keys.single(), UsageLedger.isWeb(cells.keys.single()))
        // And the direct writer refuses an id outside the namespace, so a
        // caller cannot file a browser's minutes under a device's token.
        assertFalse(usage.recordWeb(kid, "dev-tv", 99))
    }

    @Test
    fun `anyoneWatching is a beat inside the gap, and nothing older`() {
        val m = meter()
        assertFalse(m.anyoneWatching())
        m.beat("browser-a", kid)
        assertTrue("a beat just now is a child watching", m.anyoneWatching())
        at += HubWatchMeter.MAX_GAP_MS - 1
        assertTrue(m.anyoneWatching())
        at += 2
        assertFalse("a browser silent past the gap is a closed tab, not a viewer", m.anyoneWatching())
        m.beat("browser-a", kid)
        assertTrue(m.anyoneWatching())
    }

    // --- the seconds the ledger has not written down --------------------

    @Test
    fun `the unsettled remainder is what makes the last minute honest`() {
        val m = meter()
        val id = m.ledgerId("session-a")
        m.beat("session-a", kid)
        assertEquals("nothing accrued at the first beat", 0L, m.unsettledMs(id, kid))

        at += 90_000
        assertEquals("one whole minute is credited", 1, m.beat("session-a", kid))
        assertEquals(
            "and the other thirty seconds are known but unwritten",
            30_000L, m.unsettledMs(id, kid)
        )
        assertEquals("the ledger is never ahead of what was watched", 1, usage.minutesFor(kid, "2026-09-07"))

        at += 30_000
        assertEquals(2, m.beat("session-a", kid))
        assertEquals("a whole minute settles to nothing outstanding", 0L, m.unsettledMs(id, kid))
    }

    @Test
    fun `the remainder belongs to one child on one day and nobody else`() {
        val m = meter()
        val id = m.ledgerId("session-a")
        m.beat("session-a", kid)
        at += 30_000
        m.beat("session-a", kid)
        assertEquals(30_000L, m.unsettledMs(id, kid))
        assertEquals("a sibling's countdown is not this one's", 0L, m.unsettledMs(id, "bbbb2222"))
        assertEquals("nor is a viewer this hub has never seen", 0L, m.unsettledMs("nobody", kid))
    }

    // --- the sitting the hub measures for a browser -----------------------
    //
    // A device keeps its sitting in preferences; a browser's is kept here, in
    // memory, from the same beats that count its minutes, and moved by the
    // same ScreenTime.afterTick a television's tick calls.

    private val sittingRules = Limits(sessionMinutes = 30, breakMinutes = 15)
    private var grantIds: Set<String> = emptySet()

    private fun sittingMeter(zone: String? = "Pacific/Auckland"): HubWatchMeter {
        dir = tmp.newFolder()
        usage = HubUsage(dir, homeZone = { zone }, now = { at })
        return HubWatchMeter(usage, rulesFor = { HubWatchMeter.SittingRules(sittingRules, grantIds) }) { at }
    }

    /** The first beat plants the mark; then [beats] more, twenty seconds apart. */
    private fun play(m: HubWatchMeter, beats: Int) {
        m.beat("session-a", kid)
        repeat(beats) {
            at += 20_000
            m.beat("session-a", kid)
        }
    }

    @Test
    fun `a sitting is measured from the hub's own beats`() {
        val m = sittingMeter()
        play(m, 90)
        // Ninety beats of twenty seconds is the thirty-minute cap, reached
        // now; the break is the configured fifteen from here.
        assertEquals(at + 15 * 60_000, m.sitting(kid, emptySet()).lockUntil)
    }

    @Test
    fun `beats during a break are not a sitting`() {
        val m = sittingMeter()
        play(m, 90)
        val armed = m.sitting(kid, emptySet())
        repeat(10) {
            at += 20_000
            m.beat("session-a", kid)
        }
        val later = m.sitting(kid, emptySet())
        assertEquals(armed.sittingMs, later.sittingMs)
        assertEquals(armed.lastWatchAt, later.lastWatchAt)
    }

    @Test
    fun `a restart is a fresh sitting`() {
        val m = sittingMeter()
        play(m, 90)
        val fresh = HubWatchMeter(usage, rulesFor = { HubWatchMeter.SittingRules(sittingRules, emptySet()) }) { at }
        assertEquals(ScreenTime.SittingState(), fresh.sitting(kid, emptySet()))
    }

    @Test
    fun `with no rules to read, nothing is measured`() {
        val m = meter()
        play(m, 100)
        assertEquals(ScreenTime.SittingState(), m.sitting(kid, emptySet()))
    }

    @Test
    fun `a grant the meter has not taken lifts its lock, once`() {
        val m = sittingMeter()
        play(m, 90)
        assertEquals("read with the grant, the lock is lifted", 0L, m.sitting(kid, setOf("c0ffee01")).lockUntil)
        assertNotEquals("but a read changes nothing", 0L, m.sitting(kid, emptySet()).lockUntil)

        grantIds = setOf("c0ffee01")
        at += 20_000
        m.beat("session-a", kid)
        assertEquals("a beat that sees the grant keeps the lift", 0L, m.sitting(kid, emptySet()).lockUntil)

        repeat(90) {
            at += 20_000
            m.beat("session-a", kid)
        }
        assertNotEquals("a grant lifts one lock, not every lock after it", 0L, m.sitting(kid, setOf("c0ffee01")).lockUntil)
    }

    @Test
    fun `with no home zone a sitting is still measured and no minute is filed`() {
        val m = sittingMeter(zone = null)
        assertEquals(-1, m.beat("session-a", kid))
        repeat(9) {
            at += 20_000
            assertEquals(-1, m.beat("session-a", kid))
        }
        assertEquals("no day, so no minutes anywhere", null, UsageLedger.parse(usage.exportJson())?.cells?.get(kid))
        assertEquals(1, m.liveCount())
        assertEquals(3 * 60_000L, m.sitting(kid, emptySet()).sittingMs)
    }

    // --- one sitting per kid, however many sessions they claim -------------
    //
    // A child who knows their own password can claim a new session whenever
    // they like - a private tab is enough. A sitting held per session started
    // each of those fresh: the break unarmed, the pass unspent.

    @Test
    fun `a second session picks up the sitting, and the break, where the first left it`() {
        val m = sittingMeter()
        play(m, 90)
        val armed = m.sitting(kid, emptySet())
        assertNotEquals("the first session armed the break", 0L, armed.lockUntil)
        at += 20_000
        assertEquals(0, m.beat("session-b", kid))
        assertEquals("the new session's first beat plants its minutes, not a sitting",
            armed.lockUntil, m.sitting(kid, emptySet()).lockUntil)
    }

    @Test
    fun `two tabs beating together move the sitting once, by the wall clock`() {
        val m = sittingMeter()
        m.beat("session-a", kid)
        m.beat("session-b", kid)
        repeat(45) {
            at += 20_000
            m.beat("session-a", kid)
            m.beat("session-b", kid)
        }
        assertEquals("fifteen minutes on the clock is fifteen minutes sat, not thirty",
            15 * 60_000L, m.sitting(kid, emptySet()).sittingMs)
    }

    @Test
    fun `a sibling's sitting is their own`() {
        val m = sittingMeter()
        play(m, 90)
        assertEquals(ScreenTime.SittingState(), m.sitting("bbbb2222", emptySet()))
    }
}
