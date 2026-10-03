package io.yosemitekids.app

import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.Rulings
import io.yosemitekids.app.data.VideoRulings
import io.yosemitekids.app.data.Whitelist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A ruling on one video, decided once for both faces (guard 87): what an
 * answer replaces, which list wins, and what a family block turns into when
 * only some kids are allowed.
 */
class VideoRulingsTest {

    private val v = "vid00000001"
    private val kids = linkedSetOf("a", "b", "c")
    private val none = Rulings(emptySet(), emptySet(), emptyMap(), emptyMap())

    private fun family(r: Rulings, vararg ids: String) =
        r.applyTo(Whitelist(emptyList(), emptySet(), profiles = ids.map { Profile(id = it, name = it) }))

    @Test
    fun allowingSomeKidsAFamilyBlockedVideoConvertsTheBlock() {
        val r = VideoRulings.allow(none.copy(blocked = setOf(v)), v, setOf("a"), kids)
        assertFalse(v in r.blocked)
        assertEquals(setOf("b", "c"), r.blockedFor[v])
        assertEquals(setOf("a"), r.allowedFor[v])
        val w = family(r, "a", "b", "c")
        assertFalse(w.isBlockedFor(v, "a"))
        assertTrue(w.isBlockedFor(v, "b"))
        assertTrue(v in w.allowedIdsFor("a"))
    }

    @Test
    fun aKidAddedAfterTheConversionIsNotBlocked() {
        // The cost of the conversion, pinned so it stays a decision: the
        // format cannot say "everyone but a", so the block now names b, and a
        // kid added later - or a device resolving to no kid - is left to
        // screening. Both faces say so (SettingsSurface.RULING_SPLIT_NOTE).
        val r = VideoRulings.allow(none.copy(blocked = setOf(v)), v, setOf("a"), linkedSetOf("a", "b"))
        val w = family(r, "a", "b", "c")
        assertTrue(w.isBlockedFor(v, "b"))
        assertFalse(w.isBlockedFor(v, "c"))
        assertFalse(w.isBlockedFor(v, null))
    }

    @Test
    fun allowingAKidLiftsThatKidsOwnBlock() {
        val r = VideoRulings.allow(none.copy(blockedFor = mapOf(v to setOf("a", "b"))), v, setOf("a"), kids)
        assertEquals(setOf("b"), r.blockedFor[v])
        assertEquals(setOf("a"), r.allowedFor[v])
    }

    @Test
    fun theAnswerReplacesWhatTheDialogShowed() {
        val perKid = VideoRulings.allow(none.copy(allowedFor = mapOf(v to setOf("a", "b"))), v, setOf("b"), kids)
        assertEquals(setOf("b"), perKid.allowedFor[v])
        val wasFamily = VideoRulings.allow(none.copy(allowed = setOf(v)), v, setOf("a"), kids)
        assertFalse(v in wasFamily.allowed)
        assertEquals(setOf("a"), wasFamily.allowedFor[v])
    }

    @Test
    fun aFamilyAllowLiftsEveryBlockOnTheVideo() {
        val r = VideoRulings.allow(none.copy(blocked = setOf(v), blockedFor = mapOf(v to setOf("a"))), v, null, kids)
        assertTrue(v in r.allowed)
        assertFalse(v in r.blocked)
        assertFalse(v in r.blockedFor)
        assertFalse(v in r.allowedFor)
        assertEquals("every kid ticked is the family answer", r,
            VideoRulings.allow(none.copy(blocked = setOf(v), blockedFor = mapOf(v to setOf("a"))), v, kids, kids))
    }

    @Test
    fun blockingSomeKidsNarrowsAFamilyBlockAndClearsTheirAllows() {
        val r = VideoRulings.block(none.copy(blocked = setOf(v), allowedFor = mapOf(v to setOf("a", "b"))), v, setOf("a"), kids)
        assertFalse(v in r.blocked)
        assertEquals(setOf("a"), r.blockedFor[v])
        assertEquals(setOf("b"), r.allowedFor[v])
    }

    @Test
    fun aFamilyBlockKeepsPerKidBlocksAndClearsAllows() {
        val r = VideoRulings.block(none.copy(blockedFor = mapOf(v to setOf("a")), allowed = setOf(v)), v, null, kids)
        assertTrue(v in r.blocked)
        assertEquals(setOf("a"), r.blockedFor[v])
        assertFalse(v in r.allowed)
        assertFalse(v in r.allowedFor)
    }

    @Test
    fun whatIsInForceIsReadThroughTheFamilyBlock() {
        val r = none.copy(blocked = setOf(v), allowedFor = mapOf(v to setOf("a")))
        assertEquals(kids, VideoRulings.blockedKids(r, v, kids))
        assertEquals(emptySet<String>(), VideoRulings.allowedKids(r, v, kids))
        val allowedForAll = none.copy(allowed = setOf(v), blockedFor = mapOf(v to setOf("b")))
        assertEquals(setOf("a", "c"), VideoRulings.allowedKids(allowedForAll, v, kids))
    }

    @Test
    fun aToggleAddsAndTakesAwayOneKidAndTheLastKidOffClears() {
        val two = linkedSetOf("a", "b")
        val on = VideoRulings.toggle(none, v, "a", allow = true, kids = two)
        assertEquals(setOf("a"), on.allowedFor[v])
        assertEquals("pressing twice puts back what the chip drew", none, VideoRulings.toggle(on, v, "a", true, two))

        val blockedA = VideoRulings.toggle(on, v, "a", allow = false, kids = two)
        assertEquals("turning a block on clears that kid's allow", setOf("a"), blockedA.blockedFor[v])
        assertFalse(v in blockedA.allowedFor)

        val everyone = VideoRulings.toggle(blockedA, v, "b", allow = false, kids = two)
        assertTrue("every kid on is the family answer", v in everyone.blocked)

        val familyAllowed = none.copy(allowed = setOf(v))
        val minusA = VideoRulings.toggle(familyAllowed, v, "a", true, two)
        assertEquals(setOf("b"), minusA.allowedFor[v])
        assertEquals(familyAllowed, VideoRulings.toggle(minusA, v, "a", true, two))
    }

    @Test
    fun aChipThatSaysWhereItLandsIsAnAnswerNotAFlip() {
        // The console's chip sends the state it will show. A co-parent's
        // block for "a" landed after the page drew the chip off; pressing
        // "Block for a" must keep it, not lift it.
        val two = linkedSetOf("a", "b")
        val blockedA = none.copy(blockedFor = mapOf(v to setOf("a")))
        assertSame("already what the parent asked for", blockedA,
            VideoRulings.toggle(blockedA, v, "a", allow = false, kids = two, on = true))
        val once = VideoRulings.toggle(none, v, "a", allow = false, kids = two, on = true)
        assertEquals(setOf("a"), once.blockedFor[v])
        assertSame("a double tap changes nothing the second time", once,
            VideoRulings.toggle(once, v, "a", allow = false, kids = two, on = true))
        assertEquals("and off is off", none, VideoRulings.toggle(once, v, "a", allow = false, kids = two, on = false))
        assertSame("off over nothing changes nothing", none,
            VideoRulings.toggle(none, v, "a", allow = true, kids = two, on = false))
        val familyBlocked = none.copy(blocked = setOf(v))
        assertSame("a family block already holds a", familyBlocked,
            VideoRulings.toggle(familyBlocked, v, "a", allow = false, kids = two, on = true))
    }

    @Test
    fun noMapEverHoldsAnEmptySetAndANonAnswerChangesNothing() {
        var r = none
        val two = linkedSetOf("a", "b")
        listOf("a" to true, "b" to false, "a" to false, "b" to true, "a" to true, "a" to false, "b" to false)
            .forEach { (kid, allow) ->
                r = VideoRulings.toggle(r, v, kid, allow, two)
                assertTrue(r.blockedFor.values.none { it.isEmpty() })
                assertTrue(r.allowedFor.values.none { it.isEmpty() })
                two.forEach { k ->
                    assertFalse("a kid is never both", k in VideoRulings.allowedKids(r, v, two) &&
                        k in VideoRulings.blockedKids(r, v, two))
                }
            }
        val start = none.copy(blockedFor = mapOf(v to setOf("a")))
        assertSame(start, VideoRulings.allow(start, v, emptySet(), kids))
        assertSame(start, VideoRulings.block(start, v, setOf("ghost"), kids))
        assertSame(start, VideoRulings.toggle(start, v, "ghost", true, kids))
        assertSame("a kid-less family has only the family answer", start, VideoRulings.allow(start, v, setOf("a"), emptySet()))
    }
}
