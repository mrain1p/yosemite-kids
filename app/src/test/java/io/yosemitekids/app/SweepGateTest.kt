package io.yosemitekids.app

import io.yosemitekids.app.data.SweepGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * The sweep's claim, and the word a nudge leaves when it finds one running.
 *
 * The hub nudges every device after any change, including the device whose
 * own push caused it, so that echo lands mid-sweep every time - and it used
 * to be dropped, leaving a console edit to the worker's next tick. These pin
 * the three states: a nudge mid-sweep owes exactly one more pass, an ordinary
 * caller owes nothing, and no interleaving loses a nudge.
 */
class SweepGateTest {

    @Test
    fun `a second caller finds the sweep taken`() {
        val gate = SweepGate()
        assertTrue(gate.claim(false))
        assertTrue(gate.running)
        assertFalse(gate.claim(false))
        assertFalse("nothing was owed, so the owner lets go", gate.again())
        assertFalse(gate.running)
    }

    @Test
    fun `nudges mid-sweep owe exactly one more pass`() {
        val gate = SweepGate()
        assertTrue(gate.claim(false))
        assertFalse(gate.claim(true))
        assertFalse(gate.claim(true))
        assertTrue("two nudges owe one pass", gate.again())
        assertTrue("and the owner still holds it", gate.running)
        assertFalse(gate.again())
        assertFalse(gate.running)
    }

    @Test
    fun `an ordinary caller mid-sweep owes nothing`() {
        // The worker and the screen's own refresh are not news: the pass
        // already running reads everything they would have read.
        val gate = SweepGate()
        assertTrue(gate.claim(false))
        assertFalse(gate.claim(false))
        assertFalse(gate.again())
    }

    @Test
    fun `a nudge after release takes the sweep itself`() {
        val gate = SweepGate()
        assertTrue(gate.claim(false))
        assertFalse(gate.again())
        assertTrue(gate.claim(true))
    }

    @Test
    fun `abandon lets go and forgets what was owed`() {
        // A pass that threw: the next tick retries, so the owed pass is not
        // worth a latch that could outlive the exception.
        val gate = SweepGate()
        assertTrue(gate.claim(false))
        assertFalse(gate.claim(true))
        gate.abandon()
        assertFalse(gate.running)
        assertTrue(gate.claim(false))
        assertFalse(gate.again())
    }

    @Test
    fun `under contention no nudge is lost`() {
        // Every caller does what reconcile does: claim, then pass after pass
        // while again() says one is owed. A nudge stamped at t, just before it
        // asks, and refused, must be followed by a pass that STARTED after t:
        // that pass reads whatever the nudge was about. Otherwise it was
        // dropped.
        val gate = SweepGate()
        val seq = AtomicLong()
        val passStarts = Collections.synchronizedList(ArrayList<Long>())
        val refusedNudges = Collections.synchronizedList(ArrayList<Long>())
        val threads = 8
        val calls = 2000
        val go = CountDownLatch(1)
        val workers = (0 until threads).map { n ->
            thread {
                val rnd = Random(n)
                go.await()
                repeat(calls) {
                    val nudged = rnd.nextBoolean()
                    val t = if (nudged) seq.incrementAndGet() else 0L
                    if (gate.claim(nudged)) {
                        do {
                            passStarts += seq.incrementAndGet()
                            if (rnd.nextInt(4) == 0) Thread.yield()
                        } while (gate.again())
                    } else if (nudged) {
                        refusedNudges += t
                    }
                }
            }
        }
        go.countDown()
        workers.forEach { it.join() }
        assertFalse("the last owner let go", gate.running)
        val starts = passStarts.toList()
        val latestStart = starts.maxOrNull() ?: 0L
        assertTrue("some nudges met a running sweep, or this proved nothing", refusedNudges.isNotEmpty())
        refusedNudges.toList().forEach { t ->
            assertTrue("a nudge refused at $t was followed by no pass", latestStart > t)
        }
    }
}
