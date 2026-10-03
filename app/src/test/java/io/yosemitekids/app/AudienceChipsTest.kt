package io.yosemitekids.app

import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.ui.audienceTap
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The "Who is this for?" chips on the add sheet, the search and Suggested
 * pages. Everyone is an answer of its own, and the kid chips share the
 * channel chips' arithmetic (kidChipsToggle), so every kid is everyone.
 */
class AudienceChipsTest {

    private val leo = Profile("leo", "Leo")
    private val mia = Profile("mia", "Mia")
    private val both = listOf(leo, mia)

    @Test
    fun everyoneClears() {
        assertEquals(emptySet<String>(), audienceTap(both, setOf("leo"), null))
    }

    @Test
    fun aKidTappedFromEveryonePicksOnlyThem() {
        assertEquals(setOf("leo"), audienceTap(both, emptySet(), "leo"))
    }

    @Test
    fun theKidThatCompletesTheSetCollapsesToEveryone() {
        assertEquals(emptySet<String>(), audienceTap(both, setOf("leo"), "mia"))
    }

    @Test
    fun untappingTheOnlyKidIsEveryoneNotNobody() {
        assertEquals(emptySet<String>(), audienceTap(both, setOf("leo"), "leo"))
    }

    @Test
    fun aKidWhoIsGoneDoesNotCountTowardsTheSet() {
        // The stale id is a kid who is no longer there: picking Leo beside it
        // is Leo, not two of two.
        assertEquals(setOf("leo"), audienceTap(both, setOf("ghost"), "leo"))
    }
}
