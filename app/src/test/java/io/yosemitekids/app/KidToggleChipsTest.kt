package io.yosemitekids.app

import io.yosemitekids.app.data.KidRefs
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.ui.kidChipsOn
import io.yosemitekids.app.ui.kidChipsToggle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The per-kid chips (`KidToggleChips`, and `WhoForDialog`'s starting ticks)
 * count only kids who exist. They used to count whatever ids the list held,
 * so a reserved channel's sentinel read as a kid: picking one of two kids for
 * it made a two-element set, matched the family's size, and collapsed to
 * everyone - the very answer Reserved exists to prevent.
 */
class KidToggleChipsTest {

    private val amelia = Profile("a1", "Amelia")
    private val ben = Profile("b2", "Ben")
    private val both = listOf(amelia, ben)

    @Test
    fun aReservedListDrawsNoChipOn() {
        assertTrue(kidChipsOn(both, setOf(KidRefs.PROFILE_NONE)).isEmpty())
        assertTrue("nor does a stale id", kidChipsOn(both, setOf("gone")).isEmpty())
        assertEquals("everyone draws every chip on", setOf("a1", "b2"), kidChipsOn(both, emptySet()))
    }

    @Test
    fun pickingAKidForAReservedChannelInATwoKidFamilyIsNotEveryone() {
        assertEquals(setOf("a1"), kidChipsToggle(both, setOf(KidRefs.PROFILE_NONE), "a1"))
    }

    @Test
    fun pickingTheSecondKidIsEveryone() {
        assertEquals(emptySet<String>(), kidChipsToggle(both, setOf(KidRefs.PROFILE_NONE, "a1"), "b2"))
    }

    @Test
    fun theLastLiveKidCannotBeUnticked() {
        assertNull(kidChipsToggle(both, setOf("a1"), "a1"))
    }

    @Test
    fun aOneKidFamilyHandsAReservedChannelToTheKidWhoIsLeft() {
        // The source page now draws the chips for a reserved channel even with
        // one kid; picking them is everyone, which in a one-kid family is them.
        assertEquals(emptySet<String>(), kidChipsToggle(listOf(amelia), setOf(KidRefs.PROFILE_NONE), "a1"))
    }
}
