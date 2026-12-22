package io.yosemitekids.app

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import io.yosemitekids.app.ui.framesWhileStarted
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A stopped screen recomposes nothing, even one that would go on for ever.
 *
 * The composition here marks itself changed on every pass, as a page fade does
 * while it cannot finish. That is what kept the home busy behind the player.
 */
class OnScreenTest {

    private class Nothing : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    @Test
    fun `a screen that never settles stops while hidden and carries on when shown`() = runBlocking {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        val life = owner.lifecycle
        val frames = BroadcastFrameClock()
        val clock = framesWhileStarted(frames, life)
        val recomposer = Recomposer(coroutineContext + clock)
        val running = launch(clock, CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }

        var passes = 0
        val composition = Composition(Nothing(), recomposer)
        composition.setContent {
            val n = remember { mutableIntStateOf(0) }
            n.intValue
            passes++
            SideEffect { n.intValue++ }
        }
        suspend fun run(count: Int) = repeat(count) {
            Snapshot.sendApplyNotifications()
            repeat(5) { yield() }
            frames.sendFrame(it * 16_000_000L)
            repeat(5) { yield() }
        }

        life.handleLifecycleEvent(Lifecycle.Event.ON_START)
        run(10)
        assertTrue("the composition was meant to keep going, made $passes passes", passes >= 9)

        life.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        // One frame may already have been asked for when the screen went.
        run(2)
        val hidden = passes
        run(60)
        assertEquals("a hidden screen went on recomposing", hidden, passes)

        life.handleLifecycleEvent(Lifecycle.Event.ON_START)
        run(10)
        assertTrue("what changed while hidden was never drawn", passes > hidden)

        composition.dispose()
        recomposer.cancel()
        running.cancel()
    }
}
