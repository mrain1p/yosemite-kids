package io.yosemitekids.app

import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigMerge
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.Grant
import io.yosemitekids.app.data.FamilyDay
import io.yosemitekids.app.data.Grants
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SyncMeta
import io.yosemitekids.app.data.Whitelist
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * Bonus minutes carried in the config (roadmap 2F).
 *
 * A grant used to be a LAN call and nothing else, so a television asleep at
 * the tap never heard of it. Now each tap is a stamped unit of the config,
 * and these pin the three things that make that safe: the pure accounting
 * (which grants count for whom, on which day, once each), the wire shape,
 * and the merge — two phones granting on one day both land, a day that has
 * passed is tombstoned rather than merely dropped, and the merge is a fixed
 * point of itself, which is what a Push button and the fifteen-minute
 * worker actually exercise.
 */
class GrantsTest {

    private val T = 1_780_000_000_000L
    private val leo = Profile(id = "k1", name = "Leo")

    private fun grant(id: String, kid: String? = "k1", date: String = "2026-09-05", minutes: Int = 15) =
        Grant(id = id, kidId = kid, date = date, minutes = minutes, at = T)

    // --- the pure accounting ----------------------------------------------

    @Test
    fun aGrantCountsForItsKidOnItsDayAndForEveryoneWhenUnnamed() {
        val grants = listOf(
            grant("aaaa0001"),
            grant("aaaa0002", kid = null, minutes = 10),
            grant("aaaa0003", kid = "k2"),
            grant("aaaa0004", date = "2026-09-04")
        )
        assertEquals(25, Grants.minutesFor(grants, "k1", "2026-09-05"))
        assertEquals(25, Grants.minutesFor(grants, "k2", "2026-09-05"))
        assertEquals(10, Grants.minutesFor(grants, "nobody", "2026-09-05"))
        assertEquals(0, Grants.minutesFor(grants, "k1", "2026-09-06"))
    }

    @Test
    fun aTapIsCountedOnceHoweverManyWaysItArrives() {
        val known = listOf(grant("aaaa0001"))
        val again = listOf(grant("aaaa0001"), grant("aaaa0002"))
        assertEquals(listOf("aaaa0002"), Grants.unseen(known, again).map { it.id })
    }

    @Test
    fun expiryIsByCalendarDayText() {
        assertTrue(Grants.expired("2026-09-04", "2026-09-05"))
        assertFalse(Grants.expired("2026-09-05", "2026-09-05"))
        assertFalse(Grants.expired("2026-09-06", "2026-09-05"))
        assertEquals("2026-09-05", FamilyDay.of(1_788_609_600_000L, ZoneId.of("UTC")))
    }

    @Test
    fun aDayCanBeCountedFromTheEpochForBoundingButNothingElse() {
        // What the hub compares a browser's day against, because it reads no
        // calendar of its own. Days, not milliseconds: the hub's own day is
        // its clock divided by 86_400_000, and one day either side of that is
        // the whole of the bound.
        assertEquals(0L, FamilyDay.dayNumber("1970-01-01"))
        assertEquals(1L, FamilyDay.dayNumber("1970-01-02") ?: 0L)
        assertEquals(
            "the epoch day and the day the same instant falls on in UTC must agree",
            1_788_609_600_000L / (24L * 60 * 60 * 1000),
            FamilyDay.dayNumber("2026-09-05")
        )
        // Anything that is not a day at all answers null rather than a
        // number, so a bound built on it refuses rather than accepting zero.
        listOf("", "today", "2026-9-5", "2026-13-40", "2026-09-05T10:00")
            .forEach { assertNull("\"$it\" is not a day", FamilyDay.dayNumber(it)) }
    }

    // --- the window pass ----------------------------------------------------
    //
    // A grant during a blocked window waives that window, and the parent's
    // stats report the minutes as a plain sum — so the pass has to sum too.
    // Moved from :app's WindowPassTest when the fold moved to :core, where the
    // hub folds the same way from the tap.

    @Test
    fun `grants inside a window stack instead of overlapping`() {
        val now = 1_000_000L
        val first = Grants.extendPass(0L, now, 15)
        val second = Grants.extendPass(first, now + 10_000L, 15)
        assertEquals(now + 15 * 60_000L, first)
        assertEquals(now + 30 * 60_000L, second)
    }

    @Test
    fun `a lapsed pass counts from now`() {
        val now = 5_000_000L
        assertEquals(now + 15 * 60_000L, Grants.extendPass(now - 60 * 60_000L, now, 15))
    }

    @Test
    fun `the hub's pass folds today's grants from the tap, in tap order`() {
        val min = 60_000L
        fun tap(id: String, at: Long) = Grant(id = id, kidId = "k1", date = "2026-09-05", minutes = 15, at = at)
        // Given out of order, as a merge may hand them over: the fold sorts by
        // the tap, so the second grant stacks onto the first.
        val now = T + 5 * min
        assertEquals(T + 30 * min, Grants.passUntil(listOf(tap("aaaa0002", T + 5 * min), tap("aaaa0001", T)), now))
        // A pass long lapsed before the next tap buys nothing for the gap.
        assertEquals(T + 15 * min, Grants.passUntil(listOf(tap("aaaa0001", T - 60 * min), tap("aaaa0002", T)), now))
        assertEquals(0L, Grants.passUntil(emptyList(), now))
    }

    @Test
    fun `a tap dated after the hub's now buys no pass until the hub's clock reaches it`() {
        // Dad's phone runs an hour fast: a tap at a real 19:50 says 20:50.
        val min = 60_000L
        val fast = Grant(id = "aaaa0003", kidId = "k1", date = "2026-09-05", minutes = 15, at = T + 60 * min)
        assertEquals("nothing waived from the real tap", 0L, Grants.passUntil(listOf(fast), T))
        assertEquals("and no more than the minutes granted once it is reached",
            T + 75 * min, Grants.passUntil(listOf(fast), T + 60 * min))
        val honest = Grant(id = "aaaa0004", kidId = "k1", date = "2026-09-05", minutes = 15, at = T)
        assertEquals("an honest tap beside it still counts", T + 15 * min, Grants.passUntil(listOf(honest, fast), T))
    }

    // --- the wire ---------------------------------------------------------

    @Test
    fun grantsSurviveTheJsonRoundTripAndMoveTheFingerprint() {
        val without = Whitelist(sources = emptyList(), blockedVideoIds = emptySet(), profiles = listOf(leo))
        val with = without.copy(grants = listOf(grant("aaaa0001"), grant("aaaa0002", kid = null, minutes = 10)))
        val parsed = ConfigJson.fromJson(ConfigJson.toJson(with))
        assertEquals(with.grants, parsed.grants)
        assertNotEquals(
            "a grant must move the hash, or the reconcile never re-pushes it",
            ConfigJson.fingerprint(without), ConfigJson.fingerprint(with)
        )
        assertFalse("a family that never adds time keeps its bytes", ConfigJson.toJson(without).contains("grants"))
    }

    @Test
    fun aMalformedGrantDropsAloneNotTheConfig() {
        val text = """[{"id":"aaaa0001","date":"2026-09-05","minutes":15,"at":1},
                      {"id":"not-hex!","date":"2026-09-05","minutes":15},
                      {"id":"aaaa0003","date":"05/09/2026","minutes":15},
                      {"id":"aaaa0004","date":"2026-09-05","minutes":0}]"""
        assertEquals(listOf("aaaa0001"), ConfigJson.grantsFromJson(text).map { it.id })
        assertTrue(ConfigJson.grantsFromJson("garbage").isEmpty())
    }

    // --- the stamper ------------------------------------------------------

    @Test
    fun aTapMintsItsOwnUnitAndALogLineAndExpiryTombstonesIt() {
        val base = Whitelist(sources = emptyList(), blockedVideoIds = emptySet(), profiles = listOf(leo))
        val tapped = base.copy(grants = listOf(grant("aaaa0001")))
        val stamped = ConfigStamp.stamped(base, base, tapped, T + 1, "Mum's phone", "99887766").config
        assertEquals(T + 1, stamped.sync.at[ConfigStamp.grant("aaaa0001")])
        assertTrue(stamped.sync.log.any { it.text.contains("15 extra minutes") })

        // The next day's first save, on a phone: the grant is gone and
        // tombstoned, never merely dropped — absence never deletes, and a peer
        // still listing it would put it straight back.
        val next = ConfigStamp.stamped(stamped, stamped, stamped, T + 2, "Mum's phone", "99887766", today = "2026-09-06").config
        assertTrue(next.grants.isEmpty())
        assertEquals(T + 2, next.sync.gone[ConfigStamp.grant("aaaa0001")])

        // The hub passes no day and judges nothing.
        val hub = ConfigStamp.stamped(stamped, stamped, stamped, T + 2, "hub", "hub", today = null).config
        assertEquals(1, hub.grants.size)
    }

    // --- the merge --------------------------------------------------------

    private fun doc(w: Whitelist): String = JSONObject(ConfigJson.toJson(w)).put("updatedAt", T).toString(2)

    private fun stampedDoc(base: Whitelist, next: Whitelist, at: Long, by: String): String =
        doc(ConfigStamp.stamped(base, base, next, at, by, by).config)

    @Test
    fun twoPhonesGrantingOnTheSameDayBothLandAndTheKidGetsTheSum() {
        val base = Whitelist(sources = emptyList(), blockedVideoIds = emptySet(), profiles = listOf(leo))
        val mum = stampedDoc(base, base.copy(grants = listOf(grant("aaaa0001", minutes = 15))), T + 1, "mum")
        val dad = stampedDoc(base, base.copy(grants = listOf(grant("bbbb0001", minutes = 10))), T + 2, "dad")

        val merged = ConfigJson.fromJson(ConfigMerge.merge(mum, dad).merged!!)
        assertEquals(setOf("aaaa0001", "bbbb0001"), merged.grants.map { it.id }.toSet())
        assertEquals(25, Grants.minutesFor(merged.grants, "k1", "2026-09-05"))

        // And in the other direction the same document, bytes aside.
        val other = ConfigJson.fromJson(ConfigMerge.merge(dad, mum).merged!!)
        assertEquals(ConfigJson.fingerprint(merged), ConfigJson.fingerprint(other))
    }

    @Test
    fun anExpiredGrantStaysGoneAgainstAStaleCopyAndTheMergeSettles() {
        val base = Whitelist(sources = emptyList(), blockedVideoIds = emptySet(), profiles = listOf(leo))
        val tapped = ConfigStamp.stamped(base, base, base.copy(grants = listOf(grant("aaaa0001"))), T + 1, "mum", "mum").config
        val stale = doc(tapped)
        // The phone's next-day save tombstones it.
        val expired = doc(ConfigStamp.stamped(tapped, tapped, tapped, T + 2, "mum", "mum", today = "2026-09-06").config)

        val out = ConfigMerge.merge(expired, stale)
        assertTrue("a stale copy that never saw the day end must not bring the minutes back",
            ConfigJson.fromJson(out.merged ?: expired).grants.isEmpty())
        val settled = out.merged ?: expired
        assertNull("merging the same stale peer again changes nothing", ConfigMerge.merge(settled, stale).merged)
        assertEquals(T + 2, ConfigJson.fromJson(settled).sync.gone[ConfigStamp.grant("aaaa0001")])
    }

    @Test
    fun theStaleCopyItselfConvergesWhenItMergesTheTombstoneBack() {
        val base = Whitelist(sources = emptyList(), blockedVideoIds = emptySet(), profiles = listOf(leo))
        val tapped = ConfigStamp.stamped(base, base, base.copy(grants = listOf(grant("aaaa0001"))), T + 1, "mum", "mum").config
        val stale = doc(tapped)
        val expired = doc(ConfigStamp.stamped(tapped, tapped, tapped, T + 2, "mum", "mum", today = "2026-09-06").config)

        val onStale = ConfigMerge.merge(stale, expired).merged!!
        assertTrue(ConfigJson.fromJson(onStale).grants.isEmpty())
        assertNull(ConfigMerge.merge(onStale, expired).merged)
        assertEquals(
            ConfigJson.fingerprint(ConfigJson.fromJson(onStale)),
            ConfigJson.fingerprint(ConfigJson.fromJson(ConfigMerge.merge(expired, stale).merged ?: expired))
        )
    }
}
