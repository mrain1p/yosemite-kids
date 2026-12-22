package io.yosemitekids.app.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.PausableMonotonicFrameClock
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay

/*
 * A screen nobody can see does no work.
 *
 * Compose stops *animations* when an activity stops, but it goes on
 * recomposing. Those two together never settle: the home's page fade
 * (AnimatedContent) marks itself changed on every pass until its animation
 * ends, and while the home is hidden the animation cannot end. One sync landing
 * behind the player was enough, and the home then rebuilt itself sixty times a
 * second until somebody opened the app again. On a television, whose LanService
 * keeps the process alive for days, that was more than half a core around the
 * clock. Guard 113 holds the three doors below.
 */

/**
 * [frames], held back while [lifecycle] is stopped. A recomposition waits for a
 * frame, so holding the frames holds every recomposition, whatever asked for
 * it; what changed meanwhile is drawn once, on the way back in.
 */
internal fun framesWhileStarted(frames: MonotonicFrameClock, lifecycle: Lifecycle): MonotonicFrameClock {
    val clock = PausableMonotonicFrameClock(frames)
    lifecycle.addObserver(LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> clock.resume()
            Lifecycle.Event.ON_STOP -> clock.pause()
            else -> Unit
        }
    })
    return clock
}

/**
 * The one way an activity here sets its content. Nothing in [content] is
 * recomposed while the activity is stopped, so work that has to happen behind
 * another screen, or in the dark, belongs in a scope and not in an effect.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal fun ComponentActivity.setScreenContent(content: @Composable () -> Unit) {
    val ui = AndroidUiDispatcher.CurrentThread
    val frames = framesWhileStarted(checkNotNull(ui[MonotonicFrameClock]), lifecycle)
    setContent(
        parent = window.decorView.createLifecycleAwareWindowRecomposer(ui + frames, lifecycle),
        content = content
    )
}

/**
 * The wait inside every repeating effect: [ms], and then until the screen is
 * showing. A bare `delay` keeps a clock, a store poll or a LAN poll running
 * behind a screen nobody can see.
 */
internal suspend fun screenTick(ms: Long) {
    delay(ms)
    withFrameNanos { }
}
