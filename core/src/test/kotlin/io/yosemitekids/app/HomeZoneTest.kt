package io.yosemitekids.app

import io.yosemitekids.app.data.Budget
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.TimeWindow
import io.yosemitekids.app.data.Whitelist
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the household's timezone starts to matter.
 *
 * The hub refuses to play anything for a kid who has a bedtime or a budget
 * while `homeZone` is null, because a container's clock is not a household's
 * and "today" has to mean one thing on all three faces. For a season nothing
 * in the product wrote the field, and then only a phone's first save did, so
 * a family whose only admin surface was the console set a bedtime and turned
 * the browser into a dead end with no switch anywhere to fix it. Now both
 * parent faces name it (the home-zone control), and this is the one
 * predicate that says a zone is owed: the phone's fill, the console's banner
 * and ScreenTime's NEEDS_HOME_ZONE all ask it.
 */
class HomeZoneTest {

    private val none = Limits()
    private val bedtime = Limits(
        windows = listOf(TimeWindow(id = "w1", label = "Bedtime", startMin = 19 * 60, endMin = 7 * 60))
    )

    @Test
    fun `a family with a bedtime and no zone needs one`() {
        assertTrue(Whitelist(emptyList(), emptySet(), limits = bedtime).needsHomeZone())
    }

    @Test
    fun `a zone any reader resolves settles it, and one nobody can read does not`() {
        val family = Whitelist(emptyList(), emptySet(), limits = bedtime)
        assertFalse(family.copy(homeZone = "Pacific/Auckland").needsHomeZone())
        // FamilyDay.zoneOrNull is how every reader resolves it, so a name it
        // cannot read is no zone at all: the hub would still refuse.
        assertTrue(family.copy(homeZone = "Mars/Olympus").needsHomeZone())
    }

    @Test
    fun `a sitting with no count needs no calendar`() {
        // A sitting and its break are measured from when the child sat down.
        val sitting = Limits(sessionMinutes = 30, breakMinutes = 15)
        assertFalse(Budget.dayMatters(sitting))
        assertFalse(Whitelist(emptyList(), emptySet(), limits = sitting).needsHomeZone())
    }

    @Test
    fun `each kid is asked on their own rules`() {
        val leo = Profile(id = "leo", name = "Leo", limits = bedtime)
        val ada = Profile(id = "ada", name = "Ada", limits = none)
        val w = Whitelist(emptyList(), emptySet(), profiles = listOf(leo, ada))
        assertTrue(w.needsHomeZoneFor("leo"))
        assertFalse(w.needsHomeZoneFor("ada"))
        assertTrue("the family needs one while any kid does", w.needsHomeZone())
    }

    @Test
    fun `a family with no time rule needs no timezone`() {
        assertFalse(Budget.dayMatters(none, emptyList()))
        assertFalse(Budget.dayMatters(none, listOf(none, none)))
    }

    @Test
    fun `a bedtime makes the day matter, wherever it is set`() {
        val bedtime = Limits(
            windows = listOf(TimeWindow(id = "w1", label = "School nights", startMin = 8 * 60, endMin = 19 * 60))
        )
        assertTrue("set for the whole family", Budget.dayMatters(bedtime, emptyList()))
        assertTrue("or for one child", Budget.dayMatters(none, listOf(none, bedtime)))
    }

    @Test
    fun `so does a budget, including a weekend-only one`() {
        // A budget is per-session minutes times a count of sessions, and a day
        // with no count for it has no budget at all - which is why the weekend
        // half has to be asked separately.
        val weekday = Limits(sessionMinutes = 15, weekdaySessions = 3)
        val weekend = Limits(sessionMinutes = 30, weekendSessions = 3)
        assertTrue(Budget.dayMatters(weekday, emptyList()))
        assertTrue(Budget.dayMatters(none, listOf(weekend)))
    }
}
