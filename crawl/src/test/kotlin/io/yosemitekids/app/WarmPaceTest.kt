package io.yosemitekids.app

import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.WarmPace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/**
 * Which channels a page-1 warm asks for, and how it walks them.
 *
 * Both warm paths - the worker's and the home's - go through these two
 * functions, so their rules are the warm's whole footprint at YouTube: a
 * window nothing younger gets past, a cap spent on the stalest first, and a
 * loop that pauses between channels and stops at a wall. The pace's values
 * are pinned in `CrawlPacingTest`; these pin the behaviour.
 */
class WarmPaceTest {

    private fun source(id: String) =
        Source(id, "https://www.youtube.com/@$id", id, null, SourceKind.CHANNEL)

    private fun ages(vararg pairs: Pair<String, Long>): (Source) -> Long {
        val map = pairs.toMap()
        return { s -> map[s.id] ?: 0L }
    }

    private val hours = 60 * 60_000L

    @Test
    fun `a page younger than the window is not asked for again`() {
        val all = listOf(source("young"), source("due"))
        val picked = WarmPace.pick(
            all, ages("young" to WarmPace.FRESH_MS - 1, "due" to WarmPace.FRESH_MS)
        )
        assertEquals(listOf("due"), picked.map { it.id })
    }

    @Test
    fun `a channel with nothing cached leads the walk`() {
        // The caller answers Long.MAX_VALUE for a channel with no cache file:
        // a just-added channel is the one a kid is most likely to open and the
        // one guaranteed to show nothing.
        val all = listOf(source("old"), source("brandNew"))
        val picked = WarmPace.pick(
            all, ages("old" to 30 * hours, "brandNew" to Long.MAX_VALUE), perRun = 1
        )
        assertEquals(listOf("brandNew"), picked.map { it.id })
    }

    @Test
    fun `the stalest go first and the cap holds`() {
        val three = listOf(source("a"), source("b"), source("c"))
        val age = ages("a" to 3 * hours, "b" to 9 * hours, "c" to 5 * hours)
        assertEquals(listOf("b", "c"), WarmPace.pick(three, age, perRun = 2).map { it.id })
        assertTrue(WarmPace.pick(three, age, perRun = -1).isEmpty())
        assertEquals(3, WarmPace.pick(three, age, perRun = 99).size)
        val thirty = (1..30).map { source("c$it") }
        assertEquals(WarmPace.PER_RUN, WarmPace.pick(thirty, { 30 * hours }).size)
    }

    @Test
    fun `a pull narrows the window to ten minutes`() {
        val all = listOf(source("eleven"), source("nine"))
        val age = ages("eleven" to 11 * 60_000L, "nine" to 9 * 60_000L)
        assertEquals(listOf("eleven"), WarmPace.pick(all, age, userAsked = true).map { it.id })
        assertTrue(WarmPace.pick(all, age, userAsked = false).isEmpty())
    }

    @Test
    fun `every channel is reached by enough walks`() {
        // Thirty stale channels, the default cap: picked channels go to age
        // zero, the rest grow older by a five-minute sweep. A starvation bug
        // shows as one channel never picked, which in a real family reads as
        // "that channel never gets new videos".
        val all = (1..30).map { source("c$it") }
        val age = all.associate { it.id to WarmPace.FRESH_MS + it.id.drop(1).toLong() }.toMutableMap()
        val reached = mutableSetOf<String>()
        repeat(3) {
            val picked = WarmPace.pick(all, { s -> age.getValue(s.id) })
            picked.forEach { age[it.id] = 0L; reached += it.id }
            all.filter { it !in picked }.forEach { age[it.id] = age.getValue(it.id) + 5 * 60_000L }
        }
        assertEquals("never reached: ${all.map { it.id } - reached}", all.size, reached.size)
    }

    @Test
    fun `two channels that always fail do not stall every walk`() = runBlocking {
        // Both warm paths stamp a failed unit as they stamp a gone one. Left
        // unstamped, two channels that fail every time (a parse error, not
        // "gone") became the two stalest, led every walk and stopped it at
        // two failures in a row, and no other channel was warmed again. This
        // drives pick and walk the way the callers do, a sweep five minutes
        // apart, and asks that every channel that answers is reached.
        val all = (1..6).map { source("c$it") }
        val broken = setOf("c1", "c2")
        val stampedAt = all.associate { it.id to Long.MIN_VALUE / 2 }.toMutableMap()
        var clock = 0L
        val reached = mutableSetOf<String>()
        repeat(4) {
            val picked = WarmPace.pick(all, { s -> clock - stampedAt.getValue(s.id) }, perRun = 3)
            WarmPace.walk(
                picked,
                onFailure = { s, _ -> stampedAt[s.id] = clock },
                delayMs = 0
            ) { s ->
                if (s.id in broken) throw RuntimeException("parse error")
                stampedAt[s.id] = clock
                reached += s.id
            }
            clock += WarmPace.FRESH_MS + 5 * 60_000L
        }
        assertEquals(all.map { it.id }.toSet() - broken, reached)
    }

    @Test
    fun `the walk pauses between channels and never before the first`() = runBlocking {
        val starts = mutableListOf<Long>()
        val walked = WarmPace.walk(listOf(1, 2, 3), delayMs = 25) { starts += System.nanoTime() }
        assertEquals(3, walked.done)
        starts.zipWithNext { a, b -> assertTrue("gap ${(b - a) / 1_000_000} ms", b - a >= 25_000_000L) }

        val began = System.nanoTime()
        WarmPace.walk(listOf(1), delayMs = 10_000) { }
        assertTrue("one item waited before it ran", System.nanoTime() - began < 5_000_000_000L)
    }

    @Test
    fun `a channel YouTube calls gone is reported and the walk goes on`() = runBlocking {
        val goneItems = mutableListOf<Pair<Int, String>>()
        val ran = mutableListOf<Int>()
        val walked = WarmPace.walk(
            listOf(1, 2, 3),
            onGone = { item, why -> goneItems += item to why },
            delayMs = 0
        ) { item ->
            if (item == 1) throw ContentNotAvailableException("Got error: \"This channel does not exist.\"")
            ran += item
        }
        assertEquals(listOf(1 to "This channel does not exist."), goneItems)
        assertEquals(listOf(2, 3), ran)
        assertEquals(WarmPace.Walked(done = 2, gone = 1, failed = 0, stopped = false), walked)
    }

    @Test
    fun `two failures in a row end the walk`() = runBlocking {
        val ran = mutableListOf<Int>()
        val failures = mutableListOf<Int>()
        val walked = WarmPace.walk(listOf(1, 2, 3), onFailure = { item, _ -> failures += item }, delayMs = 0) { item ->
            ran += item
            if (item <= 2) throw RuntimeException("timeout")
        }
        assertEquals(listOf(1, 2), ran)
        assertEquals(listOf(1, 2), failures)
        assertTrue(walked.stopped)
        assertEquals(2, walked.failed)
    }

    @Test
    fun `a failure between successes does not end the walk`() = runBlocking {
        val ran = mutableListOf<Int>()
        val walked = WarmPace.walk(listOf(1, 2, 3, 4), delayMs = 0) { item ->
            ran += item
            if (item % 2 == 1) throw RuntimeException("flaky")
        }
        assertEquals(listOf(1, 2, 3, 4), ran)
        assertFalse(walked.stopped)
        assertEquals(WarmPace.Walked(done = 2, gone = 0, failed = 2, stopped = false), walked)
    }

    @Test
    fun `a bot wall ends the walk at once`() = runBlocking {
        val ran = mutableListOf<Int>()
        val walked = WarmPace.walk(listOf(1, 2), delayMs = 0) { item ->
            ran += item
            throw RuntimeException("wrapped", ReCaptchaException("x", "u"))
        }
        assertEquals(listOf(1), ran)
        assertTrue(walked.stopped)
    }

    @Test
    fun `cancellation is not a failure`() = runBlocking {
        var failures = 0
        try {
            WarmPace.walk(listOf(1, 2), onFailure = { _, _ -> failures++ }, delayMs = 0) {
                throw CancellationException("left the screen")
            }
            fail("a cancelled unit must cancel the walk")
        } catch (e: CancellationException) {
            assertEquals("left the screen", e.message)
        }
        assertEquals(0, failures)
    }
}
