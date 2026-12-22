package io.yosemitekids.app.ui

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp

/**
 * Which of the two shapes this app takes. One APK ships to a phone in a hand
 * and a television across a room, and almost every layout decision downstream
 * is really this decision — how big a tile is, whether a row is a grid, and
 * whether the thing that moves is a finger or a d-pad.
 *
 * It is deliberately two values and not a size class. The split that matters
 * here is *input and distance*, not width: a tablet held at arm's length wants
 * the phone's layout at a larger size, not the ten-foot one.
 */
enum class FormFactor {
    Phone,
    Tv;

    val isTv: Boolean get() = this == Tv
    val isPhone: Boolean get() = this == Phone
}

/**
 * The one place the question is asked. Before this, the same two lines were
 * inlined in four separate files and the answer travelled onward under four
 * different names (`cards`, `rounded`, `greet`, `voice`), which made it
 * impossible to tell from a call site whether two screens were making the same
 * decision or two different ones.
 *
 * Not to be confused with the identical-looking check in `data/DeviceKind.kt`,
 * which answers "what kind of device is this on the LAN" and decides whether a
 * device auto-assumes the KID role. Same expression, different question —
 * folding them together would couple pairing behaviour to a layout concern.
 */
fun formFactorOf(context: Context): FormFactor =
    // The application's: a UiModeManager holds the context it came from for the
    // life of the process, so an activity's own kept every closed player.
    if ((context.applicationContext.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager)
            .currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    ) FormFactor.Tv else FormFactor.Phone

/**
 * Seeded once per Activity in `onCreate`, before any composition runs.
 *
 * A process-wide value rather than something threaded through a provider,
 * because a device does not become a television: this is fixed for the life of
 * the process, and wrapping two large `setContent` bodies in another brace
 * level to carry a constant buys nothing but a diff.
 */
object DeviceShape {
    @Volatile
    var current: FormFactor = FormFactor.Phone
        private set

    fun seed(context: Context) {
        current = formFactorOf(context)
    }
}

/**
 * The form factor for everything in the composition.
 *
 * **Containers read this; leaves take a parameter defaulted from it.** That
 * rule is the whole point, and it is worth stating because the shortcut is so
 * tempting: if a leaf composable reads `LocalFormFactor.current` directly then
 * no `@Preview` and no Compose test can ever render it in the other shape, and
 * the app quietly becomes harder to check than it was before this existed. The
 * failure is silent — everything still compiles and still runs on a device.
 *
 * Guard 31 in `scripts/check.{ps1,sh}` enforces it.
 *
 * Its default reads [DeviceShape], so a preview or a test can still put either
 * shape in place with `CompositionLocalProvider(LocalFormFactor provides …)`
 * without the app needing a provider on every screen.
 */
val LocalFormFactor = staticCompositionLocalOf { DeviceShape.current }

/**
 * The television's safe band, across: five per cent of a 960 x 540 dp panel
 * on each side may be off the glass on a set that overscans, and the family
 * that owns that set has no way to say so. This is the handoff's own "64px" on
 * its 1280-wide frames (`tvUnits(64f)`).
 *
 * It held 33 dp until now, which was the handoff's 720p figure (3.4 per cent
 * of 960), and the rail was drawn 10.5 dp from the edge regardless. A surface
 * may run under the band; words, marks and anything the remote lands on may
 * not. Guard 103 holds the wiring, `ChannelsScreenTest` the arithmetic.
 */
val TV_SAFE_H = 48.dp

/** The safe band down: five per cent of a 540 dp panel's height. See [TV_SAFE_H]. */
val TV_SAFE_V = 27.dp

/**
 * The inset every kid-facing page gets from the screen host on a television's
 * free edge — the one place the ten-foot margin is decided, so no screen has
 * to remember it. It is the safe band itself.
 */
val TV_PAGE_GUTTER = TV_SAFE_H

/**
 * The gap between the rail and the page beside it: room for a focused tile's
 * lift and ring. The rail itself is the band on that side.
 */
val TV_BESIDE_RAIL = 20.dp
