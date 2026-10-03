package io.yosemitekids.app

import io.yosemitekids.app.data.KidRefs
import io.yosemitekids.app.data.SourceDoor
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.WhitelistEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * The one door a source enters the list by, on both faces: the append, and
 * what the parent's answer to "Who is this for?" becomes.
 */
class SourceDoorTest {

    private fun channel(id: String, label: String? = id, kids: Set<String> = emptySet()) =
        WhitelistEntry(id, "https://www.youtube.com/channel/$id", label, SourceKind.CHANNEL, profileIds = kids)
    private val kids = listOf("leo", "mia")

    @Test
    fun newEntriesAreAppendedInOrderWithTheAnswerAsTheirAudience() {
        val a = channel("A")
        val after = SourceDoor.withAdded(listOf(a), listOf(channel("B"), channel("C")), setOf("leo"))
        assertEquals(listOf("A", "B", "C"), after.map { it.id })
        assertEquals(listOf(emptySet(), setOf("leo"), setOf("leo")), after.map { it.profileIds })
    }

    @Test
    fun anEntryAlreadyListedKeepsItsLabelPositionAndAudience() {
        val a = channel("A", label = "X", kids = setOf("mia"))
        val after = SourceDoor.withAdded(listOf(a, channel("Z")), listOf(channel("A", label = "Y")), setOf("leo"))
        assertSame(a, after[0])
        assertEquals(2, after.size)
    }

    @Test
    fun oneAddNamingAChannelTwiceLandsItOnce() {
        assertEquals(1, SourceDoor.withAdded(emptyList(), listOf(channel("B"), channel("B")), emptySet()).size)
    }

    @Test
    fun everyKidTickedIsEveryoneKidsAddedLaterIncluded() {
        assertEquals(emptySet<String>(), SourceDoor.audience(setOf("leo", "mia"), kids))
        assertEquals("nobody asked", emptySet<String>(), SourceDoor.audience(null, kids))
        assertEquals("nothing picked", emptySet<String>(), SourceDoor.audience(emptySet(), kids))
        assertEquals(setOf("leo"), SourceDoor.audience(setOf("leo"), kids))
    }

    @Test
    fun anIdThatIsNotAKidIsDroppedAndAnAnswerNamingOnlyGoneKidsIsRefused() {
        assertEquals(setOf("leo"), SourceDoor.audience(setOf("leo", "ghost"), kids))
        assertEquals(setOf("leo"), SourceDoor.audience(setOf("leo", KidRefs.PROFILE_NONE), kids))
        assertNull(SourceDoor.audience(setOf("ghost"), kids))
        assertNull("a kid-less family has nobody to name", SourceDoor.audience(setOf("leo"), emptyList()))
    }
}
