package io.yosemitekids.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigStore
import io.yosemitekids.app.data.DeviceLocks
import io.yosemitekids.app.data.FirstKid
import io.yosemitekids.app.data.GuessLock
import io.yosemitekids.app.data.LanClient
import io.yosemitekids.app.data.LanServer
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.PairedDevice
import io.yosemitekids.app.data.PairingStore
import io.yosemitekids.app.data.PairingWindow
import io.yosemitekids.app.data.Page
import io.yosemitekids.app.data.SettingsLines
import io.yosemitekids.app.data.SettingsSurface
import io.yosemitekids.app.data.SettingsStore
import io.yosemitekids.app.data.SourceCache
import io.yosemitekids.app.data.SourceDoor
import io.yosemitekids.app.data.VideoRulings
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import io.yosemitekids.app.data.CHANNEL_LAYOUT_POPULAR
import io.yosemitekids.app.data.CHANNEL_ORDER_ALPHA
import io.yosemitekids.app.data.CHANNEL_ORDER_ALPHA_DESC
import io.yosemitekids.app.data.CHANNEL_ORDER_RANDOM
import io.yosemitekids.app.data.CHANNEL_ORDER_LATEST
import io.yosemitekids.app.data.YouTubeRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.Dispatchers

/** Holds the TV's running LAN server so the settings QR can reference it. */
object LanServerHolder {
    @Volatile
    var server: LanServer? = null
}

/**
 * Parent-gated admin: biometrics on phones, PIN pad on TVs, then a form-based
 * editor — channel search, screen-time steppers, grants, pairing, updates.
 */
@Composable
fun SettingsFlow(
    settings: SettingsStore,
    configStore: ConfigStore,
    pairingStore: PairingStore,
    isTv: Boolean,
    isKidDevice: Boolean = false,
    /**
     * Force a config sweep now, instead of waiting for the five-minute poll.
     * Without it, 'did my change reach the TV?' is only answerable by waiting,
     * which is the wrong shape for a question a parent asks while standing in
     * front of the TV.
     */
    onSyncNow: () -> Unit = {},
    onDone: (changed: Boolean) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = context as? androidx.fragment.app.FragmentActivity
    fun screenLockReady(): Boolean =
        activity != null && androidx.biometric.BiometricManager.from(context).canAuthenticate(
            androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
        ) == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
    val biometricsAvailable = remember { screenLockReady() }
    var stage by remember {
        mutableStateOf(
            when {
                // A TV has no gate, on purpose. Its screen holds no credential
                // and nothing to edit: the QR says where to ASK and carries no
                // secret, then the fingerprint, the build, and Update, which
                // only raises the system installer for this project's signed
                // release, and the person at the TV still confirms it. Its one
                // exposure is the first-admin window (PairingWindow), and only
                // on a TV no phone manages yet: once a phone is approved a
                // request lands in pending (LanServer.pairVerdict), and a sole
                // admin cannot take itself off (/admin-leave answers 409), so a
                // managed TV never re-arms the window. A PIN pad driven by a
                // remote would guard nothing further and cost every parent at
                // the TV. A "forget all phones" button here was rejected for
                // the same reason: it would hand the admin slot to whoever
                // holds the remote.
                isTv -> Stage.Editor
                biometricsAvailable -> Stage.Biometric
                settings.hasPin() -> Stage.Enter
                else -> Stage.Create
            }
        )
    }
    var firstPin by remember { mutableStateOf("") }
    // "Forgot the PIN?" asks, over the pad; see ForgotPinDialog.
    var forgot by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // For the parent PIN's lock, whose first read is a prefs file: kept off
    // the main thread even from the biometric callback, which runs on it.
    val gateScope = rememberCoroutineScope()

    BackHandler { onDone(false) }

    MaterialTheme(colorScheme = AdminDarkColors) {
    Surface(Modifier.fillMaxSize()) {
        when (stage) {
            Stage.Biometric -> {
                LaunchedEffect(Unit) {
                    val prompt = androidx.biometric.BiometricPrompt(
                        activity!!,
                        androidx.core.content.ContextCompat.getMainExecutor(context),
                        object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(
                                result: androidx.biometric.BiometricPrompt.AuthenticationResult
                            ) {
                                // A parent proved who they are, so the PIN's
                                // count of wrong guesses is forgotten - a
                                // child's mashing never outlasts the parent
                                // walking up with their thumb.
                                gateScope.launch(Dispatchers.IO) {
                                    DeviceLocks.parent(context).passed(DeviceLocks.PARENT)
                                }
                                stage = Stage.Editor
                            }

                            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                                if (settings.hasPin()) stage = Stage.Enter else onDone(false)
                            }
                        }
                    )
                    prompt.authenticate(
                        androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                            .setTitle("Parents only")
                            .setSubtitle("Confirm it's you to open settings")
                            .setAllowedAuthenticators(
                                androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                                    androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                            )
                            .build()
                    )
                }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "Confirm it's you…",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Stage.Enter -> key(stage, error) {
                // The stretched hash costs ~100ms of CPU — off the main thread,
                // or every PIN entry drops frames on a TV box.
                //
                // And every try is counted, in the parent's own GuessLock
                // (DeviceLocks): five wrong close the PIN path for a minute,
                // doubling to five. Ten thousand codes with no pause was the
                // weakest door on the device guarding the most valuable thing
                // on it. Its own instance, so a child guessing at a sibling's
                // code never locks a parent out; biometrics are never counted.
                val scope = rememberCoroutineScope()
                var checking by remember { mutableStateOf(false) }
                val closedFor by produceState(0L) {
                    value = withContext(Dispatchers.IO) {
                        DeviceLocks.parent(context).retryAfterSeconds(DeviceLocks.PARENT)
                    }
                }
                if (forgot) {
                    ForgotPinDialog(
                        // Asked afresh each time the dialog opens, not the
                        // gate's first answer: the no-lock branch sends the
                        // parent off to set one, and the next "Forgot the
                        // PIN?" after they come back must offer it.
                        screenLock = remember { screenLockReady() },
                        onUseScreenLock = { forgot = false; stage = Stage.Biometric },
                        onDismiss = { forgot = false }
                    )
                }
                // What the PIN protects, said where it is asked for; the pad
                // used to be a title and four dots.
                PinPad(
                    title = "Enter parent PIN",
                    subtitle = "Channels, screen time and every setting on this phone sit behind it.",
                    error = error ?: parentWait(closedFor),
                    onForgot = { forgot = true }
                ) { pin ->
                    if (!checking) {
                        checking = true
                        scope.launch {
                            val a = withContext(Dispatchers.Default) { DeviceLocks.parent(context).attempt(DeviceLocks.PARENT) { settings.checkPin(pin) } }
                            checking = false
                            when (a) {
                                GuessLock.Attempt.Open -> {
                                    error = null
                                    stage = Stage.Editor
                                }
                                is GuessLock.Attempt.Wrong -> error = parentWait(a.closedForSeconds) ?: "Wrong PIN — try again"
                                is GuessLock.Attempt.Wait -> error = parentWait(a.seconds)
                            }
                        }
                    }
                }
            }
            Stage.Create -> key(stage) {
                PinPad(
                    title = "Set a parent PIN",
                    subtitle = "Only someone with this PIN can change channels, screen time or any " +
                        "other setting on this phone. Four digits.",
                    error = error
                ) { pin ->
                    firstPin = pin
                    error = null
                    stage = Stage.Confirm
                }
            }
            Stage.Confirm -> key(stage) {
                val scope = rememberCoroutineScope()
                var saving by remember { mutableStateOf(false) }
                PinPad(title = "Enter the same PIN again to confirm") { pin ->
                    when {
                        saving -> {}
                        pin == firstPin -> {
                            saving = true
                            scope.launch {
                                kotlinx.coroutines.withContext(
                                    kotlinx.coroutines.Dispatchers.Default
                                ) { settings.setPin(pin) }
                                stage = Stage.Editor
                            }
                        }
                        else -> {
                            error = "PINs didn't match — start again"
                            stage = Stage.Create
                        }
                    }
                }
            }
            Stage.Editor -> {
                // State, not the passed-in flag: dedicating the device to a kid
                // must swap this screen to the QR immediately — the parent is
                // standing there with the other phone ready to scan, and being
                // bounced out of settings first would read as "nothing happened".
                var kidDevice by remember { mutableStateOf(isKidDevice) }
                if (isTv) TvSettingsScreen(configStore, pairingStore)
                else if (kidDevice) KidDeviceScreen(configStore)
                else AdminScreen(configStore, pairingStore, onSyncNow, onDone,
                    onBecameKidDevice = { kidDevice = true })
            }
        }
    }
    }
}

private enum class Stage { Biometric, Enter, Create, Confirm, Editor }

/**
 * Settings on a kid's phone/tablet: nothing to edit here (the parent phone
 * owns the config) — just the pairing QR, like the TV screen, phone-shaped.
 */
@Composable
private fun KidDeviceScreen(configStore: ConfigStore) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        PairingPanel(configStore)
        Spacer(Modifier.height(20.dp))
        UpdateSection()
    }
}

// ---------------------------------------------------------------------------
// Admin editor
// ---------------------------------------------------------------------------

/** TV settings: no form — just the pairing QR and a live version line. All
 *  editing happens on the paired phone; pushes update this screen in place. */
@Composable
private fun TvSettingsScreen(configStore: ConfigStore, pairingStore: PairingStore) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            // Scrollable, because this column was not and the content outgrew a
            // 1080p screen: UpdateSection is the last child, so the version and
            // the Install button were the exact things clipped off the bottom.
            // A parent looking for "what build is this TV on, and can I update
            // it" found a screen that ended before the answer — the controls
            // were there and shipped and simply could not be seen.
            //
            // Centred only while it fits. Arrangement.Center on a scrolling
            // column pushes overflow off BOTH ends, which loses the heading too.
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        PairingPanel(configStore, tv = true)

        // Same section the phone settings has: checks on open and offers the
        // Install button right here, so the TV updates without a computer.
        Spacer(Modifier.height(20.dp))
        UpdateSection(tv = true)
    }
}

/**
 * The pairing QR + live version line, shared by the TV settings screen and the
 * kid-phone/tablet settings section — any device running the LAN server can be
 * paired to a parent phone the same way.
 */
@Composable
internal fun PairingPanel(configStore: ConfigStore, tv: Boolean = false) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var hash by remember { mutableStateOf("") }
    var edited by remember { mutableStateOf(0L) }
    var approved by remember { mutableStateOf(0) }
    var pending by remember { mutableStateOf(0) }
    val server = LanServerHolder.server
    val ip = remember { LanServer.localIp() }
    // Live: a push from the phone changes the fingerprint on screen within 2s,
    // so the parent can watch the two devices match — and the same tick is
    // what turns "waiting" into "paired" without anyone pressing anything.
    LaunchedEffect(Unit) {
        val store = PairingStore(context)
        while (true) {
            val snapshot = withContext(kotlinx.coroutines.Dispatchers.IO) {
                listOf(
                    // Keyless, the number every face shows (VersionLine says
                    // why): a TV holding the AI key showed a different one
                    // from an in-step hub.
                    ConfigJson.fingerprint(configStore.load(), includeSecrets = false),
                    configStore.updatedAt().toString(),
                    store.approvedPhones().size.toString(),
                    store.pendingRequests().size.toString()
                )
            }
            hash = snapshot[0]
            edited = snapshot[1].toLongOrNull() ?: 0L
            approved = snapshot[2].toInt()
            pending = snapshot[3].toInt()
            // A QR on screen is the parent's consent to hand out the first
            // admin slot; this tick is what holds that window open, and it
            // lapses seconds after the screen goes away.
            if (server != null && ip != null) PairingWindow.keepOpen()
            kotlinx.coroutines.delay(2_000)
        }
    }
    DisposableEffect(Unit) { onDispose { PairingWindow.close() } }

    val step = when {
        server == null || ip == null -> PairStep.NoNetwork
        approved > 0 -> PairStep.Paired
        pending > 0 -> PairStep.Asking
        else -> PairStep.Waiting
    }
    // One centred column with a real measure: a TV runs this text edge to
    // edge otherwise, and the ends fall off the panel into overscan.
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(horizontal = if (tv) 48.dp else 8.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.widthIn(max = if (tv) 640.dp else 460.dp)
        ) {
            Text(
                "Manage this ${if (tv) "TV" else "device"} from your phone",
                style = MaterialTheme.typography.titleLarge,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Scan with the parent's phone camera. Yosemite Kids on the phone then " +
                    "controls channels and screen time here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(Modifier.height(16.dp))

            // The QR on its own white card: a code printed straight onto a
            // dark screen is hard for a phone camera to lock onto.
            if (server != null && ip != null) {
                Surface(
                    color = androidx.compose.ui.graphics.Color.White,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.padding(4.dp)
                ) {
                    Box(Modifier.padding(14.dp)) {
                        // No secret in the QR: it only says where to *ask*. New
                        // phones need approval on the already-paired phone
                        // before they can administer.
                        val deviceName = java.net.URLEncoder.encode(android.os.Build.MODEL ?: "TV", "UTF-8")
                        QrImage("yosemitekids://pair?name=$deviceName&host=$ip&port=${server.port}")
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            PairStatus(step, approved)

            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(Modifier.height(10.dp))
            // The settings fingerprint is diagnostics, not the headline: it
            // reads as a quiet footer under the thing the parent came for.
            val editedText = edited.takeIf { it > 0 }?.let {
                "  ·  edited " + java.text.SimpleDateFormat("d MMM h:mm a", java.util.Locale.US)
                    .format(java.util.Date(it))
            } ?: ""
            Text(
                "Settings #$hash$editedText",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Text(
                "Updates live. " + SettingsLines.FINGERPRINT_HINT,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )

            // Which device this is and what it is running.
            //
            // Answering "is that TV on the new build?" meant adb, or reading
            // devices.json on the hub over ssh. This is the screen a parent is
            // already standing in front of with the remote in their hand, and
            // it is the one place a TV can be identified without a keyboard.
            Spacer(Modifier.height(10.dp))
            Text(
                "${android.os.Build.MODEL ?: "This device"}  ·  Yosemite Kids " +
                    io.yosemitekids.app.BuildConfig.VERSION_NAME,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}


/** Where pairing has got to, for the line under the QR. */
private enum class PairStep { NoNetwork, Waiting, Asking, Paired }

/**
 * The one line that says what is happening and what to do next — a QR with
 * nothing under it leaves a parent watching a static screen wondering whether
 * anything is working, and never says when they can leave.
 */
@Composable
private fun PairStatus(step: PairStep, approved: Int) {
    val (tint, text, detail) = when (step) {
        PairStep.NoNetwork -> Triple(
            StatusFailRed,
            "Pairing needs Wi-Fi",
            "This device isn't on the network — connect it and come back."
        )
        PairStep.Waiting -> Triple(
            MaterialTheme.colorScheme.onSurfaceVariant,
            "Waiting for a phone to scan…",
            "Open Yosemite Kids on the parent's phone, or point its camera here."
        )
        PairStep.Asking -> Triple(
            MaterialTheme.colorScheme.primary,
            "A phone is asking to pair",
            "Approve it on the phone that already manages this device."
        )
        PairStep.Paired -> Triple(
            StatusOkGreen,
            if (approved == 1) "Paired with 1 phone" else "Paired with $approved phones",
            "All set — you can go back. Settings arrive from the phone by themselves."
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        when (step) {
            PairStep.Waiting, PairStep.Asking -> CircularProgressIndicator(
                strokeWidth = 2.dp,
                color = tint,
                modifier = Modifier.size(18.dp)
            )
            PairStep.Paired -> Text("✓", color = tint, style = MaterialTheme.typography.titleMedium)
            PairStep.NoNetwork -> Text("!", color = tint, style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, color = tint)
    }
    Spacer(Modifier.height(4.dp))
    Text(
        detail,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center
    )
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AdminScreen(
    configStore: ConfigStore,
    pairingStore: PairingStore,
    /** Force a config sweep now rather than waiting for the poll. */
    onSyncNow: () -> Unit = {},
    onDone: (changed: Boolean) -> Unit,
    /** The parent confirmed "this device is a kid's" — swap to the QR screen. */
    onBecameKidDevice: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val yt = remember { YouTubeRepository() }
    // Built here rather than passed in: this screen only ever runs on a device
    // a parent has unlocked, so there is no kid-device case to guard.
    val settingsContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val syncNotices = remember { io.yosemitekids.app.data.SyncNotices(settingsContext) }

    // Bumped when the config file is replaced underneath the form (a Pull from a
    // kid device) — the whole form reloads from disk, dropping unsaved edits.
    var configEpoch by remember { mutableIntStateOf(0) }
    // Off-main read (file + JSON): opening settings shows a beat of spinner
    // instead of freezing the tap that opened them.
    val loadedConfig by produceState<Whitelist?>(initialValue = null, configEpoch) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            val c = configStore.load()
            // A degraded read means config.json exists but did not parse, so
            // "no profiles" is an artefact of the failure, not a fact about
            // the family. Minting a kid here would save that invention over
            // the unreadable file and push it to every device — turning a
            // recoverable read error into permanent data loss.
            if (c.profiles.isNotEmpty() || configStore.degraded) c
            else {
                // A kid-less config that holds rules, blocked times or a
                // screening age is a family from before kids existed, and
                // only a kid can carry those now: its setup becomes one kid
                // called "Kid", once ("what you had, now with a name";
                // FirstKid.migrate, which also says why the id is derived).
                // A new install holds none of them and invents nobody - the
                // root's "Add your first kid" card asks instead. Done here, on
                // the admin phone only, so the id is minted once and reaches
                // every device by the usual push; a TV inventing its own would
                // never agree with the phone's fingerprint.
                FirstKid.migrate(c)?.let { migrated ->
                    // base = c, so the migration is stamped as one deliberate
                    // act by this phone rather than as "everything changed".
                    val saved = configStore.save(
                        migrated, base = c,
                        who = pairingStore.myName(), by = pairingStore.by()
                    )
                    saved?.json?.let { json ->
                        io.yosemitekids.app.data.LanPushScope.scope.launch {
                            pairingStore.paired().forEach { LanClient.pushConfig(it, json) }
                        }
                    }
                    saved?.config ?: migrated
                } ?: c
            }
        }
    }
    val initial = loadedConfig ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    var entries by remember(initial) { mutableStateOf(initial.sources) }
    var limits by remember(initial) { mutableStateOf(initial.limits) }
    var blocked by remember(initial) { mutableStateOf(initial.blockedVideoIds) }
    var ai by remember(initial) { mutableStateOf(initial.ai) }
    var aiAllowed by remember(initial) { mutableStateOf(initial.aiAllowedVideoIds) }
    var profiles by remember(initial) { mutableStateOf(initial.profiles) }
    var blockedFor by remember(initial) { mutableStateOf(initial.blockedFor) }
    var allowedFor by remember(initial) { mutableStateOf(initial.allowedFor) }
    var deviceProfiles by remember(initial) { mutableStateOf(initial.deviceProfiles) }
    var devicePaused by remember(initial) { mutableStateOf(initial.devicePaused) }
    var masterToken by remember(initial) { mutableStateOf(initial.masterDeviceToken) }
    var sponsorSkip by remember(initial) { mutableStateOf(initial.sponsorSkip) }
    var autoplayNext by remember(initial) { mutableStateOf(initial.autoplayNext) }
    var suggestSimilar by remember(initial) { mutableStateOf(initial.suggestSimilar) }
    var channelLayout by remember(initial) { mutableStateOf(initial.channelLayout) }
    var channelOrder by remember(initial) { mutableStateOf(initial.channelOrder) }
    var listenPercent by remember(initial) { mutableStateOf(initial.listenPercent) }
    var qualityTv by remember(initial) { mutableStateOf(initial.qualityTv) }
    var qualityPhone by remember(initial) { mutableStateOf(initial.qualityPhone) }
    var pageSize by remember(initial) { mutableStateOf(initial.pageSize) }
    var showVideoAge by remember(initial) { mutableStateOf(initial.showVideoAge) }
    var pins by remember(initial) { mutableStateOf(initial.pins) }
    var homeRows by remember(initial) { mutableStateOf(initial.homeRows) }
    var homeZone by remember(initial) { mutableStateOf(initial.homeZone) }
    var baseline by remember(initial) { mutableStateOf(initial) }
    /** Entries added by this session's URL import — shown with a NEW tag for review. */
    var newIds by remember { mutableStateOf(setOf<String>()) }

    // Real names (keyed by url) for entries that carry no label — pasted links
    // and file imports. A raw "UU…" id tells a parent nothing when they're
    // setting time multipliers, so resolve names the way the kid's home screen
    // does: seed from its tile cache (instant, offline), then fetch the rest —
    // memoized and rate-limited upstream, so this never hammers YouTube. Shared
    // by the channel list rows and the export, which writes them as "| Name".
    //
    // The channel art the list draws rides the same two reads, keyed by url
    // too: the tile cache's pictures, and the picture the name lookup already
    // brings back. Nothing is fetched for art alone, so a labelled entry with
    // no cached tile keeps its letter rather than costing a request.
    //
    // The tile cache is read once, in an effect of its own. It used to sit in
    // the effect below, gated on an empty name map and restarted by every
    // change to the list: once a lookup had named one unlabelled entry, the
    // cache was never read again, and every labelled channel drew its letter
    // although its picture was on disk the whole time. Art is also kept under
    // the tile's id, because the cache holds one tile per channel: a second
    // spelling of the same channel (its @handle and its UC… address both on
    // the list) finds the picture by id where its url finds nothing.
    val context = androidx.compose.ui.platform.LocalContext.current
    val resolvedNames = remember { mutableStateMapOf<String, String>() }
    val resolvedArt = remember { mutableStateMapOf<String, String>() }
    // The lookups below wait for the cache: a name it already holds must
    // never cost a request, and started side by side they would all go out.
    var tilesRead by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // A prefs read, so off the main thread; only the maps land here.
        val tiles = withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { SourceCache(context).load() }.getOrDefault(emptyList())
        }
        tiles.forEach { s ->
            if (s.url !in resolvedNames) resolvedNames[s.url] = s.name
            s.avatarUrl?.let { art ->
                if (s.url !in resolvedArt) resolvedArt[s.url] = art
                if (s.id !in resolvedArt) resolvedArt[s.id] = art
            }
        }
        tilesRead = true
    }
    LaunchedEffect(entries, tilesRead) {
        if (!tilesRead) return@LaunchedEffect
        entries.filter { it.label == null && it.url !in resolvedNames }.forEach { e ->
            launch {
                runCatching { yt.source(e, background = true) }
                    .onSuccess { s ->
                        resolvedNames[e.url] = s.name
                        s.avatarUrl?.let { resolvedArt[e.url] = it }
                    }
            }
        }
    }

    var statsDevice by remember { mutableStateOf<PairedDevice?>(null) }
    var digestOpen by remember { mutableStateOf(false) }
    var activityOpen by remember { mutableStateOf(false) }
    // The review queue and the blocked list, pushed from Screening — and from
    // the digest's Screening card, which is why they live above the digest's
    // early return: a flag declared below it is a fresh `false` by the time
    // the digest has closed, and the tap would land back on the root.
    var openReview by remember { mutableStateOf(false) }
    var openBlocked by remember { mutableStateOf(false) }

    // The root-page selection lives up here, above every early return: it is
    // what a sub-page returns TO. Declared below the returns it was forgotten
    // while one was open, and Back from "Blocked videos" landed on the root —
    // and Stats, opened from a device's page, returns here too.
    var page by remember { mutableStateOf<SettingsPage?>(null) }
    // Where Back goes when a page was reached from another page rather than
    // from the root. Channels links to Listing at its foot; without this,
    // Back from Listing skipped Channels entirely. One level is all the
    // design needs — nothing links deeper than that.
    var pageFrom by remember { mutableStateOf<SettingsPage?>(null) }
    // The fleet, and the pages Devices & sync pushes: one device, a
    // co-parent, this phone, the hub, "add a device". The fleet holds the
    // last sweep's answers so the list renders from them instantly — the LAN
    // fills in behind it — and it must outlive a trip to a device's page,
    // or every return would flash "Checking…" down the whole list.
    val fleet = remember { DeviceFleet(pairingStore) }
    DisposableEffect(fleet) { onDispose { fleet.close() } }
    // The fleet is a snapshot of the paired list; a pairing completed in the
    // activity's dialog while this screen is open must show up without
    // leaving and coming back.
    LaunchedEffect(fleet) {
        io.yosemitekids.app.data.PairingEvents.changes.collect { fleet.reload() }
    }
    var openDevice by remember { mutableStateOf<String?>(null) }
    var openParent by remember { mutableStateOf<String?>(null) }
    var openThisPhone by remember { mutableStateOf(false) }
    var openHub by remember { mutableStateOf(false) }
    var openAddDevice by remember { mutableStateOf(false) }
    // An unpaired device or a removed co-parent has no page to stay on.
    LaunchedEffect(fleet.devices, fleet.adminsByDevice) {
        if (openDevice != null && fleet.devices.none { it.key == openDevice }) openDevice = null
        if (openParent != null && fleet.otherParents().none { it.token == openParent }) openParent = null
    }

    // Pushes chase each other: the newest cancels the one in flight, so a
    // retry never delivers a config the parent has since edited past.
    val pushJob = remember {
        java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job?>()
    }

    // Stats takes over the screen while open.
    statsDevice?.let { device ->
        StatsScreen(device, configStore) { statsDevice = null }
        return
    }
    if (activityOpen) {
        SyncActivityScreen(configStore) { activityOpen = false }
        return
    }
    if (digestOpen) {
        WeeklyDigestScreen(
            pairingStore, configStore,
            // The digest closes under the queue rather than stacking: Back
            // from the queue then lands on the page the digest was opened from.
            onOpenReview = { digestOpen = false; openReview = true },
            onOpenBlocked = { digestOpen = false; openBlocked = true },
            onBack = { digestOpen = false }
        )
        return
    }

    /**
     * The form as a config: what the auto-apply below and Push both deliver.
     * `baseline` is what disk holds as far as this form knows — the open-time
     * snapshot until the first save, then whatever was last written. The
     * fields are listed here one per line because guard 1 reads this body to
     * check that every field the form writes is claimed by a settings group;
     * the shaping (the rules-version bump, the removed-kid scrub) is
     * [SettingsForm.toConfig], where a JVM test can reach it.
     */
    fun buildCurrentConfig(): Whitelist {
        return SettingsForm(
            sources = entries,
            blockedVideoIds = blocked,
            limits = limits,
            ai = ai,
            aiAllowedVideoIds = aiAllowed,
            profiles = profiles,
            blockedFor = blockedFor,
            allowedFor = allowedFor,
            deviceProfiles = deviceProfiles,
            devicePaused = devicePaused,
            masterDeviceToken = masterToken,
            sponsorSkip = sponsorSkip,
            autoplayNext = autoplayNext,
            suggestSimilar = suggestSimilar,
            channelLayout = channelLayout,
            channelOrder = channelOrder,
            listenPercent = listenPercent,
            qualityTv = qualityTv,
            qualityPhone = qualityPhone,
            pageSize = pageSize,
            showVideoAge = showVideoAge,
            pins = pins,
            homeRows = homeRows,
            homeZone = homeZone
        ).toConfig(baseline)
    }

    /**
     * How every save ends: the stamped result becomes the baseline AND the
     * form's own state. Stamping carries forward whatever a co-parent's push
     * landed under the open form and keeps the disk's copy of any section
     * the editor left alone. Adopt only the baseline and the form still lacks
     * those, so the next save shows the stamper a unit in `base` and not in
     * `next` — which is exactly what a deletion looks like. A co-parent's
     * channel was tombstoned by this phone's second tap, and every tap
     * re-minted the AI unit ("changed screening", nobody touching screening).
     * One snapshot for all of it, because Push calls this from an IO thread
     * and a composition that saw half the fields adopted would auto-save a
     * torn form against the old baseline. Guard 15 keeps `baseline` assigned
     * here and nowhere else.
     */
    fun adopt(result: FormSave) {
        val f = result.form
        androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
            entries = f.sources
            blocked = f.blockedVideoIds
            limits = f.limits
            ai = f.ai
            aiAllowed = f.aiAllowedVideoIds
            profiles = f.profiles
            blockedFor = f.blockedFor
            allowedFor = f.allowedFor
            deviceProfiles = f.deviceProfiles
            devicePaused = f.devicePaused
            masterToken = f.masterDeviceToken
            sponsorSkip = f.sponsorSkip
            autoplayNext = f.autoplayNext
            suggestSimilar = f.suggestSimilar
            channelLayout = f.channelLayout
            channelOrder = f.channelOrder
            listenPercent = f.listenPercent
            qualityTv = f.qualityTv
            qualityPhone = f.qualityPhone
            pageSize = f.pageSize
            showVideoAge = f.showVideoAge
            pins = f.pins
            homeRows = f.homeRows
            homeZone = f.homeZone
            baseline = result.baseline
        }
    }

    /**
     * Apply on change. There is no Save button: every edit lands on disk and
     * on the devices by itself, the way Android settings behave. Debounced,
     * because a stepper tap is rarely alone and every push to a sleeping TV
     * costs a connect timeout. Each push cancels the one before it, so a
     * superseded config never lands on a late retry.
     */
    // Takes the bytes `save` wrote, not a Whitelist to re-serialize. A second
    // serialization is a second clock read and, worse, would ship a config
    // without the stamps the save just minted — so the merge on the receiving
    // side would have nothing to work with.
    fun pushAll(json: String) {
        pushJob.getAndSet(io.yosemitekids.app.data.LanPushScope.scope.launch {
            val devices = pairingStore.paired()
            if (devices.isEmpty()) return@launch
            // Logged per device, like the reconcile's line: "did the edit
            // reach the TV" is undiagnosable otherwise.
            suspend fun push(targets: List<PairedDevice>): List<PairedDevice> =
                targets.filterNot { d ->
                    LanClient.pushConfig(d, json).also { sent ->
                        android.util.Log.i("YosemiteKids",
                            "settings push → ${d.name}: ${if (sent) "accepted" else "unreachable"}"
                        )
                    }
                }
            var missed = push(devices)
            // A standby Chromecast rejoins Wi-Fi seconds after waking, and a
            // just-(re)installed app has no server until its next launch —
            // both miss the push by moments. Two quiet retries beat leaving
            // it to the 5-minute reconcile.
            repeat(2) {
                if (missed.isEmpty()) return@launch
                delay(20_000)
                missed = push(missed)
            }
        })?.cancel()
    }
    val current = buildCurrentConfig()
    val currentHash = ConfigJson.fingerprint(current)
    // The same form, fingerprinted as a peer that holds no API key would see
    // it. Only a hub is compared against this; everything else uses the full
    // form above, so a rotated key still moves the hash a TV is judged on.
    val currentSecretlessHash = ConfigJson.fingerprint(current, includeSecrets = false)
    val baselineHash = ConfigJson.fingerprint(baseline)
    // The bookkeeping's fingerprint, from disk. It moves when a save stamps or
    // a peer's push merges, never when the form changes, so it follows the
    // adopted baseline rather than the live edit.
    val localSyncHash by produceState("", baseline) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) { configStore.syncHash() }
    }
    LaunchedEffect(currentHash) {
        if (currentHash == baselineHash) return@LaunchedEffect
        delay(1_500)
        val result = withContext(kotlinx.coroutines.Dispatchers.IO) {
            saveForm(configStore, current, baseline, who = pairingStore.myName(), by = pairingStore.by())
        }
        adopt(result)
        result.json?.let { pushAll(it) }
    }
    // Leaving mid-debounce must not lose the last tap: flush on the way out.
    // The save lands before onDone, because closing makes MainActivity
    // re-read the file and it has to see this write.
    fun close() {
        if (currentHash == baselineHash) { onDone(true); return }
        scope.launch {
            val result = withContext(kotlinx.coroutines.Dispatchers.IO) {
                saveForm(configStore, current, baseline, who = pairingStore.myName(), by = pairingStore.by())
            }
            adopt(result)
            result.json?.let { pushAll(it) }
            onDone(true)
        }
    }
    BackHandler { close() }

    // The kid page takes over the screen while open (profile, rules, today).
    // It edits the form's profile list directly; the auto-apply above does
    // the rest, so a pause tapped there is on the TV a moment later.
    // Sub-pages pushed from Screening (openReview and openBlocked sit further
    // up, beside the digest). Declared ABOVE the early returns below:
    // everything after openKid leaves composition when a sub-page opens, so a
    // remember there is discarded and a count would flash 0 on the way back.
    var openAiConnection by remember { mutableStateOf(false) }
    // The channel list's search, tab, sort and selection, and the pages it
    // pushes (one source, the YouTube search, the directory). Up here for the
    // same reason again: a row opens a source page, and Back must land on the
    // same search with the same tab.
    val channelList = remember { ChannelListState() }
    var openSource by remember { mutableStateOf<String?>(null) }
    var openAddFromYouTube by remember { mutableStateOf(false) }
    var openSuggested by remember { mutableStateOf(false) }
    // A fresh visit starts on "All", unsearched, not selecting — the state
    // survives a push to a source page, not a trip back to the root.
    LaunchedEffect(page) { if (page != SettingsPage.Channels) channelList.reset() }
    // The visit's last "Who is this for?" answer, kept to kids who still
    // exist: removing a kid mid-visit must not leave the add sheet's chips
    // pressed for nobody. Through the door's own rule, so what the chips show
    // is what the next add lands with.
    LaunchedEffect(profiles) {
        channelList.lastAudience = SourceDoor.audience(channelList.lastAudience, profiles.map { it.id }) ?: emptySet()
    }
    // Every add on every door lands here, with exactly the ids it put on the
    // list: those are what the NEW tag marks for the rest of the visit.
    fun landed(next: List<WhitelistEntry>, added: Set<String>) {
        entries = next
        newIds = newIds + added
    }
    // The review queue's rulings, as the one value VideoRulings decides over
    // (guard 87): a tap or the per-kid dialog hands its answer there and the
    // four sets come back together, so a per-kid allow can no longer sit
    // behind a family block that wins.
    fun rulings() = io.yosemitekids.app.data.Rulings(blocked, aiAllowed, blockedFor, allowedFor)
    fun rule(r: io.yosemitekids.app.data.Rulings) {
        blocked = r.blocked
        aiAllowed = r.allowed
        blockedFor = r.blockedFor
        allowedFor = r.allowedFor
    }
    val kidIds = profiles.map { it.id }.toCollection(LinkedHashSet())
    // Whether the AI connection actually answers, for the row that leads to
    // it. Nothing on disk records this — the one real signal is the /models
    // call the form makes — so the row makes the same call, only while the
    // Screening page is the thing on screen (the form probes for itself when
    // it is open), and again on the way back so an edited key is reflected.
    val aiLink by produceState<String?>(
        null, page == SettingsPage.Screening && !openAiConnection, ai.baseUrl, ai.apiKey, ai.model
    ) {
        if (page != SettingsPage.Screening || openAiConnection) return@produceState
        val keyless = ai.baseUrl.startsWith("http://")
        value = when {
            ai.baseUrl.isBlank() -> "Tap to choose a provider"
            ai.apiKey.isBlank() && !keyless -> "Not connected · no API key yet"
            else -> {
                value = "Checking…"
                val reachable = runCatching { io.yosemitekids.app.data.AiScreener.listModels(ai) }.isSuccess
                when {
                    !reachable -> "Not connected · couldn't reach it"
                    ai.model.isBlank() -> "Connected · no model chosen"
                    else -> "Connected · ${ai.model}"
                }
            }
        }
    }
    // Held-for-review count for the row. produceState so the file read is off
    // the main thread; keyed on the rules version because a rules edit
    // invalidates every verdict taken under the old ones.
    val heldForReview by produceState(0, configEpoch, ai.rulesVersion) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                io.yosemitekids.app.data.ScreeningStore(settingsContext)
                    .flagged(ai.rulesVersion).size
            }.getOrDefault(0)
        }
    }
    // When the last export was, for the backup row's state. Off the main
    // thread for the same reason: it is a SharedPreferences read.
    val lastBackupAt by produceState(0L, configEpoch) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { io.yosemitekids.app.data.Backup.lastExportedAt(settingsContext) }
                .getOrDefault(0L)
        }
    }

    var openKid by remember { mutableStateOf<Pair<io.yosemitekids.app.data.Profile, Boolean>?>(null) }
    openKid?.let { (kid, isNew) ->
        KidPage(
            profile = profiles.firstOrNull { it.id == kid.id } ?: kid,
            isNew = isNew,
            siblings = profiles.filter { it.id != kid.id },
            pairingStore = pairingStore,
            onBack = { openKid = null },
            onChanged = { p ->
                when {
                    profiles.any { it.id == p.id } -> profiles = profiles.map { if (it.id == p.id) p else it }
                    // The first kid takes whatever rules the family still
                    // holds, or they would be stranded where limitsFor no
                    // longer reads them; the family keeps its pause.
                    profiles.isEmpty() -> {
                        val (kid, family) = FirstKid.adopt(p, limits)
                        profiles = listOf(kid)
                        limits = family
                    }
                    else -> profiles = profiles + p
                }
            },
            onRemove = {
                profiles = profiles.filter { it.id != kid.id }
                openKid = null
            }
        )
        return
    }

    // Pushed from Screening, not from the root, so they are not SettingsPages.
    // Making them pages would force the hub to serve a "Blocked videos" tab
    // (guard 3 is bidirectional) for a list only a phone can act on.
    if (openReview) {
        BackHandler { openReview = false }
        SubPage(title = "Waiting for your OK", onBack = { openReview = false }) {
            // No card around it: every video in the queue is already its own
            // card, and a card of cards drew two borders around each one.
            AiReviewSection(
                ai = ai,
                profiles = profiles,
                pairingStore = pairingStore,
                resolved = blocked + aiAllowed + blockedFor.keys + allowedFor.keys,
                rulings = rulings(),
                onAllow = { id, forKids -> rule(VideoRulings.allow(rulings(), id, forKids, kidIds)) },
                onBlock = { id, forKids -> rule(VideoRulings.block(rulings(), id, forKids, kidIds)) },
                show = ReviewHalf.QUEUE
            )
        }
        return
    }
    if (openBlocked) {
        BackHandler { openBlocked = false }
        SubPage(title = "Blocked videos", onBack = { openBlocked = false }) {
            SettingsCard {
                AiReviewSection(
                    ai = ai,
                    profiles = profiles,
                    pairingStore = pairingStore,
                    resolved = emptySet(),
                    rulings = rulings(),
                    // A family Allow lifts the parent's own block too: no
                    // special case here, VideoRulings.allow(null) does it.
                    onAllow = { id, forKids -> rule(VideoRulings.allow(rulings(), id, forKids, kidIds)) },
                    onBlock = { id, forKids -> rule(VideoRulings.block(rulings(), id, forKids, kidIds)) },
                    show = ReviewHalf.BLOCKED
                )
            }
        }
        return
    }

    // Pushed from Devices & sync. Not SettingsPages either: "This phone" on
    // a NAS is meaningless, and guard 3 would make the hub serve it.
    val openedDevice = openDevice?.let { key -> fleet.devices.firstOrNull { it.key == key } }
    if (openedDevice != null) {
        BackHandler { openDevice = null }
        SubPage(title = openedDevice.name, onBack = { openDevice = null }) {
            DevicePage(
                fleet = fleet,
                device = openedDevice,
                pairingStore = pairingStore,
                configStore = configStore,
                profiles = profiles,
                deviceProfiles = deviceProfiles,
                devicePaused = devicePaused,
                // The form's fingerprint, not the file's: between an edit and
                // its auto-save, "in sync ✓" measured against disk would be a
                // lie for a beat.
                localHash = currentHash,
                localSecretlessHash = currentSecretlessHash,
                localSyncHash = localSyncHash,
                // Push must deliver what the parent is LOOKING AT.
                saveCurrent = {
                    val result = saveForm(
                        configStore, buildCurrentConfig(), baseline,
                        who = pairingStore.myName(), by = pairingStore.by()
                    )
                    adopt(result)
                    result.json ?: ConfigJson.toJson(result.baseline)
                },
                onAssign = { token, profileId ->
                    deviceProfiles =
                        if (profileId == null) deviceProfiles - token
                        else deviceProfiles + (token to profileId)
                },
                onPauseDevice = { token, until ->
                    // Removed rather than stored as zero: absent IS resumed, so
                    // the stamper writes a tombstone and a co-parent carrying the
                    // old freeze cannot re-assert it on the next sweep.
                    devicePaused =
                        if (until == null) devicePaused - token
                        else devicePaused + (token to until)
                },
                masterToken = masterToken,
                onMakeMaster = { token -> masterToken = token },
                onOpenStats = { statsDevice = it },
                onConfigReplaced = { configEpoch++ },
                onFleetChanged = { configEpoch++ }
            )
        }
        return
    }
    val openedParent = openParent?.let { t -> fleet.otherParents().firstOrNull { it.token == t } }
    if (openedParent != null) {
        BackHandler { openParent = null }
        SubPage(title = openedParent.name, onBack = { openParent = null }) {
            ParentPage(
                fleet = fleet,
                parent = openedParent,
                masterToken = masterToken,
                onMakeMaster = { token -> masterToken = token }
            )
        }
        return
    }
    if (openThisPhone) {
        BackHandler { openThisPhone = false }
        // raw-phone.png: a quiet title over each card, and the section's
        // explanation folded behind a ? on the title rather than printed
        // above the controls.
        SubPage(title = "This phone", onBack = { openThisPhone = false }) {
            // This phone's name in the change log. Build.MODEL is no help when
            // both parents carry the same handset, and "Dad's phone" is
            // exactly what a co-parent needs to read.
            SectionTitle("Called")
            SettingsCard {
                var myName by remember { mutableStateOf(pairingStore.myName()) }
                // A plain 40dp field on the page colour, not Material's 56dp
                // outlined one: the card is already a container, and a second
                // one inside it at the same tone read as a form control that
                // had wandered in. Built from BasicTextField because the
                // height is the point and OutlinedTextField's is fixed.
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.background)
                        .border(
                            1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp)
                        )
                        .tvFocusHighlight(cornerRadius = 10.dp)
                        .padding(horizontal = 11.dp, vertical = 12.dp)
                ) {
                    // The title above the card already says "Called"; a
                    // floating label would say it twice.
                    if (myName.isEmpty()) Text(
                        "Mum's phone", fontSize = 14.sp, color = SettingsPlaceholder
                    )
                    androidx.compose.foundation.text.BasicTextField(
                        value = myName,
                        onValueChange = { myName = it; pairingStore.setMyName(it) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(
                            MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(
                    "Shown beside the changes this phone makes, so the other " +
                        "parent can tell who did what.",
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // A phone can be a kid's own device too — dedicate it and it
                // never asks who's watching.
                WatchingAsRow(
                    "This phone:", fleet.myToken, profiles, deviceProfiles,
                    onAssign = { token, profileId ->
                        deviceProfiles =
                            if (profileId == null) deviceProfiles - token
                            else deviceProfiles + (token to profileId)
                    }
                )
            }
            // This phone's standing on each device it manages: the hub's
            // kind of enrolment, who else manages each TV, and the warning
            // that this phone alone does. Read from the fleet's last sweep.
            SectionTitle("What this phone holds")
            HoldingsCard(fleet) { d -> openThisPhone = false; openDevice = d.key }
            // Search index: who's the master, and how far each channel's
            // crawl has got. Read-only — the master does the work.
            SectionTitle("Search index")
            SettingsCard { SearchIndexSection(entries, masterToken, pairingStore) }
            SectionTitle("Offline downloads", help = DOWNLOADS_HELP)
            SettingsCard { DownloadsSection() }
            SectionTitle("Videos from this phone")
            SettingsCard { LocalVideosSection(profiles) }
        }
        return
    }
    // Before "Add a device", which opens it: Back from here lands on that page.
    if (openHub) {
        BackHandler { openHub = false }
        SubPage(title = "A hub you run", onBack = { openHub = false }) {
            HubSection(pairingStore, fleet, onFleetChanged = { fleet.reload(); configEpoch++ })
        }
        return
    }
    if (openAddDevice) {
        BackHandler { openAddDevice = false }
        SubPage(title = "Add a device", onBack = { openAddDevice = false }) {
            AddDevicePage(
                fleet = fleet,
                pairingStore = pairingStore,
                onOpenHub = { openHub = true },
                onBecameKidDevice = onBecameKidDevice
            )
        }
        return
    }

    if (openAiConnection) {
        BackHandler { openAiConnection = false }
        // The form itself is unchanged; it moved off the Screening page so
        // that page reads as a summary row plus the two features, which is
        // how raw-screening.png draws it.
        SubPage(title = "AI connection", onBack = { openAiConnection = false }) {
            SettingsCard { AiConnectionSection(ai, onChanged = { ai = it }) }
        }
        return
    }

    // Pushed from Channels & playlists. A source that has since been removed
    // (a Pull replaced the config underneath) just falls through to the list.
    openSource?.let { id -> entries.firstOrNull { it.id == id } }?.let { entry ->
        SourcePage(
            entry = entry,
            name = entry.label ?: resolvedNames[entry.url] ?: entry.id,
            isNew = entry.id in newIds,
            yt = yt,
            profiles = profiles,
            onBack = { openSource = null },
            onChanged = { e -> entries = entries.map { if (it.id == e.id) e else it } },
            onRemove = {
                entries = entries.filter { it.id != entry.id }
                openSource = null
            },
            imageUrl = resolvedArt[entry.url] ?: resolvedArt[entry.id],
            config = current
        )
        return
    }
    if (openAddFromYouTube) {
        // What the search adds is "New" on the channel list, as every door's
        // add is - the tag is the session's, not the config's (landed).
        AddFromYouTubePage(
            entries = entries,
            yt = yt,
            profiles = profiles,
            list = channelList,
            onBack = { openAddFromYouTube = false },
            onChanged = ::landed
        )
        return
    }
    if (openSuggested) {
        BackHandler { openSuggested = false }
        val adder = rememberSourceAdder(entries, profiles, channelList, ::landed)
        SubPage(title = "Suggested channels", onBack = { openSuggested = false }) {
            Spacer(Modifier.height(12.dp))
            // The add sheet's answer, in view and changeable, as on the
            // YouTube search: each Add here lands with it.
            if (profiles.size >= 2) {
                Text(
                    "Who is this for?",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
                )
                AudienceChips(profiles, channelList.lastAudience) { channelList.lastAudience = it }
                Spacer(Modifier.height(12.dp))
            }
            SettingsCard {
                DirectorySection(entries) { e -> adder.add(listOf(e), channelList.lastAudience) }
            }
        }
        return
    }

    // --- Hub -------------------------------------------------------------------
    // The root is a short list; each row opens its own page (stock Android
    // settings shape). Everything below the header used to be one scroll of
    // eighteen sections, and "where is X" was the first support question.
    page?.let { p ->
        BackHandler { page = pageFrom; pageFrom = null }
        // Declared outside the Channels branch because the app bar's Add (in
        // the actions slot, above the branch) is what opens it.
        var addSheet by remember { mutableStateOf(false) }
        SubPage(
            title = p.title,
            onBack = { page = pageFrom; pageFrom = null },
            actions = if (p == SettingsPage.Channels) ({
                ChannelsActions(channelList, onAdd = { addSheet = true })
            }) else null,
            // The channel list is a lazy list of its own, which cannot sit
            // inside the page's scroll.
            scroll = p != SettingsPage.Channels
        ) {
            when (p) {
                SettingsPage.Kids -> {
                    // The app bar already carries this page name.
                    Spacer(Modifier.height(16.dp))
                    // Unpadded: the rows run edge to edge with dividers
                    // between them, and "Add a kid" is the last row of the
                    // same card (full-02-kids.png), not a button under it.
                    SettingsCard(padded = false) {
                        KidsSection(profiles, familyLimits = limits, onOpen = { kid, isNew -> openKid = kid to isNew })
                    }
                    Spacer(Modifier.height(12.dp))
                    // The family's clock, beside the kids whose rules it times:
                    // bedtimes and daily limits follow it on every screen.
                    SettingsCard {
                        HomeZoneRow(
                            zone = current.homeZone,
                            needed = current.needsHomeZone(),
                            kids = current.profiles.filter { current.needsHomeZoneFor(it.id) }.map { it.name },
                            onChanged = { homeZone = it }
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    // Where the pause is, because that is the question a
                    // parent opens this page to ask and the answer is "not
                    // here": a single kid's pause is on their page, and the
                    // family pause is on the settings home.
                    Text(
                        "A kid’s page holds their profile, screen-time rules and " +
                            "today’s extras. The pause that stops everyone is on the " +
                            "settings home.",
                        style = MaterialTheme.typography.bodySmall
                            .copy(fontSize = 12.5.sp, lineHeight = 20.5.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
                SettingsPage.Channels -> {
                    // Built to raw-channels.png: search, tabs, count and sort,
                    // one row per source. The controls each row used to carry
                    // are on the source's page; adding is behind Add.
                    var pasteOpen by remember { mutableStateOf(false) }
                    val adder = rememberSourceAdder(entries, profiles, channelList, ::landed)
                    // Back leaves select mode before it leaves the page.
                    if (channelList.selecting) BackHandler { channelList.stopSelecting() }
                    ChannelsSection(
                        entries = entries,
                        newIds = newIds,
                        resolvedNames = resolvedNames,
                        art = resolvedArt,
                        profiles = profiles,
                        state = channelList,
                        onOpen = { openSource = it.id },
                        onRemove = { ids -> entries = entries.filter { it.id !in ids } },
                        modifier = Modifier.weight(1f)
                    ) {
                        // The shelf defaults moved to their own page; this is
                        // the way there for a parent who still looks for them
                        // here - under the last row, as it always was.
                        SettingsCard(padded = false) {
                            Box(Modifier.padding(horizontal = 16.dp)) {
                                ValueRow(
                                    title = SettingsPage.Listing.title,
                                    summary = "Pinned cards, row order, page layout, dates",
                                    onClick = { pageFrom = SettingsPage.Channels; page = SettingsPage.Listing }
                                )
                            }
                        }
                    }
                    if (addSheet) AddSourceSheet(
                        profiles = profiles,
                        audience = channelList.lastAudience,
                        onAudience = { channelList.lastAudience = it },
                        onDismiss = { addSheet = false },
                        onSearch = { addSheet = false; openAddFromYouTube = true },
                        onPaste = { addSheet = false; pasteOpen = true },
                        onSuggested = { addSheet = false; openSuggested = true }
                    )
                    // The paste asked nothing itself: the sheet it came from
                    // asked first, and that answer is what it lands with.
                    if (pasteOpen) PasteLinkDialog(
                        onDismiss = { pasteOpen = false },
                        onAdd = { pasteOpen = false; adder.add(listOf(it), channelList.lastAudience) }
                    )
                }
                SettingsPage.Listing -> {
                    // The page's two groups under their manifest titles, the
                    // console's too: what a kid's home leads with, set per kid,
                    // then how every list looks, for the family. Neither repeats
                    // the app bar's name, which reads as a bug two lines down.
                    SectionTitle(SettingsSurface.section("home-screen").title)
                    // The hero first, above the four family-wide defaults, for
                    // the reason it is the hero: it is the biggest thing on the
                    // kid's home and the only control on this page that is set
                    // per kid. Its own card, because a per-kid control among
                    // four family ones inside one border reads as family-wide.
                    SettingsCard(padded = false) {
                        PinnedHeroEditor(
                            entries = entries,
                            profiles = profiles,
                            resolvedNames = resolvedNames,
                            pins = pins,
                            onPins = { pins = it }
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    // Then the rows themselves, for the same kid: which
                    // shelves their home shows and in what order. Its own
                    // card for the reason the hero has one.
                    // What a parent may add as a row: every channel, and the playlists
                    // this phone has listed (a channel page lists them for a day).
                    // The channel page saves its listing under the tile's
                    // canonical id, not the entry's, so an @handle entry's
                    // playlists are found through the tile cache by URL - the
                    // join the kid's home makes. Disk only here; the names are
                    // laid on in composition, so a name resolving later re-reads
                    // nothing.
                    val rowContext = androidx.compose.ui.platform.LocalContext.current
                    val listed by produceState<List<Pair<WhitelistEntry, List<io.yosemitekids.app.data.PlaylistRef>>>>(emptyList(), entries) {
                        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
                            val cache = io.yosemitekids.app.data.ChannelPlaylistsCache(rowContext)
                            val tiles = SourceCache(rowContext).load().associateBy { it.url }
                            entries.map { e ->
                                e to (tiles[e.url]?.id?.let { cache.load(it) } ?: cache.load(e.id)).orEmpty()
                            }
                        }
                    }
                    val rowOptions = listed.flatMap { (e, playlists) ->
                        val name = e.label ?: resolvedNames[e.url] ?: e.id
                        listOf(RowOption(HomeRowKind.channelRow(e.id), name, e.id)) +
                            playlists.map { RowOption(HomeRowKind.playlistRow(it.id), "${it.name} · $name", e.id) }
                    }
                    SettingsCard(padded = false) {
                        HomeRowsEditor(
                            profiles = profiles,
                            entries = entries,
                            homeRows = homeRows,
                            onRows = { homeRows = it },
                            rowOptions = rowOptions
                        )
                    }
                    SectionTitle(SettingsSurface.section("kid-shelves").title)
                    // One card, four blocks, each padded 12dp with a divider
                    // running the full width between them — the dividers used
                    // to sit inside the card's own padding and stop 16dp short
                    // of the border on both sides.
                    SettingsCard(padded = false) {
                        ToggleRow(
                            ctl("listing-video-age").label,
                            ctl("listing-video-age").sub,
                            checked = showVideoAge,
                            onCheckedChange = { showVideoAge = it },
                            help = "Adds “3 days ago” beside the channel name under a " +
                                "video, the way other video apps do. Videos whose date YouTube " +
                                "didn't give us show the channel alone."
                        )
                        SettingsDivider()
                        Column(
                            Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Text(
                                ctl("listing-page-size").label,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                // Chips from the manifest, not from PAGE_SIZES:
                                // the hub renders the same list from the same
                                // declaration, and its hand-written copy had
                                // been offering 12/24/48 — three sizes this app
                                // has never had.
                                ctl("listing-page-size").options.forEach { o ->
                                    val n = o.value as Int?
                                    SegmentChip(
                                        o.label,
                                        selected = pageSize == n,
                                        onClick = { pageSize = n },
                                        modifier = Modifier.weight(1f),
                                        fill = true
                                    )
                                }
                            }
                            Text(
                                "Grids stop after this many videos and offer a button for the " +
                                    "next batch, so a scroll has an end. All keeps loading as " +
                                    "the kid scrolls.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SettingsDivider()
                        Column(
                            Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Text(ctl("listing-channel-layout").label, style = MaterialTheme.typography.bodyMedium)
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                ctl("listing-channel-layout").options.forEach { o ->
                                    val value = o.value as String
                                    SegmentChip(
                                        o.label,
                                        selected = channelLayout == value,
                                        onClick = { channelLayout = value },
                                        modifier = Modifier.weight(1f),
                                        fill = true
                                    )
                                }
                            }
                            // The sentence follows the chip. A paragraph
                            // describing all of them made a parent find their
                            // own choice in it before it told them anything.
                            Text(
                                when (channelLayout) {
                                    CHANNEL_LAYOUT_POPULAR ->
                                        "Popular first orders the same videos by how often they " +
                                            "have been watched on YouTube. View counts are never shown."
                                    else -> "Newest first is the channel's own upload order."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SettingsDivider()
                        Column(
                            Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Text(ctl("listing-channel-order").label, style = MaterialTheme.typography.bodyMedium)
                            // Flow, not Row: four chips overflow a phone width and the
                            // last one collapsed to a column of single letters.
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                ctl("listing-channel-order").options.forEach { o ->
                                    val value = o.value as String
                                    SegmentChip(
                                        o.label,
                                        selected = channelOrder == value,
                                        onClick = { channelOrder = value }
                                    )
                                }
                            }
                            Text(
                                when (channelOrder) {
                                    CHANNEL_ORDER_ALPHA ->
                                        "A steady order, so the first chip is always the same one."
                                    CHANNEL_ORDER_ALPHA_DESC ->
                                        "The same alphabet from the other end, for a list that always starts with the same four."
                                    CHANNEL_ORDER_RANDOM ->
                                        "Re-mixed on every visit, so nothing stays buried."
                                    CHANNEL_ORDER_LATEST ->
                                        "Whoever uploaded most recently leads."
                                    else -> "The kid's favorites lead."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    // What the four blocks have in common, once, under the
                    // card — the three facts the per-option sentences above
                    // no longer each repeat.
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "These are the kid’s defaults. They can re-sort with the chips on a " +
                            "channel page and their choice sticks for them only. A channel’s " +
                            "own playlists always show above its videos.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SettingsPlaceholder,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
                SettingsPage.Screening -> {
                    // Discover with AI adds through the one door; it is not
                    // reached from the add sheet, so the door asks in its
                    // dialog, starting from the visit's last answer.
                    val adder = rememberSourceAdder(entries, profiles, channelList, ::landed)
                    // Rebuilt to raw-screening.png. The page used to be five
                    // headed sections stacked down a scroll; it is now the
                    // connection, the two features it powers, and the rules —
                    // which is the order a parent sets them up in.
                    SectionTitle(
                        "AI connection",
                        help = "Where Yosemite Kids talks to an AI, and which model. Set it up " +
                            "once; screening new videos and finding channels are each " +
                            "switched on separately below. Bring your own provider — a " +
                            "model running on your own network works too."
                    )
                    // One row, not the form: the provider and whether it answers
                    // is what a parent checks; the fields are for the day it is
                    // set up, and live one tap in.
                    SettingsCard(padded = false) {
                        Column(Modifier.padding(horizontal = 12.dp)) {
                            // The status line in its own tone: green when the
                            // model actually answers, amber while anything is
                            // still missing. Grey said "connected" and "no API
                            // key yet" in the same voice.
                            val link = aiLink
                            ValueRow(
                                aiProviderName(ai.baseUrl) ?: "Not set up",
                                link ?: "Checking…",
                                onClick = { openAiConnection = true },
                                summaryColor = when {
                                    link == null || link == "Checking…" -> null
                                    link.startsWith("Connected · ") && ai.model.isNotBlank() ->
                                        SettingsSuccess
                                    else -> WarningAmber
                                }
                            )
                        }
                    }

                    SectionTitle("The two features")
                    SettingsCard(padded = false) {
                        Column(Modifier.padding(horizontal = 12.dp)) {
                            AiScreeningSection(ai, profiles, onChanged = { ai = it })
                            // The browser's half of screening: what this phone
                            // may screen for the hub, when there is one and
                            // screening is on.
                            if (ai.enabled) {
                                fleet.hub?.let { hub ->
                                    SettingsDivider()
                                    HubCatalogueToggle(hub, configStore)
                                }
                            }
                            SettingsDivider()
                            // What screening has actually produced, stated on the
                            // row rather than a tap inside it. Both were buried:
                            // blocked videos at the bottom of a different page,
                            // and the queue behind a section that only appeared
                            // when screening was already on.
                            ValueRow(
                                "Waiting for your OK",
                                "Videos the AI held back until you decide",
                                value = if (heldForReview > 0) "$heldForReview held" else "None",
                                onClick = { openReview = true }
                            )
                            SettingsDivider()
                            // One line, and the count stated plainly at zero
                            // too: "None" made an empty list look like a
                            // missing feature. What blocking means is on the
                            // page the row opens.
                            ValueRow(
                                "Blocked videos",
                                value = "${blocked.size} blocked",
                                onClick = { openBlocked = true }
                            )
                            SettingsDivider()
                            AiDiscoverySection(ai, entries, yt) { e -> adder.add(listOf(e), null) }
                        }
                    }
                }
                SettingsPage.Devices -> {
                    // Rebuilt to raw-devices.png: the fleet as rows — hub and
                    // this phone among them — with the actions one tap in.
                    // The four cards about the device in hand (its name, the
                    // search index, downloads, local videos) sit behind this
                    // phone's own row; the hub's setup card behind the hub's.
                    PhoneDevicesSection(
                        fleet = fleet,
                        pairingStore = pairingStore,
                        // The form's fingerprint, not the file's: between an
                        // edit and its auto-save, "In sync" measured against
                        // disk would be a lie for a beat.
                        localHash = currentHash,
                        localSecretlessHash = currentSecretlessHash,
                        // Re-read after every save, since that is when the
                        // stamper mints it. Keyed on the saved baseline
                        // rather than the live form: the form does not
                        // carry bookkeeping and never changes it.
                        localSyncHash = localSyncHash,
                        masterToken = masterToken,
                        onSyncNow = onSyncNow,
                        onOpenDevice = { openDevice = it.key },
                        onOpenThisPhone = { openThisPhone = true },
                        onOpenParent = { openParent = it.token },
                        onOpenHub = { openHub = true },
                        onAddDevice = { openAddDevice = true }
                    )
                    // No label over it: the digest card is one more thing about
                    // the same devices, not a second subject.
                    Spacer(Modifier.height(18.dp))
                    SettingsCard(padded = false) {
                        Column(Modifier.padding(horizontal = 12.dp)) {
                            // Per-device Stats answers "what's happening
                            // today"; this answers "how did the week go"
                            // across every device.
                            ValueRow(
                                "Weekly digest",
                                "What everyone watched, and every change made",
                                onClick = { digestOpen = true }
                            )
                        }
                        SettingsDivider()
                        // Who changed what. Nothing like this existed, so
                        // "why did the TV change?" and "did my edit stick?"
                        // were simply unanswerable — a parent's only recourse
                        // was comparing two screens by eye. The newest few are
                        // on the card now rather than the latest one alone:
                        // three lines answer the question outright, where one
                        // line and a chevron only promised to.
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Recent changes",
                                    fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    "See all",
                                    fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .tvFocusHighlight(cornerRadius = 8.dp)
                                        .clickable { activityOpen = true }
                                )
                            }
                            Spacer(Modifier.height(9.dp))
                            val recent = baseline.sync.log.takeLast(3).reversed()
                            if (recent.isEmpty()) {
                                Text(
                                    "No settings changes recorded yet.",
                                    fontSize = 12.5.sp, lineHeight = 19.sp,
                                    color = SettingsTextSecondary
                                )
                            } else recent.forEachIndexed { i, c ->
                                if (i > 0) Spacer(Modifier.height(7.dp))
                                Text(
                                    buildAnnotatedString {
                                        append(
                                            listOf(c.who.trim(), c.text)
                                                .filter { it.isNotBlank() }.joinToString(" ")
                                        )
                                        // shownAt, not at: the stamp is forced
                                        // monotonic, and `at` can be a time
                                        // that never happened.
                                        changeAge(c.shownAt.takeIf { it > 0 } ?: c.at)?.let { age ->
                                            withStyle(SpanStyle(color = SettingsPlaceholder)) {
                                                append("  ·  $age")
                                            }
                                        }
                                    },
                                    fontSize = 12.5.sp, lineHeight = 19.sp,
                                    color = SettingsTextSecondary
                                )
                            }
                        }
                    }
                    // What went wrong on THIS device, from the diagnostic ring.
                    //
                    // The ring has existed since 1.0.x and nothing on a device
                    // ever read it: `Diag.entries()` had no caller, and the
                    // ring drains only to a hub. A family without a hub - the
                    // documented default - had no way to see what went wrong
                    // short of adb logcat, which is not a thing a parent has.
                    //
                    // Beside Recent changes on purpose: that card answers "did
                    // my edit stick", this one answers "and if it did not, why
                    // not". Warnings and errors only; Diag.i never enters the
                    // ring at all.
                    Spacer(Modifier.height(18.dp))
                    SettingsCard(padded = false) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp)) {
                            Text(
                                "What went wrong",
                                fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(9.dp))
                            val trouble = remember(currentHash) {
                                io.yosemitekids.app.data.Diag.troubles(
                                    io.yosemitekids.app.data.Diag.entries(), System.currentTimeMillis()
                                )
                            }
                            if (trouble.isEmpty()) {
                                Text(
                                    "Nothing has gone wrong on this device.",
                                    fontSize = 12.5.sp, lineHeight = 19.sp,
                                    color = SettingsTextSecondary
                                )
                            } else trouble.forEachIndexed { i, t ->
                                val entry = t.latest
                                if (i > 0) Spacer(Modifier.height(7.dp))
                                Text(
                                    buildAnnotatedString {
                                        append(entry.message)
                                        if (t.times > 1) {
                                            withStyle(SpanStyle(color = SettingsPlaceholder)) { append("  ·  ${t.times} times") }
                                        }
                                        changeAge(entry.at)?.let { age ->
                                            withStyle(SpanStyle(color = SettingsPlaceholder)) {
                                                append("  ·  $age")
                                            }
                                        }
                                    },
                                    fontSize = 12.5.sp, lineHeight = 19.sp,
                                    color = SettingsTextSecondary
                                )
                            }
                        }
                    }
                    // Which settings these are, and when they were last
                    // edited — under the card as a footer, where a fingerprint
                    // being read out loud belongs.
                    Spacer(Modifier.height(11.dp))
                    // The verdict leads it: whether every device holds these
                    // settings, from what the last sweep left in the fleet,
                    // judged by the same rule as the root's tile.
                    Column(Modifier.padding(horizontal = 4.dp)) {
                        VersionLine(
                            configStore, refreshKey = currentHash,
                            verdict = SettingsLines.syncVerdict(
                                fleet.devices.size,
                                fleet.anyAnswered(),
                                fleet.outOfStep(
                                    { d -> expectedHash(d, currentHash, currentSecretlessHash) }, localSyncHash
                                ).map { it.name },
                                fleet.unreached().map { it.name }
                            )
                        )
                    }
                }
                SettingsPage.Playback -> {
                    // Rebuilt to raw-playback.png. Four switches in one card
                    // under a single heading, each with a one-line summary and
                    // its paragraph behind a ?. Before, every switch printed its
                    // full explanation always, under its own SectionTitle — four
                    // headings and four paragraphs for four toggles.
                    SectionTitle("While a video plays")
                    SettingsCard(padded = false) {
                        // Full width: the rows carry their own 12dp now, so
                        // the dividers between them span the card.
                        Column(Modifier.fillMaxWidth()) {
                            ToggleRow(
                                ctl("playback-sponsor-skip").label,
                                ctl("playback-sponsor-skip").sub,
                                sponsorSkip, { sponsorSkip = it },
                                help = "Skips the parts of a video the SponsorBlock community " +
                                    "has marked: sponsor messages, merch plugs, intros/outros " +
                                    "and “like and subscribe” reminders. Marked parts show in " +
                                    "green on the TV's playback bar. Lookups send only an " +
                                    "anonymous fingerprint of the video, never what is being watched."
                            )
                            SettingsDivider()
                            // Padded here rather than in the row: it is shared
                            // with the screen-time page, where the card still
                            // supplies the inset.
                            Box(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                ListenRateRow(listenPercent) { listenPercent = it }
                            }
                            SettingsDivider()
                            ToggleRow(
                                ctl("playback-autoplay").label,
                                ctl("playback-autoplay").sub,
                                autoplayNext, { autoplayNext = it },
                                help = "When a video the kid picked ends, the next unwatched one " +
                                    "from the same channel lines up behind a short countdown " +
                                    "(Play now / Not now). Screen-time rules still apply. Off: " +
                                    "every video ends on the shelf."
                            )
                            SettingsDivider()
                            ToggleRow(
                                ctl("playback-suggest").label,
                                ctl("playback-suggest").sub,
                                suggestSimilar, { suggestSimilar = it },
                                help = "A home row of older videos from the channels you have " +
                                    "already added, matched to what this kid actually watched. " +
                                    "Nothing new is fetched and nothing leaves the device. Off: " +
                                    "the home screen stays newest-first."
                            )
                        }
                    }

                    SectionTitle("Picture quality")
                    // Three blocks, each 12dp-padded, with the dividers
                    // running the full width of the card between them.
                    SettingsCard(padded = false) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                "Auto follows the connection and the device, with no cap. Pick a " +
                                    "number to set a ceiling instead. Either way a kid can change it " +
                                    "for the video they are watching, from the player.",
                                style = MaterialTheme.typography.bodySmall
                                    .copy(fontSize = 12.5.sp, lineHeight = 20.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SettingsDivider()
                        Column(Modifier.padding(12.dp)) {
                            Text(ctl("quality-tv").label, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(11.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                ctl("quality-tv").options.forEach { o ->
                                    val h = o.value as Int?
                                    SegmentChip(
                                        o.label,
                                        selected = qualityTv == h,
                                        onClick = { qualityTv = h }
                                    )
                                }
                            }
                        }
                        SettingsDivider()
                        Column(Modifier.padding(12.dp)) {
                            Text(ctl("quality-phone").label, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.height(11.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                ctl("quality-phone").options.forEach { o ->
                                    val h = o.value as Int?
                                    SegmentChip(
                                        o.label,
                                        selected = qualityPhone == h,
                                        onClick = { qualityPhone = h }
                                    )
                                }
                            }
                        }
                    }
                }
                SettingsPage.Backup -> {
                    // Rebuilt to raw-backup.png: the version card, then the
                    // hub's card — its setup used to live only behind the
                    // hub's row on Devices & sync — then the channel list's
                    // ways in and out, then the full backup, as rows.
                    // An imported file adds through the one door, and with two
                    // or more kids the door asks once for the whole file.
                    val adder = rememberSourceAdder(entries, profiles, channelList, ::landed)
                    SectionTitle("App")
                    SettingsCard { UpdateSection(onUpdateFound = {}) }
                    SectionTitle("Hub", aside = "Docker on your network")
                    // The one hub form, shared with the hub's device page.
                    // Removable here, since this is the page a parent comes
                    // to for the hub as a thing, not as one device among many.
                    HubSection(
                        pairingStore, fleet,
                        onFleetChanged = { fleet.reload(); configEpoch++ },
                        removable = true
                    )
                    if (fleet.hub != null) Text(
                        "The hub still appears as a device under Devices & sync, " +
                            "with its version and sync state.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 10.dp)
                    )
                    ExportSection(
                        current = {
                            // Fill resolved names in as labels so the receiving
                            // parent sees "url | Name" lines, not bare urls.
                            Whitelist(
                                entries.map { e ->
                                    if (e.label == null) e.copy(label = resolvedNames[e.url]) else e
                                },
                                blocked, limits
                            )
                        },
                        onImport = { parsed, done ->
                            // Links only — screen-time rules are UI-managed, never file-driven.
                            adder.add(parsed.sources, null, done)
                        },
                        onConfigReplaced = { configEpoch++ }
                    )
                }
            }
        }
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {
        // The same 52dp bar every page under this one wears, so the root does
        // not announce itself in a different voice from its own children.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 6.dp)
        ) {
            Text(
                "Parent settings",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
            )
            TextButton(modifier = Modifier.tvFocusHighlight(), onClick = ::close) { Text("Done") }
        }
        SettingsDivider()
        // The page inset, applied once here rather than on the scroll, so the
        // bar and its rule run full width above it. Kept at this indent
        // deliberately: it wraps everything below and re-indenting the screen
        // would hide the actual change in a diff of whitespace.
        Column(Modifier.padding(horizontal = 14.dp)) {
        Spacer(Modifier.height(14.dp))
        // "Your change lost." Found here rather than raised: a background
        // sweep does not get to interrupt a parent, and this is the first
        // place they look after one. One banner per unit, dismissible, and
        // never shown on a kid device — SyncNotices is only constructed for a
        // parent.
        val notices = remember(configEpoch) { syncNotices?.all().orEmpty() }
        var dismissed by remember { mutableStateOf(emptySet<String>()) }
        notices.filterNot { it.unit in dismissed }.forEach { n ->
            SettingsCard {
                Text(n.text)
                changeAge(n.at)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    n.restore?.let { mine ->
                        CompactButton(onClick = {
                            // Sets the FORM, not the file. Putting it back is
                            // itself a deliberate edit, so it wants a fresh
                            // stamp — and writing under the open form would
                            // just be overwritten by the next autosave.
                            runCatching {
                                ConfigJson.fromJson(
                                    org.json.JSONObject()
                                        .put("entries", org.json.JSONArray())
                                        .put("blocked", org.json.JSONArray())
                                        .put("limits", org.json.JSONObject(mine))
                                        .toString()
                                ).limits
                            }.onSuccess { limits = it }
                            syncNotices?.dismiss(n.unit)
                            dismissed = dismissed + n.unit
                        }) { Text("Put mine back") }
                    }
                    CompactButton(onClick = {
                        syncNotices?.dismiss(n.unit)
                        dismissed = dismissed + n.unit
                    }) { Text("OK") }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        // The daily errand, at the root.
        //
        // Granting ten minutes or pausing a kid meant opening their page and
        // finding two controls among sixteen — every day, for the two things a
        // parent does most. The card carries the same state the kid's page
        // shows and the same two actions, so the detail page is for the rules
        // rather than for the routine.
        //
        // A family with no kid yet is asked for one here, where the parent
        // lands, rather than handed an invented "Kid". Not on a degraded read:
        // "no kids" there is the failure, not the family.
        if (profiles.isEmpty() && !configStore.degraded) {
            FirstKidCard(onAdd = { kid ->
                val (first, family) = FirstKid.adopt(kid, limits)
                profiles = listOf(first)
                limits = family
            })
            Spacer(Modifier.height(10.dp))
        }
        profiles.forEach { kid ->
            KidErrandCard(
                kid = kid,
                // The family pause counts too: a kid shown as watching while
                // "pause everyone" is on would be a lie, and the card's whole
                // job is being the honest at-a-glance state.
                familyPausedUntil = limits.pausedUntilMillis,
                onOpen = { openKid = kid to false },
                onPauseChanged = { until ->
                    profiles = profiles.map {
                        if (it.id == kid.id) {
                            it.copy(limits = it.limits.copy(pausedUntilMillis = until))
                        } else it
                    }
                }
            )
            Spacer(Modifier.height(10.dp))
        }

        // "Waiting for your OK": the held-back queue, surfaced at the root.
        // Conditional on being non-empty — an always-on banner reading "0 held"
        // is exactly the kind of noise this redesign removes elsewhere.
        if (ai.enabled && heldForReview > 0) {
            ReviewBanner(heldForReview) { openReview = true }
            Spacer(Modifier.height(10.dp))
        }

        // Two status tiles: warnings that were two levels deep. Devices reads
        // what the last sweep left in the fleet holder — never a network call,
        // the root has to open instantly.
        val pairedNow = fleet.devices.size
        val inSyncNow = fleet.inSyncCount(
            { d -> expectedHash(d, currentHash, currentSecretlessHash) }, localSyncHash
        )
        // A fleet that has not answered yet is not "0 of 2 in sync" — that
        // read as two broken devices every time Settings opened. Start the
        // same check Devices & sync runs on open (LAN calls off-main; the
        // root still renders instantly from whatever the holder has) and say
        // "Checking…" until something has answered.
        LaunchedEffect(fleet.devices) { if (!fleet.anyAnswered()) fleet.checkAll() }
        val answeredNow = fleet.anyAnswered()
        val behindNow = fleet.behindCount()
        val offlineNow = fleet.devices.count { fleet.syncStates[it.key] is DeviceSync.Offline }
        // The two states that wait on a parent's hand, ahead of the sync
        // count: no amount of waiting fixes either.
        val revokedNow = fleet.revokedCount()
        val askingNow = fleet.askingCount()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RootStatusTile(
                "Devices",
                when {
                    pairedNow == 0 -> "Nothing paired"
                    !answeredNow -> "Checking…"
                    revokedNow > 0 -> needsPairingText(revokedNow)
                    askingNow > 0 -> "$askingNow asking to manage"
                    inSyncNow < pairedNow -> "$inSyncNow of $pairedNow in sync"
                    behindNow > 0 -> "$behindNow behind on updates"
                    else -> "$inSyncNow of $pairedNow in sync"
                },
                // Green only when the whole fleet is actually in sync. Amber
                // is the design's tone for "not all of them", and a state
                // nothing has answered for yet is neither.
                tone = when {
                    pairedNow == 0 || !answeredNow -> MaterialTheme.colorScheme.onSurface
                    revokedNow > 0 || askingNow > 0 || inSyncNow < pairedNow || behindNow > 0 -> WarningAmber
                    else -> SettingsSuccess
                },
                modifier = Modifier.weight(1f)
            ) { page = SettingsPage.Devices }
            RootStatusTile(
                "AI screening",
                SettingsLines.screeningTile(ai.enabled),
                tone = if (ai.enabled) SettingsSuccess else SettingsTextSecondary,
                modifier = Modifier.weight(1f)
            ) { page = SettingsPage.Screening }
        }
        // Every row's second line is live state, not a list of what is inside.
        // "Autoplay, quality, listening" told a parent what the page contains;
        // "Autoplay on · up to 1080p" tells them what it currently says, which
        // is the question they opened settings to answer.
        SectionTitle("Kids & content")
        SettingsCard(padded = false) {
            val kidsLine = profiles.joinToString(", ") { it.name }
                .ifEmpty { "No kids yet" }
                .let { if (profiles.isEmpty()) it else "$it · profiles, rules, bonus time" }
            HubRow(YosemiteIcons.People, SettingsPage.Kids.title, kidsLine) { page = SettingsPage.Kids }
            SettingsDivider()
            HubRow(
                YosemiteIcons.Channels, SettingsPage.Channels.title,
                // The new clause only when there is something new — a "0 with
                // new videos" is noise on every visit for the sake of the rare one.
                SettingsLines.channels(entries.size, newIds.size)
            ) { page = SettingsPage.Channels }
            SettingsDivider()
            HubRow(
                YosemiteIcons.Shield, SettingsPage.Screening.title,
                // Never On or Off: the tile above says that. The row says what
                // waits for a parent and what they blocked themselves — the
                // queue at 0 too, since the banner is what stays conditional.
                SettingsLines.screening(ai.enabled, heldForReview, blocked.size)
            ) { page = SettingsPage.Screening }
        }

        SectionTitle("App & devices")
        SettingsCard(padded = false) {
            HubRow(
                YosemiteIcons.PlayArrow, SettingsPage.Playback.title,
                // Both ceilings when they differ, one when they agree: it
                // named the phones' alone, and the console the TVs' alone.
                SettingsLines.playback(autoplayNext, qualityTv, qualityPhone)
            ) { page = SettingsPage.Playback }
            SettingsDivider()
            HubRow(
                // Its own row rather than a clause on Channels. These four are
                // about how videos are shown, not which sources are allowed,
                // and a parent hunting "show release dates" was reading a
                // subtitle rather than seeing a destination.
                YosemiteIcons.Playlist, SettingsPage.Listing.title,
                // The hero leads when there is one: it is the only thing on
                // that page a parent set deliberately rather than left at a
                // default. The layout and order words are the chips' own.
                SettingsLines.listing(pins.size, showVideoAge, channelLayout, channelOrder)
            ) { page = SettingsPage.Listing }
            SettingsDivider()
            HubRow(
                // "Pairing" first, because that is what a parent setting up
                // for the first time is hunting for, and nothing else on this
                // screen hints at where it lives.
                YosemiteIcons.Devices, SettingsPage.Devices.title,
                // The offline clause comes from the sweep the tile above
                // already started, never from a call made for this row: the
                // settings screen must not block on the network to open, so
                // until something has answered the row states the count alone.
                devicesRowLine(pairedNow, answeredNow, offlineNow, revokedNow, askingNow)
            ) { page = SettingsPage.Devices }
            SettingsDivider()
            HubRow(
                YosemiteIcons.Save, SettingsPage.Backup.title,
                // The version and the one fact about backup a parent wants
                // from the row: whether there has ever been one. The amber
                // "Never backed up" tone stays on the page itself.
                "${io.yosemitekids.app.BuildConfig.VERSION_NAME} · " + if (lastBackupAt > 0L) {
                    "backed up " + java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault())
                        .format(java.util.Date(lastBackupAt))
                } else "never backed up"
            ) { page = SettingsPage.Backup }
        }

        // One switch, not a sentence and a button: the state and the way to
        // change it are the same control, and the paragraph that explained
        // where the *other* pauses live folds behind the ? like every other
        // explanation on these pages. The same row and the same two-length
        // question as a kid's page, in the same words (SettingsLines); it had
        // a dialog and a sentence of its own.
        SectionTitle("Everyone at once", help = SettingsLines.FAMILY_PAUSE_HELP)
        SettingsCard(padded = false) {
            PauseTodayRow(limits.pausedUntilMillis, SettingsLines.PauseFor.Everyone) {
                limits = limits.copy(pausedUntilMillis = it)
            }
        }

        // The build and the "changes apply as you make them" line, as a footer.
        // Both were the second and third things on the screen, above the kid a
        // parent came to act on — diagnostics and reassurance, in the slot the
        // errand should have had.
        Spacer(Modifier.height(20.dp))
        Text(
            "Yosemite Kids ${io.yosemitekids.app.BuildConfig.VERSION_NAME} " +
                "(${io.yosemitekids.app.BuildConfig.VERSION_CODE})  ·  changes apply as you " +
                "make them and reach the kids' devices on their own.",
            fontSize = 12.sp,
            lineHeight = 18.sp,
            // The faintest tone on the screen: a footer is for the moment
            // someone is reading a bug report back to you.
            color = SettingsPlaceholder,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Spacer(Modifier.height(26.dp))
        }
    }
}

/**
 * The pages behind the settings root.
 *
 * Not "HubPage": three unrelated things in this repo were called hub — the
 * Docker service, its web GUI's own HubPage, and this. Naming the settings
 * nav after the settings screen removes the collision that made "the hub page"
 * ambiguous in every conversation about it.
 *
 * Each page's name is the manifest's [Page.title], which the console's nav
 * reads too (HubWeb.pages): one spelling for both faces, where there were
 * seven of the listing page's alone.
 */
private enum class SettingsPage(private val page: Page) {
    Kids(Page.KIDS),
    Channels(Page.CHANNELS),
    Screening(Page.SCREENING),
    Playback(Page.PLAYBACK),
    Listing(Page.LISTING),
    Devices(Page.DEVICES),
    Backup(Page.BACKUP);

    val title: String get() = page.title
}

/**
 * One page of the hub: an app bar, then the content in a scroll.
 *
 * The bar is pinned rather than scrolled with the content — it carries the
 * page's name and its only way back, and a long page that scrolls both away
 * leaves a parent with neither. Back is the chevron alone, so its
 * contentDescription is the only label TalkBack has to read.
 *
 * [actions] sit at the title's right edge, the way an app bar carries them —
 * "Select" and "+" on Channels & playlists (full-04-channels.png). Most pages
 * have none.
 */
@Composable
internal fun SubPage(
    title: String,
    onBack: () -> Unit,
    actions: (@Composable RowScope.() -> Unit)? = null,
    /**
     * False for a page whose body is a lazy list of its own (the channel
     * list): it takes the room under the bar and scrolls itself, and brings
     * its own bottom space, since a lazy list cannot nest inside a scroll.
     */
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 6.dp)
        ) {
            // A Box, not an IconButton: the design's target is 44dp with an
            // 8dp radius, and IconButton's state layer is a fixed 48dp circle.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onBack)
                    .tvFocusHighlight(cornerRadius = 8.dp)
            ) {
                Icon(
                    YosemiteIcons.ChevronLeft,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
            )
            if (actions != null) actions()
        }
        SettingsDivider()
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 14.dp)
        ) {
            content()
            if (scroll) Spacer(Modifier.height(26.dp))
        }
    }
}

/**
 * A root row: icon, title, one-line summary, chevron.
 *
 * Drawn icons, not emoji. Six emoji in a column rendered at six different
 * optical weights and colours — the one part of the app a parent lands on
 * first looked like a sticker sheet. Emoji stay where they are content: the
 * kid's avatar.
 */
@Composable
private fun HubRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    summary: String,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusHighlight()
            .clickable(onClick = onClick)
            .heightIn(min = 60.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Icon(
            icon,
            contentDescription = null,
            // Neutral, not teal: on this screen teal means "you can press this
            // text", and eight teal icons made the nav read as eight buttons.
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, lineHeight = 20.sp)
            Spacer(Modifier.height(1.dp))
            Text(
                summary,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
        }
        Icon(
            YosemiteIcons.ChevronRight,
            contentDescription = null,
            tint = SettingsPlaceholder,
            modifier = Modifier.size(18.dp)
        )
    }
}

/**
 * The rounded, bordered group every related set of controls sits in, so a
 * parent can tell at a glance which rows belong together. Children are
 * spaced apart; [SettingsDivider] separates rows that need a firmer line.
 */
@Composable
internal fun SettingsCard(padded: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    OutlinedCard(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = androidx.compose.foundation.BorderStroke(
            1.dp, MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            // Unpadded: the rows bring their own padding and sit flush against
            // the border, so a divider between two of them spans the card
            // rather than stopping short of it on both sides.
            modifier = if (padded) Modifier.padding(12.dp) else Modifier,
            verticalArrangement = Arrangement.spacedBy(if (padded) 8.dp else 0.dp),
            content = content
        )
    }
}

@Composable
internal fun SettingsDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/**
 * The settings pages' chip: hollow with a strong border, and the accent as a
 * 16% tint when it is the one chosen. Material's filled `secondaryContainer`
 * selection read as a button among options rather than as a picked one, and
 * a row of unselected chips with no border read as plain text.
 *
 * [fill] stretches the label so a row of `Modifier.weight(1f)` chips reads as
 * one segmented control; without it a chip keeps its natural width and a
 * [FlowRow] can wrap it.
 */
@Composable
internal fun SegmentChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fill: Boolean = false
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        label = {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                modifier = if (fill) Modifier.fillMaxWidth() else Modifier,
                textAlign = if (fill) androidx.compose.ui.text.style.TextAlign.Center else null
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            labelColor = SettingsTextSecondary,
            selectedContainerColor = SettingsAccentTint,
            selectedLabelColor = MaterialTheme.colorScheme.primary
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = SettingsStrongBorder,
            selectedBorderColor = MaterialTheme.colorScheme.primary,
            borderWidth = 1.dp,
            selectedBorderWidth = 1.dp
        ),
        modifier = modifier.tvFocusHighlight(cornerRadius = 8.dp)
    )
}

/**
 * One kid, at the top of settings: who they are, how much of today is left, and
 * the two buttons a parent actually presses.
 *
 * Granting minutes and pausing were on the kid's detail page among sixteen other
 * controls — the two most frequent actions in the app, filed with rules set once
 * a year. This is the errand, lifted to where it happens; the detail page keeps
 * the rules.
 *
 * Every number here comes from [SessionGuard]: budget
 * ([io.yosemitekids.app.data.Budget.dayMs]: the daily limit or sessions ×
 * length, whichever is smaller, plus the day's bonus), watched, and remaining
 * as their difference. The card once derived "used" as total − remaining
 * with a total that ignored bonus minutes, and read "110 min left today" over
 * "0 of 90 min used" the moment a parent granted twenty — the verifier caught
 * it on the emulator.
 *
 * Both pauses apply: the family's "everyone at once" and this kid's own, later
 * wins. A card that said "watching" during a family pause would be worse than no
 * card, and a Resume that only lifted half of it would be worse than that.
 *
 * The whole card opens the kid's page, the way a list row does; the chevron
 * says so and the two buttons keep their own taps. "Turn off watching" asks
 * how long, as every other pause does: it used to pause straight to midnight
 * and then say "Paused until midnight" even for a pause with no end.
 */
@Composable
private fun KidErrandCard(
    kid: io.yosemitekids.app.data.Profile,
    familyPausedUntil: Long?,
    onOpen: () -> Unit,
    onPauseChanged: (Long?) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val now = System.currentTimeMillis()
    val pausedUntil = maxOf(kid.limits.pausedUntilMillis ?: 0L, familyPausedUntil ?: 0L)
    val paused = pausedUntil > now
    // Only this kid's own pause is the card's to lift; the family one is
    // released on the root's own switch.
    val ownPauseOnly = (familyPausedUntil ?: 0L) <= now
    var asking by remember { mutableStateOf(false) }
    if (asking) {
        PauseChoiceDialog(SettingsLines.PauseFor.Kid(kid.name), onDismiss = { asking = false }) { until ->
            asking = false
            onPauseChanged(until)
        }
    }

    val guard = remember(kid.id) {
        io.yosemitekids.app.data.SessionGuard(
            context.applicationContext,
            io.yosemitekids.app.data.ProfileNamespace(context).suffixFor(kid.id)
        )
    }
    // One read, off the main thread, keyed on the pause too: a grant or a
    // resume must redraw the bar now, not on the next visit.
    //
    // It was three `remember` blocks calling three guard methods, and every
    // one of them can WRITE — `dailyBudgetMin` applies pending grants and the
    // others roll the day over — so this card did up to three SharedPreferences
    // writes from a composable body, on the main thread, which the house rules
    // forbid in as many words. And the fourth line derived `remaining` by
    // subtracting two already-truncated minutes without the pause check every
    // enforcing path applies, so a paused child could be offered twenty
    // minutes here and refused everywhere else.
    val today by produceState<io.yosemitekids.app.data.SessionGuard.Snapshot?>(
        null, kid.id, kid.limits, familyPausedUntil
    ) {
        // Read under the rules this card was handed, both pauses folded in as
        // Whitelist.limitsFor folds them: the store's mirror is rewritten only
        // after the save lands, and a card that read it straight after "Turn
        // off watching" said "Paused until midnight" over "14 min left today".
        val rules = kid.limits.let { l ->
            val latest = maxOf(l.pausedUntilMillis ?: 0L, familyPausedUntil ?: 0L)
            if (latest <= 0L) l else l.copy(pausedUntilMillis = latest)
        }
        value = withContext(Dispatchers.IO) { runCatching { guard.snapshot(rules) }.getOrNull() }
    }
    val budget = today?.budgetTodayMin
    val watched = today?.watchedTodayMin ?: 0
    val remaining = today?.remainingTodayMin
    val bonus = today?.bonusTodayMin ?: 0
    // One tone for the label and the bar: they state the same fact, and two
    // thresholds drifting apart would say two different things about it.
    val leftTone = when {
        budget == null -> MaterialTheme.colorScheme.onSurfaceVariant
        remaining == 0 -> MaterialTheme.colorScheme.error
        remaining != null && remaining <= 15 -> WarningAmber
        else -> SettingsSuccess
    }

    // The kid card is the one elevated card in the design — a step lighter
    // than the page's other cards, with a stronger border — because it is the
    // errand, not another destination.
    OutlinedCard(
        onClick = onOpen,
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, SettingsStrongBorder),
        // What TalkBack says the card does. The action is the real one as well,
        // so whichever click semantics win the merge, the card still opens.
        modifier = Modifier.fillMaxWidth().semantics {
            onClick(label = "Open ${kid.name}'s page") { onOpen(); true }
        }
    ) {
      // No arrangement spacing: every gap in this card is an explicit spacer,
      // so the design's 7 / 7 / 9 rhythm is readable here rather than added to
      // an invisible 8 somewhere else.
      Column(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(start = 12.dp, top = 12.dp, end = 12.dp, bottom = 10.dp)
        ) {
            ProfileAvatar(kid, size = 40)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    kid.name,
                    fontSize = 15.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(2.dp))
                // Who they are, not how much is left: the budget states itself
                // one line down, in the design's own wording, and printing it
                // twice made the card read as two contradicting readouts.
                val pauseLine = SettingsLines.pauseState(pausedUntil, now)
                val (line, tone) = when {
                    pauseLine != null -> pauseLine to MaterialTheme.colorScheme.error
                    else -> (kid.age?.let { "Age $it" } ?: "Screen time on") to
                        MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(line, fontSize = 12.5.sp, lineHeight = 18.sp, color = tone)
            }
            Icon(
                YosemiteIcons.ChevronRight, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }

        Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
            // The design's one line: how today stands on the left in its tone,
            // what has been used on the right in grey. Always drawn — a kid
            // with no cap has a state too, and hiding the row made "is screen
            // time even on?" unanswerable from the card.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        budget == null -> "No daily limit set"
                        remaining == 0 -> "Time is up for today"
                        else -> "$remaining min left today"
                    },
                    fontSize = 13.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium,
                    color = leftTone,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    if (budget != null) "$watched of $budget min used"
                    else "$watched min watched today",
                    fontSize = 12.sp, lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(7.dp))
            LinearProgressIndicator(
                // How much of the day has been SPENT, which is what the "42 of
                // 60 used" beside it says. It filled the remainder before, so
                // the bar emptied as the day was used up — backwards from
                // every other progress bar a parent has ever seen.
                progress = {
                    if (budget == null || budget == 0) 1f
                    else (watched.toFloat() / budget).coerceIn(0f, 1f)
                },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                color = leftTone,
                trackColor = MaterialTheme.colorScheme.background,
                drawStopIndicator = {}
            )
            if (bonus > 0) {
                Spacer(Modifier.height(7.dp))
                Text(
                    "+$bonus min bonus granted today",
                    fontSize = 12.sp, lineHeight = 17.sp, color = SettingsSuccess
                )
            }

            Spacer(Modifier.height(9.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Full width, split evenly, as designed: on a phone two compact chips
                // left a stretch of empty card where the primary action should be.
                Button(
                    onClick = onOpen,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.weight(1f).height(32.dp).tvFocusHighlight()
                ) {
                    Text(
                        "Add time",
                        fontSize = 13.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.width(7.dp))
                OutlinedButton(
                    // Resume lifts it; otherwise ask how long, as the kid's page
                    // and the family switch do.
                    onClick = { if (paused) onPauseChanged(null) else asking = true },
                    enabled = !paused || ownPauseOnly,
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, SettingsStrongBorder),
                    // Teal only when the label reads "Resume": the accent is
                    // for the action a parent is being offered, and a teal
                    // "Turn off watching" beside a teal "Add time" read as two
                    // primaries.
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        contentColor = if (paused) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface
                    ),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.weight(1f).height(32.dp).tvFocusHighlight()
                ) {
                    Text(
                        if (paused) SettingsLines.RESUME else SettingsLines.PAUSE_ACTION,
                        fontSize = 13.sp, lineHeight = 13.sp, fontWeight = FontWeight.Medium
                    )
                }
            }
            if (paused && !ownPauseOnly) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Everyone is paused — resume from the switch at the bottom.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
      }
    }
}

/** The amber "needs you" card at the root, pushing to the review queue. */
@Composable
private fun ReviewBanner(count: Int, onOpen: () -> Unit) {
    Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
        color = WarningAmberSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, WarningAmberBorder),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).tvFocusHighlight()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.heightIn(min = 60.dp)
                .padding(horizontal = 12.dp, vertical = 11.dp)
        ) {
            // The count is the loudest thing here, so it is the filled chip
            // and the title is not: amber on amber-on-amber read as three
            // warnings stacked.
            Surface(shape = RoundedCornerShape(6.dp), color = WarningAmber) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.heightIn(min = 24.dp).widthIn(min = 30.dp)
                        .padding(horizontal = 8.dp)
                ) {
                    Text(
                        count.toString(),
                        fontSize = 12.5.sp, lineHeight = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = WarningAmberOn
                    )
                }
            }
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Waiting for your OK",
                    fontSize = 14.sp, lineHeight = 19.sp, color = WarningAmber
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "Videos the AI held back until you decide",
                    fontSize = 12.sp, lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                YosemiteIcons.ChevronRight, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/**
 * One of the two root status tiles: a label over a state, in the state's own
 * tone — green when everything is in sync or on, amber when it is not, dim
 * when a feature is off. The tone is the tile's whole job: a parent reads the
 * colour before the words, and a white "4 of 5 in sync" said nothing.
 */
@Composable
private fun RootStatusTile(
    label: String,
    state: String,
    tone: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    OutlinedCard(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = androidx.compose.foundation.BorderStroke(
            1.dp, MaterialTheme.colorScheme.outline
        ),
        modifier = modifier.clickable(onClick = onClick).tvFocusHighlight()
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp)) {
            Text(
                label,
                fontSize = 12.sp, lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                state,
                fontSize = 13.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium,
                color = tone
            )
        }
    }
}

/**
 * A quiet grey label over a card. With [help], a **?** sits at the label's
 * right edge (raw-screening.png, "AI connection") and the explanation unfolds
 * under the label — the same fold [ToggleRow] uses, so one gesture explains
 * everything on these pages.
 */
@Composable
internal fun SectionTitle(
    text: String,
    help: String? = null,
    /** A quieter note at the label's right edge — "Docker on your network" beside "Hub". */
    aside: String? = null
) {
    var helpOpen by remember { mutableStateOf(false) }
    Spacer(Modifier.height(20.dp))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge
                .copy(fontSize = 12.5.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).padding(start = 4.dp)
        )
        if (aside != null) Text(
            aside,
            style = MaterialTheme.typography.labelSmall,
            // Not `outline`, which is now a border tone: an aside at #2E2B36
            // would be unreadable on the page.
            color = SettingsPlaceholder,
            modifier = Modifier.padding(end = 4.dp)
        )
        // The 4dp inset lines the ring's right edge up with the label's.
        if (help != null) HelpDot(
            open = helpOpen,
            onToggle = { helpOpen = !helpOpen },
            modifier = Modifier.padding(end = 4.dp)
        )
    }
    if (help != null && helpOpen) {
        Spacer(Modifier.height(6.dp))
        Text(
            help,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp)
        )
    }
    Spacer(Modifier.height(8.dp))
}

/**
 * Read-only crawl status for the search index: which device is the master and
 * how complete each whitelisted source's catalog is on this device. The master
 * crawls; every device (this one included, via LAN push) shows what it holds.
 */
@Composable
private fun SearchIndexSection(
    entries: List<io.yosemitekids.app.data.WhitelistEntry>,
    masterToken: String?,
    pairingStore: io.yosemitekids.app.data.PairingStore
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val myToken = remember { pairingStore.deviceToken() }
    // Live: the shared flow ticks on every manifest write, so counts climb
    // while the parent watches instead of freezing at whatever they were when
    // the screen opened. Construction is deliberately I/O-free, so seed the
    // flow from disk here, off-main.
    val index = remember { io.yosemitekids.app.data.ChannelIndex(context) }
    LaunchedEffect(Unit) {
        withContext(kotlinx.coroutines.Dispatchers.IO) { index.refresh() }
    }
    val states by io.yosemitekids.app.data.ChannelIndex.sharedStates.collectAsState()
    val scope = rememberCoroutineScope()
    // The index is keyed by the CANONICAL source id (a @handle resolves to its
    // UC… id during the feed fetch), while entries keep their raw whitelist id.
    // SourceCache maps url → resolved Source, bridging the two — without it a
    // handle entry shows "not started" while its videos sit under the UC key.
    val canonicalByUrl by produceState<Map<String, String>>(emptyMap()) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            io.yosemitekids.app.data.SourceCache(context).load().associate { it.url to it.id }
        }
    }
    fun stateFor(e: io.yosemitekids.app.data.WhitelistEntry) =
        states[canonicalByUrl[e.url]] ?: states[e.id]
    val isMaster = masterToken != null && masterToken == myToken.value
    // A hub's token starts with ".hub" (MasterToken). While one holds the
    // slot this phone pulls rather than crawls, and the wording has to say so
    // or "another device is the master" reads as a mystery.
    val hubIsMaster = io.yosemitekids.app.data.MasterToken.isHub(masterToken)
    var expanded by remember { mutableStateOf(false) }

    // Summary first: the per-channel list is long and rarely what the parent
    // came for. Totals answer "is search working" at a glance. Sum only the
    // sources that are still whitelisted — a dropped channel's index file can
    // outlive it on a device that hasn't run the cleanup yet.
    val whitelistedStates = entries.mapNotNull { stateFor(it) }
    val totalVideos = whitelistedStates.sumOf { it.count }
    val complete = whitelistedStates.count { it.complete }
    val channels = if (entries.size == 1) "1 channel" else "${entries.size} channels"
    // full-12-phone.png: the totals as a headline, then one amber line
    // carrying how complete the index is and who is building it. The hub is
    // named rather than lumped in with "another device", because "the hub is
    // the master" is the answer to why this phone has stopped crawling.
    Text(
        "${java.text.NumberFormat.getIntegerInstance().format(totalVideos)} videos " +
            "across $channels",
        style = MaterialTheme.typography.bodyMedium
    )
    Text(
        "$complete fully indexed  ·  " + when {
            isMaster -> "this device is the master"
            hubIsMaster -> "the hub is the master"
            masterToken != null -> "another device is the master"
            else -> "no master yet"
        },
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
        color = WarningAmber
    )
    Spacer(Modifier.height(11.dp))
    // The design's button here says "Rebuild index", but nothing on the phone
    // can start a crawl: the master's WorkManager job runs every 15 minutes on
    // its own and there is no route or entry point that presses it early. What
    // the button CAN do is re-read the index from disk — the shared flow is
    // process-local, so a crawl that ran in the worker process (or before this
    // screen opened) only shows up after one. Labelled for what it does.
    var refreshing by remember { mutableStateOf(false) }
    // Neutral, not teal: teal on this page is the accent for a primary
    // action, and this button re-reads a file.
    OutlinedButton(
        onClick = {
            refreshing = true
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                index.refresh()
                refreshing = false
            }
        },
        enabled = !refreshing,
        shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, SettingsStrongBorder),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onSurface
        ),
        contentPadding = PaddingValues(horizontal = 12.dp),
        modifier = Modifier.fillMaxWidth().height(32.dp).tvFocusHighlight(cornerRadius = 8.dp)
    ) {
        Text(
            if (refreshing) "Working…" else "Refresh counts",
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.5.sp)
        )
    }
    Spacer(Modifier.height(9.dp))
    // One sentence on the card, the four state paragraphs behind "Read more".
    // Which device is the master is already on the amber line above; what the
    // master DOES is the one thing that line leaves unsaid.
    Text(
        "The master builds the index and shares it with the other devices.",
        fontSize = 12.sp,
        lineHeight = 19.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    if (!expanded) {
        CompactButton(onClick = { expanded = true }) { Text("Read more") }
    } else {
        Text(
            when {
                isMaster ->
                    "This phone builds the index — every channel's full list of videos, " +
                        "so search on the TVs answers without asking YouTube — and shares it " +
                        "with the other devices. If a hub is connected, it takes over as soon " +
                        "as any device has pulled from it: the hub is always on and this phone is not."
                hubIsMaster ->
                    "The hub builds the index because it is always on. Every device pulls it " +
                        "from the hub when it syncs, so the counts above climb on their own. " +
                        "This phone takes over if the hub is off for a day."
                masterToken != null ->
                    "Another phone builds the index; it arrives here over your home network."
                else ->
                    "Nobody builds it yet — the first parent phone to sync claims the job, " +
                        "and a connected hub takes it over once a device has pulled from it."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // Run diagnostics: when the master last crawled and when the next
        // background run fires, so "is it stuck?" is answerable on screen.
        if (isMaster) {
            val lastRun by io.yosemitekids.app.data.ChannelIndex.lastRun.collectAsState()
            // Seed from disk — the flow only ticks on runs within this process.
            LaunchedEffect(Unit) {
                if (lastRun == null) {
                    io.yosemitekids.app.data.ChannelIndex.lastRun.value =
                        withContext(kotlinx.coroutines.Dispatchers.IO) {
                            io.yosemitekids.app.data.ChannelIndex(context).lastRunInfo()
                        }
                }
            }
            val runSchedule by remember {
                io.yosemitekids.app.data.IndexCrawlWorker.runSchedule(context)
            }.collectAsState(initial = null)
            val fmt = remember {
                java.text.SimpleDateFormat("d MMM h:mm a", java.util.Locale.US)
            }
            Spacer(Modifier.height(8.dp))
            lastRun?.let { run ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(10.dp)
                            .background(
                                if (run.failed) StatusFailRed else StatusOkGreen,
                                androidx.compose.foundation.shape.CircleShape
                            )
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Last run ${fmt.format(java.util.Date(run.atMillis))} — " +
                            "${run.pages} page(s) indexed",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (run.failed) {
                    // What the red dot means, said here rather than left to a guess
                    // between a ban, an outage and a broken build.
                    Text(
                        "Failing runs usually mean the video extractor needs an update: check for " +
                            "an app update on this phone. If the newest build still fails on every run, " +
                            "YouTube may be walling this network for a while.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            } ?: Text(
                "No background run yet",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val sched = runSchedule
            Text(
                when {
                    sched == null -> "Next run — checking…"
                    sched.running -> "Running now…"
                    sched.nextRunAt != null ->
                        "Next run ${fmt.format(java.util.Date(sched.nextRunAt))} — pending"
                    else -> "Next run — not scheduled"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(6.dp))
        entries.forEach { e ->
            val s = stateFor(e)
            val label = e.label ?: e.id
            val status = when {
                s == null -> "not started"
                // YouTube's own verdict, carried by the crawl (IndexCrawlRun) and
                // by a pull from the hub; the videos already listed stay.
                s.gone != null -> "not on YouTube any more — ${s.gone}"
                s.complete -> "${s.count} videos ✓"
                else -> "${s.count} videos, still indexing…"
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
            ) {
                Text(
                    label, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (s?.complete == true) StatusOkGreen
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// The parent PIN pad
// ---------------------------------------------------------------------------

/**
 * The parent's sentence for a closed PIN door, or null while it is open. In
 * whole minutes, rounded up: the cap is five, and "try again in 47 seconds"
 * is a countdown nobody wants to watch on a television.
 */
private fun parentWait(seconds: Long): String? =
    if (seconds <= 0) null else "Too many wrong PINs. Try again in ${(seconds + 59) / 60} min."

/** The pad's delete key. Its own key now that a wrong digit is a counted guess. */
internal const val PIN_BACKSPACE = "⌫"

/**
 * What the code reads after one key: a digit appends while there are fewer
 * than four, [PIN_BACKSPACE] takes the last one off. Pure, so the rule is a
 * JVM test rather than a tap on an emulator.
 */
internal fun pinAfter(entered: String, key: String): String = when (key) {
    PIN_BACKSPACE -> entered.dropLast(1)
    else -> if (entered.length < 4) entered + key else entered
}

/**
 * Four digits on the Google TV layout: three rows and a lone 0, with a
 * delete key beside it.
 *
 * Drawn on a phone or a tablet only — a television goes straight to its QR
 * screen (SettingsFlow) — so the d-pad cursor and its "▲▼ choose a row" hint
 * appear only once a d-pad key has been pressed: a phone with a remote or a
 * keyboard attached gets them the moment it uses one, and every other phone
 * gets a plain keypad. They used to be drawn always, remote-control words on
 * a touch screen. Typed digits and a hardware Backspace work either way.
 *
 * The delete key matters more than it did: every finished code is a guess the
 * parent's GuessLock counts, so a mistyped digit with no way back cost a try
 * towards a wait.
 */
@Composable
private fun PinPad(
    title: String,
    subtitle: String? = null,
    error: String? = null,
    /** Shown as "Forgot the PIN?" under the pad when set. */
    onForgot: (() -> Unit)? = null,
    onComplete: (String) -> Unit
) {
    var entered by remember { mutableStateOf("") }
    var selectedRow by remember { mutableIntStateOf(0) }
    var dpad by remember { mutableStateOf(false) }
    // Google TV layout: three digit rows, then a lone centered 0 — with the
    // delete key at its right, where a phone's keypad keeps it.
    val rows: List<List<String?>> = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf(null, "0", PIN_BACKSPACE)
    )
    val padFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { padFocus.requestFocus() }

    fun press(label: String?) {
        label ?: return
        entered = pinAfter(entered, label)
        if (entered.length == 4) {
            val pin = entered
            entered = ""
            onComplete(pin)
        }
    }

    fun digitFor(key: Key): String? = when (key) {
        Key.Zero -> "0"; Key.One -> "1"; Key.Two -> "2"; Key.Three -> "3"; Key.Four -> "4"
        Key.Five -> "5"; Key.Six -> "6"; Key.Seven -> "7"; Key.Eight -> "8"; Key.Nine -> "9"
        else -> null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp)
            .focusRequester(padFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    // The first d-pad key shows the cursor rather than acting,
                    // so the row it lands on is a row the parent can see.
                    Key.DirectionUp -> { if (dpad) selectedRow = (selectedRow + rows.size - 1) % rows.size; dpad = true; true }
                    Key.DirectionDown -> { if (dpad) selectedRow = (selectedRow + 1) % rows.size; dpad = true; true }
                    Key.DirectionLeft -> { if (dpad) press(rows[selectedRow][0]); dpad = true; true }
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> { if (dpad) press(rows[selectedRow][1]); dpad = true; true }
                    Key.DirectionRight -> { if (dpad) press(rows[selectedRow][2]); dpad = true; true }
                    Key.Backspace, Key.Delete -> { press(PIN_BACKSPACE); true }
                    else -> digitFor(event.key)?.let { press(it); true } ?: false
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        subtitle?.let {
            Spacer(Modifier.height(8.dp))
            Text(
                it, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.widthIn(max = 420.dp)
            )
        }
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = MaterialTheme.colorScheme.error)
        }

        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            repeat(4) { i ->
                Box(
                    Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(
                            if (i < entered.length) MaterialTheme.colorScheme.onSurface
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                )
            }
        }

        Spacer(Modifier.height(32.dp))
        rows.forEachIndexed { rowIndex, cols ->
            val isSelected = rowIndex == selectedRow
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(vertical = 6.dp)
            ) {
                cols.forEach { label ->
                    if (label == null) {
                        Spacer(Modifier.size(width = 72.dp, height = 60.dp))
                    } else {
                        PinCell(
                            label = label,
                            highlighted = dpad && isSelected,
                            contentDescription = if (label == PIN_BACKSPACE) "Delete the last digit" else null,
                            onClick = { selectedRow = rowIndex; press(label) }
                        )
                    }
                }
            }
        }

        if (dpad) {
            Spacer(Modifier.height(16.dp))
            Text(
                "▲▼ choose a row  ·  ◀ / OK / ▶ pick the number",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        onForgot?.let {
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = it) { Text("Forgot the PIN?") }
        }
    }
}

@Composable
private fun PinCell(
    label: String,
    highlighted: Boolean,
    contentDescription: String? = null,
    onClick: () -> Unit
) {
    Card(
        shape = androidx.compose.ui.graphics.RectangleShape,
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant
        ),
        border = if (highlighted) {
            androidx.compose.foundation.BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
        } else null,
        modifier = Modifier
            .clickable { onClick() }
            .size(width = 72.dp, height = 60.dp)
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else Modifier
            )
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                label,
                style = MaterialTheme.typography.titleLarge,
                color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * "Forgot the PIN?": the phone's own screen lock instead. On a phone the gate
 * is BiometricPrompt with BIOMETRIC_WEAK or DEVICE_CREDENTIAL whenever the
 * phone has a lock at all, and the PIN is the fallback. So whatever unlocks
 * the phone opens these settings too, which weakens nothing — it is the door
 * the flow already prefers. There is deliberately no reset: wiping the PIN
 * would mean wiping what it guards, and a reinstalled sole admin is refused
 * by its own televisions. Without a screen lock, the way out is to set one.
 */
@Composable
private fun ForgotPinDialog(screenLock: Boolean, onUseScreenLock: () -> Unit, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Forgot the PIN?") },
        text = {
            Text(
                if (screenLock) {
                    "Use this phone's own screen lock instead — the fingerprint, face, pattern " +
                        "or PIN that unlocks the phone opens these settings too."
                } else {
                    "This phone has no screen lock, so the PIN is the only way in. Set one in " +
                        "the phone's Settings › Security, then come back: whatever unlocks the " +
                        "phone opens these settings too."
                }
            )
        },
        confirmButton = {
            TextButton(onClick = {
                if (screenLock) onUseScreenLock()
                else {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)
                        )
                    }
                    // Closed on the way out, so the parent who comes back with
                    // a lock set asks again and is offered it, rather than
                    // finding this "no screen lock" answer still up.
                    onDismiss()
                }
            }) { Text(if (screenLock) "Use screen lock" else "Open phone settings") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
