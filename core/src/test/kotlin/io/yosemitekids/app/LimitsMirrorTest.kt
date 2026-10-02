package io.yosemitekids.app

import io.yosemitekids.app.data.ALL_DAYS
import io.yosemitekids.app.data.BUDGET_SCOPE_SHARED
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.PAUSE_UNTIL_RESUMED
import io.yosemitekids.app.data.TimeWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * The enforcer's copy of the rules.
 *
 * `SessionGuard` does not stop a child from config.json; it stops them from a
 * per-kid prefs mirror. That mirror used to be a hand-copied list of keys, one
 * per field, and the daily cap walked straight past it: wire, fingerprint,
 * stamp and hub all perfect, and the phone still allowing sittings × length.
 * Now the mirror is the wire's own limits object, so the list of fields is
 * the serialiser's — and what has to be proved is that the round trip loses
 * nothing, and that a damaged mirror reads as damaged rather than as a
 * smaller set of rules.
 */
class LimitsMirrorTest {

    private val full = Limits(
        sessionMinutes = 30,
        weekdaySessions = 2,
        weekendSessions = 3,
        weekdayMinutes = 90,
        weekendMinutes = 120,
        breakMinutes = 20,
        breakPassUntilMillis = 1_790_000_000_000L,
        windows = listOf(
            TimeWindow(
                "school", "School hours", 9 * 60, 15 * 60, (2..6).toSet(),
                passUntilMillis = 1_790_000_100_000L, allowListening = true
            ),
            TimeWindow("bedtime", "Bedtime", 19 * 60 + 30, 7 * 60, ALL_DAYS)
        ),
        minVideoMinutes = 3,
        pausedUntilMillis = PAUSE_UNTIL_RESUMED,
        budgetScope = BUDGET_SCOPE_SHARED
    )

    private fun roundTrip(l: Limits): Limits? =
        ConfigJson.limitsFromMirror(ConfigJson.limitsMirror(l))

    @Test
    fun `every rule survives the mirror`() {
        assertEquals(full, roundTrip(full))
    }

    @Test
    fun `the fixture sets every field, so a new rule cannot skip this test`() {
        // A rule added to Limits and left at its default here would round-trip
        // as "null in, null out" and prove nothing about whether the mirror
        // carries it. Reflection rather than a list, because a list is the
        // thing the next rule gets left out of.
        val none = Limits()
        val fields = Limits::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }
        assertTrue("no fields read off Limits", fields.isNotEmpty())
        fields.forEach { f ->
            f.isAccessible = true
            assertNotEquals("the fixture leaves Limits.${f.name} at its default", f.get(none), f.get(full))
        }
    }

    @Test
    fun `no rules is no rules`() {
        assertEquals(Limits(), roundTrip(Limits()))
        assertEquals(Limits(), ConfigJson.limitsFromMirror("{}"))
    }

    @Test
    fun `nothing stored is not the same as no rules`() {
        // Null is "there is no mirror here" — the guard decides what that
        // means. An empty Limits would be a decision taken in the wrong place.
        assertNull(ConfigJson.limitsFromMirror(null))
        assertNull(ConfigJson.limitsFromMirror(""))
        assertNull(ConfigJson.limitsFromMirror("  "))
    }

    @Test
    fun `a damaged mirror is unreadable, never a partial rule`() {
        listOf(
            "{",
            "[]",
            "not json",
            """{"session":"thirty"}""",
            """{"session":30,"breakMinutes":"x"}"""
        ).forEach { text ->
            assertNull("read a rule set out of: $text", ConfigJson.limitsFromMirror(text))
        }
    }

    @Test
    fun `a newer build's extra key is carried past, not fatal`() {
        assertEquals(
            Limits(sessionMinutes = 30),
            ConfigJson.limitsFromMirror("""{"session":30,"futureRule":5}""")
        )
    }

    @Test
    fun `an open-ended pause comes back as the same long`() {
        val back = roundTrip(Limits(pausedUntilMillis = PAUSE_UNTIL_RESUMED))!!
        assertEquals(PAUSE_UNTIL_RESUMED, back.pausedUntilMillis)
        assertTrue(back.pausedIndefinitely)
    }

    @Test
    fun `a scope this build does not know is kept as written`() {
        // Unknown means per-device, and Limits.sharesBudget decides that. The
        // mirror only carries the string, exactly as the document does.
        assertEquals("school-nights", roundTrip(Limits(budgetScope = "school-nights"))!!.budgetScope)
    }

    @Test
    fun `a lone every-day bedtime comes back as one window, not two`() {
        // limitsToJson writes the legacy bedtime pair beside the list for this
        // shape, for builds that predate windows. Reading both back would
        // enforce bedtime twice over and break equality with the document.
        val bedtime = Limits(windows = listOf(TimeWindow("bedtime", "Bedtime", 19 * 60 + 30, 7 * 60)))
        val back = roundTrip(bedtime)!!
        assertEquals(bedtime, back)
        assertEquals(1, back.windows.size)
    }
}
