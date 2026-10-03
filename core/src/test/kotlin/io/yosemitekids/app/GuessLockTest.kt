package io.yosemitekids.app

import io.yosemitekids.app.data.GuessLock
import io.yosemitekids.app.data.directionPinMatches
import io.yosemitekids.app.ui.KidWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one lock every door that takes a guessable credential counts with: the
 * hub's `/kid/claim`, the device picker (the arrows and the typed password
 * together) and the parent PIN.
 *
 * In `:core` and tested here rather than on any face, because three faces
 * count with it and a rule that holds on the hub and drifts on the picker is
 * the exact gap it was written to close. The wiring — that every verify sits
 * inside an `attempt` — is guard 83's; the arithmetic is these cases.
 */
class GuessLockTest {

    private var t = 1_780_000_000_000L
    private fun lock(maxLockMs: Long = GuessLock.MAX_LOCK_MS, onChange: (Map<String, GuessLock.Entry>) -> Unit = {}) =
        GuessLock({ t }, maxLockMs = maxLockMs, onChange = onChange)

    /** Miss until the door closes, and say how long it closed for. */
    private fun closeOnce(lock: GuessLock, key: String): Long {
        repeat(GuessLock.MAX_FAILURES) { lock.failed(key) }
        return lock.retryAfterSeconds(key)
    }

    @Test
    fun fiveWrongAnswersCloseTheDoorForAMinute() {
        val lock = lock()
        repeat(GuessLock.MAX_FAILURES - 1) { lock.failed("k") }
        assertEquals("four misses leave the door open", 0L, lock.retryAfterSeconds("k"))
        lock.failed("k")
        assertEquals(60L, lock.retryAfterSeconds("k"))
        t += GuessLock.FIRST_LOCK_MS + 1
        assertEquals("and it opens again", 0L, lock.retryAfterSeconds("k"))
    }

    @Test
    fun eachCloseDoublesTheWaitUpToFifteenMinutes() {
        val lock = lock()
        val waits = (1..6).map {
            val w = closeOnce(lock, "k")
            t += w * 1000 + 1
            w
        }
        assertEquals(listOf(60L, 120L, 240L, 480L, 900L, 900L), waits)
    }

    @Test
    fun theParentsDoorStopsDoublingAtFiveMinutes() {
        // The PIN has no reset path, and the person it locks out most is the
        // parent who mistyped it; five guesses per five minutes is still a
        // week of afternoons to walk ten thousand codes.
        val lock = lock(maxLockMs = GuessLock.PARENT_MAX_LOCK_MS)
        val waits = (1..5).map {
            val w = closeOnce(lock, "parent")
            t += w * 1000 + 1
            w
        }
        assertEquals(listOf(60L, 120L, 240L, 300L, 300L), waits)
    }

    @Test
    fun aRightAnswerForgetsTheCountAndTheEscalation() {
        val lock = lock()
        closeOnce(lock, "k")
        t += GuessLock.FIRST_LOCK_MS + 1
        assertEquals(GuessLock.Attempt.Open, lock.attempt("k") { true })
        assertEquals("the next close starts from a minute again, not two", 60L, closeOnce(lock, "k"))
    }

    @Test
    fun oneKeysGuessingNeverClosesAnothersDoor() {
        val lock = lock()
        closeOnce(lock, "k1")
        assertEquals(0L, lock.retryAfterSeconds("k2"))
        assertEquals(GuessLock.Attempt.Open, lock.attempt("k2") { true })
        assertEquals("and the first is still closed", 60L, lock.retryAfterSeconds("k1"))
    }

    @Test
    fun aWrongAnswerAtAClosedDoorDoesNotDeepenIt() {
        val lock = lock()
        closeOnce(lock, "k")
        val before = lock.snapshot()["k"]
        repeat(10) { lock.failed("k") }
        assertEquals(before, lock.snapshot()["k"])
        assertEquals(60L, lock.retryAfterSeconds("k"))
    }

    @Test
    fun attemptAsksBeforeItChecks() {
        val lock = lock()
        closeOnce(lock, "k")
        var calls = 0
        val a = lock.attempt("k") { calls++; true }
        assertEquals(GuessLock.Attempt.Wait(60L), a)
        assertEquals("a closed door must not run the check at all", 0, calls)
    }

    @Test
    fun theFifthMissSaysHowLongTheDoorIsClosed() {
        val lock = lock()
        val answers = (1..GuessLock.MAX_FAILURES).map { lock.attempt("k") { false } }
        assertEquals(List(GuessLock.MAX_FAILURES - 1) { GuessLock.Attempt.Wrong(0L) }, answers.dropLast(1))
        assertEquals(GuessLock.Attempt.Wrong(60L), answers.last())
    }

    @Test
    fun aTryThatArrivesWhileAnotherIsBeingCheckedSharesTheFive() {
        // The hub checks on four threads, and a PBKDF2 check is long enough
        // for a second request to arrive while the first is still running.
        // A try nested inside another's check is that race with no threads:
        // asked and counted separately, both found the door open, both ran,
        // and the inner miss shut the door under the outer one, whose miss
        // was then dropped - six checks before the close instead of five.
        val lock = lock()
        repeat(GuessLock.MAX_FAILURES - 1) { lock.attempt("k") { false } }
        var checks = 0
        var inner: GuessLock.Attempt? = null
        val outer = lock.attempt("k") {
            checks++
            inner = lock.attempt("k") { checks++; false }
            false
        }
        assertEquals("the fifth try is the last one checked", 1, checks)
        assertEquals(GuessLock.Attempt.Wait(60L), inner)
        assertEquals(GuessLock.Attempt.Wrong(60L), outer)
    }

    @Test
    fun aRightAnswerOnTheFifthTryStillOpens() {
        // The fifth try is counted before it is checked, so it closes the
        // door first; a right answer must open it, and forget the close.
        val lock = lock()
        repeat(GuessLock.MAX_FAILURES - 1) { lock.attempt("k") { false } }
        assertEquals(GuessLock.Attempt.Open, lock.attempt("k") { true })
        assertEquals(0L, lock.retryAfterSeconds("k"))
        assertEquals("and the escalation with it", 60L, closeOnce(lock, "k"))
    }

    @Test
    fun theStateSurvivesARestartAndADamagedCopyForgivesEveryone() {
        var saved: Map<String, GuessLock.Entry> = emptyMap()
        val lock = lock { saved = it }
        closeOnce(lock, "k")
        lock.failed("other")

        // A swipe from the recents list: a new process, the same prefs.
        val text = GuessLock.toJson(saved)
        val again = GuessLock({ t }, initial = GuessLock.fromJson(text))
        assertEquals("the door is still closed after a restart", 60L, again.retryAfterSeconds("k"))
        assertEquals("and the escalation came with it", lock.snapshot()["k"], again.snapshot()["k"])
        assertEquals(1, again.snapshot()["other"]?.failures)

        assertTrue(GuessLock.fromJson("{nope").isEmpty())
        assertTrue(GuessLock.fromJson(null).isEmpty())
        assertTrue(GuessLock.fromJson("""{"k": 7}""").isEmpty())
    }

    @Test
    fun aSavedCopyCannotCloseADoorPastTheCap() {
        // A clock wound back, or a file someone edited: at most one cap's wait
        // from now, never a door that stays shut for a year.
        val forged = mapOf("k" to GuessLock.Entry(failures = 99, lockedUntil = t + 365L * 24 * 3600 * 1000, nextLockMs = Long.MAX_VALUE))
        val lock = GuessLock({ t }, initial = forged, maxLockMs = GuessLock.PARENT_MAX_LOCK_MS)
        assertEquals(GuessLock.PARENT_MAX_LOCK_MS / 1000, lock.retryAfterSeconds("k"))
        val e = lock.snapshot().getValue("k")
        assertEquals(GuessLock.PARENT_MAX_LOCK_MS, e.nextLockMs)
        assertEquals(GuessLock.MAX_FAILURES - 1, e.failures)
    }

    @Test
    fun inventedNamesCannotBuyAGuessedKidAFreshCount() {
        // The map is bounded, and what it forgets first is the least
        // evidence: one miss on an open door. That protects a count that was
        // there before the spray; one that starts after it is the least
        // evidence itself, which is why the hub never keys by a name off the
        // wire (HubKidBoundaryTest sprays first).
        val lock = lock()
        repeat(GuessLock.MAX_FAILURES - 1) { lock.failed("real") }
        repeat(GuessLock.MAX_KEYS * 2) { lock.failed("made-up-$it") }
        assertEquals(GuessLock.MAX_KEYS, lock.snapshot().size)
        assertEquals(GuessLock.MAX_FAILURES - 1, lock.snapshot()["real"]?.failures)
    }

    @Test
    fun aDirectionPinMatchesOnlyItself() {
        assertTrue(directionPinMatches("UDLR", "UDLR"))
        assertFalse(directionPinMatches("UDLR", "UDLC"))
        assertFalse(directionPinMatches("UDLR", "UDL"))
        assertFalse(directionPinMatches(null, "UDLR"))
        assertFalse("nothing set and nothing entered is not a match", directionPinMatches("", ""))
    }

    @Test
    fun theWaitIsSaidInMinutesAChildCanRead() {
        assertEquals("Wait a minute. Then try again.", KidWords.tooManyTries(1))
        assertEquals("Wait a minute. Then try again.", KidWords.tooManyTries(60))
        assertEquals("Wait 2 minutes. Then try again.", KidWords.tooManyTries(61))
        assertEquals("Wait 15 minutes. Then try again.", KidWords.tooManyTries(900))
    }
}
