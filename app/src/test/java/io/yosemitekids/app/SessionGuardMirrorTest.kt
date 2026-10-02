package io.yosemitekids.app

import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SessionGuard
import io.yosemitekids.app.data.Whitelist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Whose rules mirror a landed config writes — the pure half of
 * `SessionGuard.mirrorEveryKid`, which needs a Context for everything else.
 *
 * The rule here used to be an inline condition at the one place that wrote
 * the mirror, and it held only while there was one such place. The
 * unsuffixed store belongs to the first kid a device registered, so a family
 * with kids writing its own limits there wipes that kid's real rules — every
 * time a config lands while the who's-watching screen is up.
 */
class SessionGuardMirrorTest {

    private val ada = Profile("ada", "Ada")
    private val ben = Profile("ben", "Ben")
    private val cara = Profile("cara", "Cara")

    @Test
    fun `a family with no kids keeps its rules under no kid`() {
        assertEquals(listOf<String?>(null), SessionGuard.everyKid(Whitelist(emptyList(), emptySet())))
    }

    @Test
    fun `a family with kids never writes the family's rules under no kid`() {
        val kids = SessionGuard.everyKid(Whitelist(emptyList(), emptySet(), profiles = listOf(ada, ben)))
        assertEquals(listOf<String?>("ada", "ben"), kids)
        assertFalse(null in kids)
    }

    @Test
    fun `every kid in the document, not only the one on screen`() {
        // A sibling picked after a change must already be held to it: the
        // mirror is what the player reads the moment they are picked.
        val kids = SessionGuard.everyKid(Whitelist(emptyList(), emptySet(), profiles = listOf(cara, ada, ben)))
        assertEquals(listOf<String?>("cara", "ada", "ben"), kids)
    }
}
