package io.yosemitekids.app

import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.FirstKid
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.TimeWindow
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * A first run that says what it does, on both faces that add a kid: no kid
 * is invented for a new install, the first kid takes the family's rules, and
 * a new kid starts with the first kid's.
 */
class FirstKidTest {

    private val pause = 1_790_000_000_000L
    private val brk = 1_789_000_000_000L
    private fun family(limits: Limits = Limits(), age: Int? = null, kids: List<Profile> = emptyList()) =
        Whitelist(emptyList(), emptySet(), limits = limits, ai = AiConfig(childAge = age), profiles = kids)

    @Test
    fun aKidLessConfigWithRulesBecomesOneKidCalledKidMintedFromTheConfig() {
        val c = family(Limits(weekdayMinutes = 60, pausedUntilMillis = pause))
        val m = FirstKid.migrate(c)!!
        val kid = m.profiles.single()
        assertEquals(ConfigJson.fingerprint(c), kid.id)
        assertEquals("Kid", kid.name)
        assertEquals(Limits(weekdayMinutes = 60), kid.limits)
        assertEquals(Limits(pausedUntilMillis = pause), m.limits)
    }

    @Test
    fun aKidLessConfigHoldingOnlyAScreeningAgeMigratesWithThatAge() {
        assertEquals(7, FirstKid.migrate(family(age = 7))!!.profiles.single().age)
    }

    @Test
    fun aNewInstallInventsNobody() {
        assertNull(FirstKid.migrate(family()))
        val sourcesOnly = family().copy(
            sources = listOf(WhitelistEntry("UCa", "https://www.youtube.com/channel/UCa", "A", SourceKind.CHANNEL))
        )
        assertNull(FirstKid.migrate(sourcesOnly))
        assertNull("a pause is today's state, not a rule", FirstKid.migrate(family(Limits(pausedUntilMillis = pause))))
        assertNull("a family that has a kid is not migrated", FirstKid.migrate(
            family(Limits(weekdayMinutes = 60), kids = listOf(Profile("leo", "Leo")))
        ))
    }

    @Test
    fun theFirstKidAddedByHandTakesAnyRulesTheFamilyStillHolds() {
        val (kid, fam) = FirstKid.adopt(Profile("leo", "Leo"), Limits(sessionMinutes = 30, pausedUntilMillis = pause))
        assertEquals(Limits(sessionMinutes = 30), kid.limits)
        assertEquals(Limits(pausedUntilMillis = pause), fam)
        val own = Profile("mia", "Mia", limits = Limits(weekdayMinutes = 20))
        assertSame("a kid with rules of their own keeps them", own,
            FirstKid.adopt(own, Limits(sessionMinutes = 30)).first)
    }

    @Test
    fun aSecondKidStartsWithTheFirstKidsRulesNeverTheirPauseOrBreakPass() {
        val emma = Profile("emma", "Emma", limits = Limits(weekdayMinutes = 45, breakMinutes = 20, pausedUntilMillis = pause, breakPassUntilMillis = brk))
        val next = FirstKid.newKid(listOf(emma), Limits(sessionMinutes = 99))
        assertEquals(Limits(weekdayMinutes = 45, breakMinutes = 20), next.limits)
        assertEquals("", next.name)
        assertEquals("with no kid yet, the family's rules", Limits(sessionMinutes = 30),
            FirstKid.newKid(emptyList(), Limits(sessionMinutes = 30, pausedUntilMillis = pause)).limits)
        assertEquals(Limits(), FirstKid.newKid(emptyList(), Limits()).limits)
    }

    @Test
    fun aSiblingsSkippedBedtimeIsNotCopiedOntoANewKid() {
        // Emma's bedtime is skipped tonight; Leo, added at half past seven,
        // takes her bedtime and not the skip, on both faces that add a kid.
        val bedtime = TimeWindow(id = "w1", label = "Bedtime", startMin = 20 * 60, endMin = 7 * 60, passUntilMillis = pause)
        val emma = Profile("emma", "Emma", limits = Limits(windows = listOf(bedtime)))
        val phone = FirstKid.newKid(listOf(emma), Limits())
        assertEquals(listOf(bedtime.copy(passUntilMillis = null)), phone.limits.windows)

        val withEmma = family(kids = listOf(emma))
        val hub = FirstKid.seated(withEmma, withEmma.copy(profiles = listOf(emma, Profile("leo", "Leo"))))
        assertEquals(listOf(bedtime.copy(passUntilMillis = null)), hub.profiles[1].limits.windows)
        assertEquals("Emma keeps her own skip", emma, hub.profiles[0])
    }

    @Test
    fun aWriteThatAddsKidsSeatsThemTheWayThePhoneDoes() {
        // The hub's patch path: the console sends a new kid with no limits.
        val before = family(Limits(weekdayMinutes = 60, pausedUntilMillis = pause))
        val first = FirstKid.seated(before, before.copy(profiles = listOf(Profile("leo", "Leo"))))
        assertEquals(Limits(weekdayMinutes = 60), first.profiles.single().limits)
        assertEquals(Limits(pausedUntilMillis = pause), first.limits)

        val leo = first.profiles.single().copy(limits = Limits(weekdayMinutes = 60, pausedUntilMillis = pause))
        val withLeo = first.copy(profiles = listOf(leo))
        val second = FirstKid.seated(withLeo, withLeo.copy(profiles = listOf(leo, Profile("mia", "Mia"))))
        assertEquals(Limits(weekdayMinutes = 60), second.profiles[1].limits)
        assertEquals(leo, second.profiles[0])

        val unchanged = withLeo.copy(profiles = listOf(leo.copy(name = "Leon")))
        assertSame("a write that adds no kid is left alone", unchanged, FirstKid.seated(withLeo, unchanged))
    }
}
