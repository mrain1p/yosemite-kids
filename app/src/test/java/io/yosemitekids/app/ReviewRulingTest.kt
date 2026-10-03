package io.yosemitekids.app

import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SettingsSurface
import io.yosemitekids.app.ui.rulingNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The review queue's per-kid dialog says what is in force before the parent
 * answers, because the answer replaces it (VideoRulings, guard 87).
 */
class ReviewRulingTest {

    private val leo = Profile("leo", "Leo")
    private val mia = Profile("mia", "Mia")
    private val both = listOf(leo, mia)

    @Test
    fun aFirstRulingHasNothingToReplace() {
        assertNull(rulingNote(emptySet(), both, allow = true))
        assertNull(rulingNote(emptySet(), both, allow = false))
    }

    @Test
    fun everyKidIsEveryoneAndSomeKidsAreNamedInProfileOrder() {
        assertEquals(
            "Right now it is allowed for everyone. What you tick replaces that.",
            rulingNote(setOf("leo", "mia"), both, allow = true)
        )
        assertEquals(
            "Right now it is blocked for Leo. What you tick replaces that.",
            rulingNote(setOf("leo"), both, allow = false)
        )
        val three = both + Profile("ava", "Ava")
        assertEquals(
            "Right now it is blocked for Leo, Ava. What you tick replaces that.",
            rulingNote(linkedSetOf("ava", "leo"), three, allow = false)
        )
    }

    @Test
    fun allowingOverAFamilyBlockSaysWhatSplittingItCosts() {
        val note = rulingNote(emptySet(), both, allow = true, familyBlocked = true)!!
        assertTrue(note.startsWith("Right now it is blocked for everyone."))
        assertTrue("in the words the console shows", note.endsWith(SettingsSurface.RULING_SPLIT_NOTE))
        assertEquals(
            "blocking over a family block splits nothing",
            "Right now it is blocked for everyone. What you tick replaces that.",
            rulingNote(setOf("leo", "mia"), both, allow = false, familyBlocked = true)
        )
    }
}
