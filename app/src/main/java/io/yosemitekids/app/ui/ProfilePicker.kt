package io.yosemitekids.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.yosemitekids.app.data.DeviceLocks
import io.yosemitekids.app.data.GuessLock
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.directionPinMatches
import io.yosemitekids.app.data.isValidDirectionPin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The kid's face of a profile: a colored circle with a bundled Fluent Emoji
 * image when the APK carries one, else the emoji itself rendered large. The
 * lookup-by-name fallback means a missing asset degrades to text, never a hole.
 */
@Composable
fun ProfileAvatar(profile: Profile, size: Int, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val resId = remember(profile.avatar) {
        val name = FLUENT_AVATARS[profile.avatar]
        if (name == null) 0
        else context.resources.getIdentifier(name, "drawable", context.packageName)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(Color(profile.colorArgb))
    ) {
        if (resId != 0) {
            Image(
                painter = androidx.compose.ui.res.painterResource(resId),
                contentDescription = profile.name,
                modifier = Modifier.size((size * 0.68f).dp)
            )
        } else {
            Text(
                profile.avatar,
                fontSize = TextUnit(size * 0.5f, TextUnitType.Sp)
            )
        }
    }
}

/** Emoji → bundled Fluent Emoji 3D drawable (res/drawable-nodpi/avatar_*.png). */
val FLUENT_AVATARS: Map<String, String> = mapOf(
    "🦊" to "avatar_fox", "🐼" to "avatar_panda", "🦁" to "avatar_lion",
    "🐸" to "avatar_frog", "🐰" to "avatar_rabbit", "🦄" to "avatar_unicorn",
    "🐙" to "avatar_octopus", "🦖" to "avatar_trex",
    "🚗" to "avatar_car", "🚀" to "avatar_rocket", "🚂" to "avatar_train",
    "🚜" to "avatar_tractor", "🚁" to "avatar_helicopter", "⛵" to "avatar_sailboat",
    "🤖" to "avatar_robot", "👻" to "avatar_ghost", "🌟" to "avatar_star",
    "🌈" to "avatar_rainbow", "🍉" to "avatar_watermelon", "⚽" to "avatar_soccer",
    "🎸" to "avatar_guitar", "🧁" to "avatar_cupcake"
)

/**
 * The line under a kid on the picker: today's minutes in the pill's own
 * words ("45 min today"). The picker reads only the day's budget
 * (`remainingTodayMin`), so the clock it names is always "today".
 */
internal fun pickerTimeLabel(minutesLeft: Int): String = KidWords.timeLeft(minutesLeft * 60L).sentence

/**
 * Full-screen "Who's watching?" — one row of big tiles, D-pad and touch alike.
 * Picking a protected profile detours through the blind direction-PIN entry.
 * [remainingMinutes] (profile id → minutes left today) makes budget-stealing
 * visible on the tile itself; null entries show no number.
 */
@Composable
fun WhosWatchingScreen(
    profiles: List<Profile>,
    remainingMinutes: Map<String, Int?>,
    onOpenSettings: () -> Unit,
    onPicked: (Profile) -> Unit,
    formFactor: FormFactor = LocalFormFactor.current
) {
    // The device is being handed to a child, perhaps another one: a video
    // still floating in its corner window ends here.
    YieldPip()
    var pinFor by remember { mutableStateOf<Profile?>(null) }
    // The kid's own password - the one the browser takes - as a second way
    // past the lock, typed. Offered beside the PIN, never instead of it:
    // pickerGate says when. Verified with the same KidPassword the hub uses.
    var passwordFor by remember { mutableStateOf<Profile?>(null) }
    // Every wrong try at a kid's door is counted - the arrows and the typed
    // password together, because they open the same door - in the lock the
    // hub counts the browser's tries with, kept across a swipe from recents
    // (DeviceLocks). Its first read is a prefs file, so it loads off the main
    // thread; a tile tapped in the instant before it arrives keeps the picker
    // up until it has, rather than opening a door that counts nothing.
    val context = androidx.compose.ui.platform.LocalContext.current
    val locks by produceState<GuessLock?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { DeviceLocks.kids(context) }
    }
    val lock = locks

    passwordFor?.let { profile ->
        if (lock != null) {
            KidPasswordScreen(
                title = "${profile.name}'s password",
                waitSeconds = { lock.retryAfterSeconds(profile.id) },
                onCancel = { passwordFor = null },
                onEntered = { entered -> lock.attempt(profile.id) { io.yosemitekids.app.data.KidPassword.verify(profile.webPassword, entered) } },
                onOpen = { passwordFor = null; onPicked(profile) }
            )
            return
        }
    }

    pinFor?.let { profile ->
        if (lock != null) {
            DirectionPinScreen(
                title = "${profile.name}'s code",
                waitSeconds = { lock.retryAfterSeconds(profile.id) },
                onCancel = { pinFor = null },
                onEntered = { entered -> lock.attempt(profile.id) { directionPinMatches(profile.pin, entered) } },
                onOpen = { pinFor = null; onPicked(profile) },
                alternative = if (pickerGate(profile).passwordOffered) "Use the password instead" else null,
                onAlternative = { pinFor = null; passwordFor = profile }
            )
            return
        }
    }

    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }

    Surface(Modifier.fillMaxSize()) {
      Box(Modifier.fillMaxSize()) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxSize()
        ) {
            Text(
                KidWords.WHO_IS_WATCHING,
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold)
            )
            Spacer(Modifier.height(36.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(KidGeometry.PICKER_GAP.dp, Alignment.CenterHorizontally),
                contentPadding = PaddingValues(horizontal = 32.dp),
                modifier = Modifier.dpadHeldScrollThrottle(keys = DPAD_HORIZONTAL)
            ) {
                items(profiles.size, key = { profiles[it].id }) { i ->
                    val profile = profiles[i]
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = (if (i == 0) Modifier.focusRequester(firstFocus) else Modifier)
                            .tvFocusHighlight()
                            .clip(MaterialTheme.shapes.medium)
                            .clickable {
                                if (profile.pin != null) pinFor = profile else onPicked(profile)
                            }
                            .padding(KidGeometry.PICKER_PAD.dp)
                    ) {
                        ProfileAvatar(profile, size = KidGeometry.PICKER_FACE)
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // The set's lock, as the profile hub's badge and
                            // the resting banner draw it: chrome, so not an emoji.
                            if (profile.pin != null) {
                                Icon(
                                    YosemiteIcons.Lock,
                                    contentDescription = "Has a code",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                            }
                            Text(
                                profile.name,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        remainingMinutes[profile.id]?.let { left ->
                            Text(
                                pickerTimeLabel(left),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
        // In the corner, off the child's path: nothing under the kids, so the
        // remote's Down from a kid lands nowhere, and Up reaches the door.
        ParentDoor(
            onOpenSettings,
            Modifier
                .align(Alignment.TopEnd)
                .padding(
                    end = if (formFactor.isTv) TV_SAFE_H else 8.dp,
                    top = if (formFactor.isTv) TV_SAFE_V else 8.dp
                ),
            formFactor
        )
      }
    }
}

/**
 * The picker's door to a parent's settings: a gear with a lock badge and a
 * small "Parents", in the top corner on both faces.
 *
 * On the phone a tap opens it and the parent PIN is behind it. On the
 * television the settings screen has no PIN (Settings.kt, `isTv ->
 * Stage.Editor`, kept ungated on purpose), so the door is out of the row's
 * d-pad path and opens only on a held OK ([dpadLongPress]); a short press
 * does nothing, and the door says "Hold OK for parent settings" while the
 * remote is on it. A child who wanders onto it does not land on the QR and the
 * Update button. KidSurface "picker" records the difference.
 */
@Composable
private fun ParentDoor(onOpen: () -> Unit, modifier: Modifier, formFactor: FormFactor) {
    var focused by remember { mutableStateOf(false) }
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .then(
                if (formFactor.isTv) Modifier
                    .tvFocusHighlight(cornerRadius = 24.dp) { focused = it }
                    .dpadLongPress(onOpen)
                    .clip(shape)
                    .focusable()
                    .semantics(mergeDescendants = true) { contentDescription = "Parent settings, hold OK" }
                else Modifier
                    .clip(shape)
                    .clickable(onClickLabel = "Parent settings", onClick = onOpen)
                    .semantics(mergeDescendants = true) { contentDescription = "Parent settings" }
            )
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Box {
            Icon(YosemiteIcons.Settings, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
            Icon(
                YosemiteIcons.Lock,
                contentDescription = null,
                tint = tint,
                modifier = Modifier
                    .size(12.dp)
                    .align(Alignment.BottomEnd)
                    .offset(x = 3.dp, y = 3.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            if (formFactor.isTv && focused) "Hold OK for parent settings" else "Parents",
            style = MaterialTheme.typography.labelSmall,
            color = tint
        )
    }
}

/**
 * Blind PIN entry, Google-TV style: the code is four D-pad presses
 * (↑ ↓ ◀ ▶ and the OK button) and the screen shows only dots filling up —
 * a sibling on the couch sees nothing worth memorizing. Touch devices get
 * the same five buttons, so one code works everywhere.
 *
 * [onEntered] checks a complete code inside the kid's [GuessLock], off the
 * main thread like every credential check here; a wrong code resets the dots
 * with an error, and a closed door ignores the pad and says how long, in
 * [KidWords.tooManyTries], until it opens again.
 */
@Composable
fun DirectionPinScreen(
    title: String,
    onCancel: () -> Unit,
    onEntered: (String) -> GuessLock.Attempt,
    /** Seconds until this kid's door opens again; 0 while it is open. */
    waitSeconds: () -> Long,
    /** The code was right. */
    onOpen: () -> Unit,
    /** A second way in, offered under the pad when there is one ("Use the password instead"). */
    alternative: String? = null,
    onAlternative: (() -> Unit)? = null,
    /** Which gesture the prompt names: the remote's buttons, or the arrows on the screen. */
    formFactor: FormFactor = LocalFormFactor.current
) {
    var entered by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var wait by remember { mutableLongStateOf(waitSeconds()) }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    // A closed door counts itself down, so the pad wakes when it opens.
    LaunchedEffect(wait > 0) {
        while (wait > 0) {
            delay(1000)
            wait = waitSeconds()
        }
    }

    fun press(dir: Char) {
        if (checking || wait > 0 || entered.length >= 4) return
        entered += dir
        if (entered.length == 4) {
            val code = entered
            entered = ""
            checking = true
            scope.launch {
                val a = withContext(Dispatchers.Default) { onEntered(code) }
                checking = false
                when (a) {
                    GuessLock.Attempt.Open -> onOpen()
                    is GuessLock.Attempt.Wrong -> { wrong = true; wait = a.closedForSeconds }
                    is GuessLock.Attempt.Wait -> { wrong = false; wait = a.seconds }
                }
            }
        } else wrong = false
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(focus)
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionUp -> { press('U'); true }
                        Key.DirectionDown -> { press('D'); true }
                        Key.DirectionLeft -> { press('L'); true }
                        Key.DirectionRight -> { press('R'); true }
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { press('C'); true }
                        Key.Back, Key.Escape -> { onCancel(); true }
                        else -> false
                    }
                }
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                KidWords.pinPrompt(onRemote = formFactor.isTv),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (wait > 0) {
                // The browser's sign-in says this in the same words, from the
                // hub's count of the same password (KidWords.tooManyTries).
                // Ordinary text colour: a wait is how things are, not a fault.
                Spacer(Modifier.height(8.dp))
                Text(KidWords.tooManyTries(wait))
            } else if (wrong) {
                Spacer(Modifier.height(8.dp))
                Text("That wasn't it — try again", color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(28.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                repeat(4) { i ->
                    Box(
                        Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(
                                if (i < entered.length) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                    )
                }
            }
            Spacer(Modifier.height(32.dp))
            // Touch path: same four arrows as buttons. On TV these are never
            // reached — the key handler above consumes D-pad presses first.
            DirectionArrowPad(onPress = ::press)
            Spacer(Modifier.height(20.dp))
            if (alternative != null && onAlternative != null) {
                TextButton(onClick = onAlternative, modifier = Modifier.tvFocusHighlight()) { Text(alternative) }
            }
            TextButton(onClick = onCancel) { Text("Go back") }
        }
    }
}

/**
 * The typed way in: the kid's own password, the one the browser takes, so a
 * child who knows it is not stuck at the four presses on a phone. Verified
 * against the same PBKDF2 record the hub verifies against (KidPassword);
 * nothing here compares text. Counted in the same per-kid [GuessLock] as the
 * arrows, and checked off the main thread: the derivation is a tenth of a
 * second of CPU, which on the main thread was a dropped frame on every try
 * while the parent PIN beside it had always run on Dispatchers.Default.
 */
@Composable
fun KidPasswordScreen(
    title: String,
    onCancel: () -> Unit,
    onEntered: (String) -> GuessLock.Attempt,
    /** Seconds until this kid's door opens again; 0 while it is open. */
    waitSeconds: () -> Long,
    /** The password was right. */
    onOpen: () -> Unit
) {
    var entered by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var wait by remember { mutableLongStateOf(waitSeconds()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(wait > 0) {
        while (wait > 0) {
            delay(1000)
            wait = waitSeconds()
        }
    }
    fun submit() {
        if (entered.isEmpty() || checking || wait > 0) return
        val typed = entered
        checking = true
        scope.launch {
            val a = withContext(Dispatchers.Default) { onEntered(typed) }
            checking = false
            when (a) {
                GuessLock.Attempt.Open -> onOpen()
                is GuessLock.Attempt.Wrong -> { wrong = true; entered = ""; wait = a.closedForSeconds }
                is GuessLock.Attempt.Wait -> { wrong = false; entered = ""; wait = a.seconds }
            }
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxSize().padding(24.dp)
        ) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                "The same password you use in the browser",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(20.dp))
            androidx.compose.material3.OutlinedTextField(
                value = entered,
                onValueChange = { entered = it; wrong = false },
                singleLine = true,
                enabled = !checking && wait == 0L,
                isError = wrong,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { submit() }),
                modifier = Modifier.tvFocusHighlight()
            )
            if (wait > 0) {
                Spacer(Modifier.height(8.dp))
                Text(KidWords.tooManyTries(wait))
            } else if (wrong) {
                Spacer(Modifier.height(8.dp))
                Text("That wasn't it — try again", color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = onCancel, modifier = Modifier.tvFocusHighlight()) { Text("Go back") }
                androidx.compose.material3.Button(
                    onClick = { submit() },
                    enabled = !checking && wait == 0L,
                    modifier = Modifier.tvFocusHighlight()
                ) { Text("Unlock") }
            }
        }
    }
}

/** What stands between a tile and the profile, and whether a typed password may stand in for it. */
data class PickerGate(val askPin: Boolean, val passwordOffered: Boolean)

/**
 * The PIN is the phone's lock and stays the only thing that locks it: a kid
 * with a browser password and no PIN opens with a tap, as before 1.9.0. The
 * password is offered only beside a PIN and only when one is set, so "Use the
 * password instead" never leads to a screen that cannot unlock anything.
 * `PickerGateTest` holds the four cases.
 */
internal fun pickerGate(profile: Profile): PickerGate = PickerGate(
    askPin = profile.pin != null,
    passwordOffered = profile.pin != null && profile.webPassword != null
)

/**
 * The D-pad diamond (↑ ↓ ← → around OK) for entering and setting codes.
 *
 * Five keys of equal weight. OK is one of the code's five symbols ('C'), not
 * a submit: the code goes in on its fourth press, whatever that press is.
 * Drawn filled, like a primary button, it read as "press when done", and a
 * press after the fourth arrow is the first letter of the next try. Only the
 * label's size differs, because "OK" is two letters where an arrow is one
 * glyph.
 */
@Composable
fun DirectionArrowPad(onPress: (Char) -> Unit) {
    @Composable
    fun key(label: String, dir: Char) {
        IconButton(
            onClick = { onPress(dir) },
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Text(
                label,
                style = if (label.length > 1) MaterialTheme.typography.labelLarge
                else MaterialTheme.typography.titleLarge
            )
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        key("↑", 'U')
        Row(verticalAlignment = Alignment.CenterVertically) {
            key("←", 'L')
            key("OK", 'C')
            key("→", 'R')
        }
        key("↓", 'D')
    }
}

/** Human-readable form of a stored code, for the parent editor only. */
fun directionPinArrows(pin: String): String =
    if (!isValidDirectionPin(pin)) pin
    else pin.map {
        when (it) {
            'U' -> "↑"; 'D' -> "↓"; 'L' -> "←"; 'R' -> "→"; else -> "OK"
        }
    }.joinToString(" ")
