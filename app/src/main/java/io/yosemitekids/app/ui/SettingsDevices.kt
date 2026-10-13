package io.yosemitekids.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.yosemitekids.app.BuildConfig
import io.yosemitekids.app.data.BuildSkew
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigStore
import io.yosemitekids.app.data.LanClient
import io.yosemitekids.app.data.PairedDevice
import io.yosemitekids.app.data.PairingStore
import io.yosemitekids.app.data.PairingToken
import io.yosemitekids.app.data.RemoteUpdate
import io.yosemitekids.app.data.Updater
import io.yosemitekids.app.data.SettingsLines
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// --- Pairing ----------------------------------------------------------------

/**
 * The answer, then the evidence: [verdict] ("Same on every device", or the
 * device that differs), then "Settings #a1b2c3d4 · edited 3 Aug 2:14 pm", then
 * what the number is for. A bare hash told a parent nothing until they had
 * walked to the television and compared it by eye.
 *
 * The number shown is the KEYLESS fingerprint, the form the hub has always
 * shown. A phone or a television holding the AI key computed a different
 * number from an in-step hub, so "every device in step shows this same
 * number" would have been false exactly when screening was on. Only the
 * display moved: the sweep still compares keyed against keyed
 * ([expectedHash]).
 */
@Composable
internal fun VersionLine(configStore: ConfigStore, refreshKey: Any? = null, verdict: SettingsLines.SyncVerdict? = null) {
    // refreshKey follows the live form fingerprint, i.e. every keystroke — the
    // disk re-read behind it must not ride the recomposition on the main thread.
    val text by produceState("", refreshKey) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            val config = configStore.load()
            val hash = ConfigJson.fingerprint(config, includeSecrets = false)
            val edited = configStore.updatedAt().takeIf { it > 0 }?.let {
                java.text.SimpleDateFormat("d MMM h:mm a", java.util.Locale.US).format(java.util.Date(it))
            }
            "Settings #$hash" + (edited?.let { " · edited $it" } ?: "")
        }
    }
    verdict?.let { v ->
        Text(
            v.text,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = when (v.state) {
                SettingsLines.InStep.SAME -> SettingsSuccess
                SettingsLines.InStep.DIFFERENT -> WarningAmber
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
        Spacer(Modifier.height(3.dp))
    }
    Text(text, style = MaterialTheme.typography.bodySmall, color = SettingsPlaceholder)
    Text(SettingsLines.FINGERPRINT_HINT, style = MaterialTheme.typography.bodySmall, color = SettingsPlaceholder)
    Spacer(Modifier.height(4.dp))
}

@Composable
internal fun QrImage(content: String) {
    // Built off-main: 480×480 is ~230k pixels, visible time on a TV CPU. One
    // setPixels over an IntArray, not a JNI call per pixel.
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, content) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) {
            val size = 480
            val matrix = com.google.zxing.qrcode.QRCodeWriter()
                .encode(content, com.google.zxing.BarcodeFormat.QR_CODE, size, size)
            val pixels = IntArray(size * size) { i ->
                if (matrix[i % size, i / size]) android.graphics.Color.BLACK
                else android.graphics.Color.WHITE
            }
            val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.RGB_565)
            bmp.setPixels(pixels, 0, size, 0, 0, size, size)
            bmp.asImageBitmap()
        }
    }
    val ready = bitmap
    if (ready != null) {
        Image(
            bitmap = ready,
            contentDescription = "Pairing QR code",
            modifier = Modifier.size(220.dp)
        )
    } else {
        // Same footprint as the image, so the layout doesn't jump when it lands.
        Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    }
}

internal sealed interface DeviceSync {
    data object Checking : DeviceSync
    data object Offline : DeviceSync

    /**
     * It answered, and refused this phone's token (HTTP [code], 401 or 403):
     * a television that dropped this phone's approval, or a hub that removed
     * its enrolment. Not asleep, and not something waiting fixes; the row
     * says so ([revokedLine]) where it used to say "Offline".
     */
    data class Revoked(val code: Int) : DeviceSync
    data class Reachable(
        val hash: String,
        val updatedAt: Long,
        /**
         * The device's own identity — the key in deviceProfiles and devicePaused.
         * Parsed from the status reply's `token`, so a hub's self token (which a
         * hub answers with) is null here and a hub is never offered as a screen.
         */
        val deviceId: PairingToken? = null,
        /** Null for a build that predates the sync blob: push-only, never a merge source. */
        val syncV: Int? = null,
        val syncHash: String? = null,
        val versionName: String? = null,
        val versionCode: Int? = null,
        /** [io.yosemitekids.app.data.DeviceKind], or null when the build predates it. */
        val kind: String? = null,
        /**
         * The fingerprint this peer computes with the API key it holds and
         * shares, or null when there is no shared key — see
         * [LanClient.DeviceStatus.hashWithKey].
         */
        val hashWithKey: String? = null,
        /** What a hub filed this phone as. [LanClient.DeviceStatus.enrolledAs]. */
        val enrolledAs: String? = null,
        /** A hub's crawl standing aside for a watching child. [LanClient.DeviceStatus.crawlWaits]. */
        val crawlWaits: Int = 0
    ) : DeviceSync {
        /** Which of the two to judge it on. [LanClient.DeviceStatus.hashFor]. */
        fun hashFor(keyless: Boolean): String = if (keyless) hash else (hashWithKey ?: hash)
    }
}

/**
 * A `/status` answer as the fleet holds it. Pure, so a JVM test states that
 * a refusal is [DeviceSync.Revoked] and never [DeviceSync.Offline].
 */
internal fun syncStateOf(answer: LanClient.StatusAnswer): DeviceSync = when (answer) {
    is LanClient.StatusAnswer.Ok -> answer.status.let { s ->
        DeviceSync.Reachable(
            s.hash, s.updatedAt, PairingToken.parse(s.deviceToken), s.syncV, s.syncHash,
            s.versionName, s.versionCode, s.kind, s.hashWithKey, s.enrolledAs,
            crawlWaits = s.crawlWaits
        )
    }
    is LanClient.StatusAnswer.Refused -> DeviceSync.Revoked(answer.code)
    LanClient.StatusAnswer.Unreachable -> DeviceSync.Offline
}

/**
 * The row's words for [DeviceSync.Revoked]. A hub "knows" a phone (an
 * enrolment it can forget); a television "trusts" one (an approval).
 */
internal fun revokedLine(isHub: Boolean): String =
    if (isHub) "No longer knows this phone" else "No longer trusts this phone"

/**
 * Whether a device really matches this phone.
 *
 * Config fingerprint *and* bookkeeping fingerprint, because the two answer
 * different questions: the first is "do we hold the same rules", the second is
 * "do we know the same history". A TV holding a tombstone this phone has never
 * seen matches on the first and not the second — and if that read as "in sync"
 * the deletion would never travel, since the reconcile short-circuits on hash
 * equality and never fetches a body.
 *
 * A legacy peer has no bookkeeping to compare, so it is judged on the config
 * alone, exactly as before.
 */
/**
 * The one comparison rule, over plain values.
 *
 * Two types carry a peer's reported hashes — [DeviceSync.Reachable] for the
 * tile and [LanClient.DeviceStatus] for the re-read after a push — and the
 * push site used to hand-roll this rather than share it. That copy was then
 * missed, so the tile and the note directly beneath it could disagree about
 * the same device. Both wrappers below delegate here; neither restates it.
 */
private fun hashesAgree(
    remoteHash: String,
    remoteSyncV: Int?,
    remoteSyncHash: String?,
    expectedHash: String,
    localSyncHash: String
): Boolean =
    remoteHash == expectedHash && (remoteSyncV == null || remoteSyncHash == localSyncHash)

/**
 * [device] decides which of the peer's two fingerprints is the one to read, by
 * the same flag [expectedHash] uses to decide which of this phone's two to
 * compare it against. Both sides have to move together or the comparison is
 * between a keyed hash and a keyless one, which never matches and never can.
 */
private fun DeviceSync.Reachable.matches(
    device: PairedDevice, expectedHash: String, localSyncHash: String
): Boolean = hashesAgree(hashFor(device.secretless), syncV, syncHash, expectedHash, localSyncHash)

private fun LanClient.DeviceStatus.matches(
    device: PairedDevice, expectedHash: String, localSyncHash: String
): Boolean = hashesAgree(hashFor(device.secretless), syncV, syncHash, expectedHash, localSyncHash)

/**
 * The fingerprint [device] should be reporting if it agrees with this phone.
 *
 * A keyless peer strips the API key before writing and has nowhere to put it
 * back, so the hash it advertises is computed over a config with a blank key.
 * Compared against this phone's full fingerprint it could never match, and it
 * read as permanently out of sync: the tile said so, Push and Pull were
 * offered forever, and the background reconcile took the merge arm on every
 * single sweep instead of doing nothing.
 *
 * The flag is [PairedDevice.secretless] and nothing else. It is emphatically
 * not "is this the hub" — that is [PairedDevice.isHub], recorded at
 * enrolment — because a hub that holds an API key of its own is judged on the
 * full fingerprint like any television.
 */
internal fun expectedHash(device: PairedDevice, localHash: String, localSecretlessHash: String): String =
    if (device.secretless) localSecretlessHash else localHash

/**
 * The fingerprint [device] should answer with after taking [json] — computed
 * from the bytes the push sent, not from the form the screen held when the
 * button was drawn. Push saves first, and that save can carry a unit a
 * co-parent landed under the open form, so the screen's hash is already one
 * save behind by the time the device answers. Same rule as [expectedHash]
 * for which fingerprint a keyless peer is judged on.
 */
internal fun expectedAfterPush(device: PairedDevice, json: String): String {
    val sent = ConfigJson.fromJson(json)
    return expectedHash(
        device,
        ConfigJson.fingerprint(sent),
        ConfigJson.fingerprint(sent, includeSecrets = false)
    )
}

/**
 * What this phone knows about every device it administers, held ABOVE the
 * pages that show it.
 *
 * Not a `remember` inside the Devices page, for two reasons. The page pushes
 * a device's own page and comes back, and a remember in the list is discarded
 * on the way out — every return would flash "checking…" across the fleet.
 * And the LAN must not sit on the path to opening the page: it renders from
 * whatever the last sweep found, instantly, and the sweep runs behind it.
 *
 * [lastAnswer] outlives [syncStates]: a TV that is switched off is still the
 * same build it was an hour ago, so its version and kind keep showing while
 * "Offline" replaces "In sync".
 */
internal class DeviceFleet(private val pairingStore: PairingStore) {
    var devices by mutableStateOf(pairingStore.paired())
        private set
    var syncStates by mutableStateOf<Map<String, DeviceSync>>(emptyMap())
        private set
    var lastAnswer by mutableStateOf<Map<String, DeviceSync.Reachable>>(emptyMap())
        private set
    /** device.key → when it last answered, this process. Nothing on disk records it. */
    var lastSeen by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    /** device.key → pending pairing requests (name, requestToken) awaiting approval. */
    var pendingByDevice by mutableStateOf<Map<String, List<Pair<String, String>>>>(emptyMap())
        private set
    /** device.key → approved admin phones (name, adminToken). */
    var adminsByDevice by mutableStateOf<Map<String, List<Pair<String, String>>>>(emptyMap())
        private set
    /** When the parent last forced a sweep — answers "is this thing running?". */
    var lastChecked by mutableStateOf<Long?>(null)
        private set
    var checking by mutableStateOf(false)
        private set
    /** device.key → what the last Push did. Push is otherwise mute: it used to
     *  discard its own result, so a device that never got the config looked
     *  exactly like one that did. */
    var pushMessage by mutableStateOf<Map<String, String>>(emptyMap())
    /** device.key → what the last "Update now" said, in plain words. See [updateNow]. */
    var updateMessage by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    /** Devices with an "Update now" in flight: the button waits rather than asks twice. */
    var updating by mutableStateOf<Set<String>>(emptySet())
        private set
    val myToken: PairingToken = pairingStore.deviceToken()

    /**
     * Its own scope, not the page's: a refresh started from the list must
     * finish after the parent taps through to a device, or that device is
     * left reading "Checking…" for as long as the page is away.
     */
    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate
    )

    fun close() = scope.cancel()

    fun reload() { devices = pairingStore.paired() }

    /**
     * How many paired devices agree with this phone right now, for the root's
     * status tile. Reads what the last sweep left behind and never touches the
     * network: the settings root has to open instantly, and "4 of 5 in sync"
     * from a minute ago is a better tile than a spinner.
     */
    fun inSyncCount(expectedHashFor: (PairedDevice) -> String, localSyncHash: String): Int =
        devices.count { d ->
            (syncStates[d.key] as? DeviceSync.Reachable)
                ?.matches(d, expectedHashFor(d), localSyncHash) == true
        }

    val hub: PairedDevice? get() = devices.firstOrNull { it.isHub }

    /** Who answered with other settings. See [outOfStep]. */
    fun outOfStep(expectedHashFor: (PairedDevice) -> String, localSyncHash: String): List<PairedDevice> =
        outOfStep(devices, syncStates, expectedHashFor, localSyncHash)

    /** Who the last sweep could not compare. See [unreached]. */
    fun unreached(): List<PairedDevice> = unreached(devices, syncStates)

    /** Has any device said anything yet, in either direction? Before that, counts are not news. */
    fun anyAnswered(): Boolean = devices.any { d ->
        syncStates[d.key].let { it is DeviceSync.Reachable || it is DeviceSync.Offline || it is DeviceSync.Revoked }
    }

    /**
     * Devices whose last answer named an older build than this phone, the hub
     * among them: the root's tile says "1 behind on updates" for an older hub
     * too, and Devices & sync says which, and what to do about it.
     */
    fun behindCount(
        myVersionCode: Int = BuildConfig.VERSION_CODE,
        myVersionName: String = BuildConfig.VERSION_NAME
    ): Int = devices.count { d -> lastAnswer[d.key]?.behind(d.isHub, myVersionCode, myVersionName) == true }
    val kidDevices: List<PairedDevice> get() = devices.filterNot { it.isHub }

    /**
     * What a background action left for the parent to read: the outcome of
     * a Disconnect, which runs in the app-lifetime scope and finishes after
     * its dialog has gone. Drawn under the Devices header and on the hub's
     * join form until "Got it". It lives as long as this holder does, so a
     * Settings closed mid-flight drops the sentence; the rows still show
     * what changed.
     */
    var notice by mutableStateOf<String?>(null)

    /** Phones asking to manage a device that is answering now. See [askingCount]. */
    fun askingCount(): Int = askingCount(devices, syncStates, pendingByDevice)

    /** Devices that answered and refused this phone: pairing again, not waiting, fixes these. */
    fun revokedCount(): Int = devices.count { syncStates[it.key] is DeviceSync.Revoked }

    /** This phone's standing on each device. See [holdings]. */
    fun holdings(): List<Holding> = holdings(devices, syncStates, lastAnswer, adminsByDevice, myToken.value)

    /** Re-reads one device's sync state, returning it for the caller to judge. */
    suspend fun refreshOne(device: PairedDevice): LanClient.DeviceStatus? {
        syncStates = syncStates + (device.key to DeviceSync.Checking)
        val answer = LanClient.fullStatus(device)
        val state = syncStateOf(answer)
        syncStates = syncStates + (device.key to state)
        when (state) {
            is DeviceSync.Reachable -> {
                lastAnswer = lastAnswer + (device.key to state)
                lastSeen = lastSeen + (device.key to System.currentTimeMillis())
                // Who is asking to manage it, and who already does: a
                // television's lists. A hub answers both with a 404 (they are
                // in DEVICE_ONLY), so it is not asked.
                if (!device.isHub) {
                    pendingByDevice = pendingByDevice + (device.key to LanClient.pendingRequests(device))
                    adminsByDevice = adminsByDevice + (device.key to LanClient.admins(device))
                }
            }
            // It no longer trusts this phone, so nothing it listed for this
            // phone is current, and it will not list anything again.
            is DeviceSync.Revoked -> {
                pendingByDevice = pendingByDevice - device.key
                adminsByDevice = adminsByDevice - device.key
            }
            // Switched off: the lists it gave last are still the best answer,
            // and asking again would cost two more connect timeouts.
            else -> Unit
        }
        return answer.status
    }

    fun refresh(device: PairedDevice) { scope.launch { refreshOne(device) } }

    fun checkAll() { devices.forEach { refresh(it) } }

    /** The sweep the poll runs, forced now, then every row re-read. */
    fun checkNow(onSyncNow: () -> Unit) {
        if (checking) return
        scope.launch {
            checking = true
            onSyncNow()
            // The sweep is fire-and-forget in the ViewModel, so give it a beat
            // before re-reading, or the rows report the state from before it ran.
            delay(1_200)
            devices.forEach { refreshOne(it) }
            lastChecked = System.currentTimeMillis()
            checking = false
        }
    }

    /**
     * Kid devices reporting an older build than this phone: the ones Update
     * now, or a walk with an APK, can reach. Unknown versions are not
     * "behind". The hub is [hubBehind]'s, because neither remedy reaches a
     * container.
     */
    fun behind(): List<PairedDevice> = kidDevices.filter { d -> lastAnswer[d.key]?.behind(isHub = false) == true }

    /**
     * The hub's last answer when it named a build older than this phone, else
     * null. A person updates it where it runs ([BuildSkew.UPDATE_HUB]).
     */
    fun hubBehind(): DeviceSync.Reachable? =
        hub?.let { h -> lastAnswer[h.key] }?.takeIf { it.behind(isHub = true) }

    /**
     * Whether to offer "Update now" for [device]: answering right now, and
     * its last answer named a build that is behind and can be asked. Judged
     * on the live state, not only the last answer, because the ask goes over
     * the LAN this instant — a switched-off TV would just say "didn't answer".
     */
    fun canAskToUpdate(device: PairedDevice): Boolean =
        syncStates[device.key] is DeviceSync.Reachable &&
            lastAnswer[device.key]?.canBeAskedToUpdate() == true

    /**
     * "Update now": ask [device] to fetch its update and put its installer
     * prompt up. The device answers only once its download is done, which
     * can take a minute, so the message says so while it waits and the
     * outcome then replaces it — [updateOutcomeText] has the words.
     *
     * An "up to date" answer contradicts the sweep that lit the button (the
     * device compared itself with version.json; this phone compared it with
     * itself), so the row is re-read to show which of the two is current.
     */
    fun updateNow(device: PairedDevice) {
        if (device.key in updating) return
        scope.launch {
            updating = updating + device.key
            updateMessage = updateMessage +
                (device.key to "Asking ${device.name} to fetch the update — this can take a minute.")
            val answer = LanClient.checkUpdates(device)
            updateMessage = updateMessage +
                (device.key to updateOutcomeText(device.name, answer, lastAnswer[device.key]?.kind))
            if (answer?.status == RemoteUpdate.UP_TO_DATE) refreshOne(device)
            updating = updating - device.key
        }
    }

    /**
     * The other parents: every admin phone approved on any device this one
     * administers, except this one. A co-parent's phone is never paired
     * with this phone directly — the two only ever meet on a TV's admin list
     * — so this is the one place it can be seen from, and it exists only
     * once a sweep has asked.
     */
    fun otherParents(): List<Parent> = otherParents(devices, adminsByDevice, myToken.value)

    data class Parent(val token: String, val name: String, val manages: List<PairedDevice>)
}

/** The pure half of [DeviceFleet.otherParents], so a JVM test can reach it without prefs. */
internal fun otherParents(
    devices: List<PairedDevice>,
    adminsByDevice: Map<String, List<Pair<String, String>>>,
    myToken: String
): List<DeviceFleet.Parent> {
    val byToken = linkedMapOf<String, DeviceFleet.Parent>()
    devices.forEach { d ->
        adminsByDevice[d.key].orEmpty().forEach { (name, token) ->
            if (token == myToken) return@forEach
            val p = byToken[token] ?: DeviceFleet.Parent(token, name, emptyList())
            byToken[token] = p.copy(manages = p.manages + d)
        }
    }
    return byToken.values.toList()
}

/**
 * How many phones are asking to manage something this phone manages: the
 * requests the last sweep found, counted once per phone however many
 * televisions it knocked on, and only from devices answering now. A
 * switched-off TV's old list is not news, and a hub keeps no such list.
 *
 * These were visible only inside one television's page, although the sweep
 * already held them for every TV: a co-parent's request sat unseen until
 * someone happened to open the right device.
 */
internal fun askingCount(
    devices: List<PairedDevice>,
    syncStates: Map<String, DeviceSync>,
    pendingByDevice: Map<String, List<Pair<String, String>>>
): Int = devices
    .filter { !it.isHub && syncStates[it.key] is DeviceSync.Reachable }
    .flatMap { d -> pendingByDevice[d.key].orEmpty().map { (_, token) -> token } }
    .toSet().size

/**
 * The devices that answered with other settings, by the rule
 * [DeviceFleet.inSyncCount] counts with, as names the sync verdict can say.
 * A device that did not answer is not out of step; it is [unreached].
 */
internal fun outOfStep(
    devices: List<PairedDevice>,
    syncStates: Map<String, DeviceSync>,
    expectedHashFor: (PairedDevice) -> String,
    localSyncHash: String
): List<PairedDevice> = devices.filter { d ->
    (syncStates[d.key] as? DeviceSync.Reachable)
        ?.let { !it.matches(d, expectedHashFor(d), localSyncHash) } == true
}

/**
 * The devices the last sweep could not compare at all: asleep, unplugged, or
 * refusing this phone. Named under "Same on every device that answered",
 * because "the same everywhere" while one is off would be a promise nobody
 * checked. A device still being asked is neither.
 */
internal fun unreached(devices: List<PairedDevice>, syncStates: Map<String, DeviceSync>): List<PairedDevice> =
    devices.filter { d ->
        when (syncStates[d.key]) {
            is DeviceSync.Reachable, DeviceSync.Checking, null -> false
            else -> true
        }
    }

/** "1 needs pairing again", "2 need pairing again". */
internal fun needsPairingText(n: Int): String = "$n ${if (n == 1) "needs" else "need"} pairing again"

/**
 * The Devices & sync row's second line on the settings root. The offline
 * clause only once something has answered, because before that a count is
 * not news; the two that wait on a parent's hand (a device that refused this
 * phone, a phone asking to manage one) only when there are any.
 */
internal fun devicesRowLine(paired: Int, answered: Boolean, offline: Int, revoked: Int, asking: Int): String = when {
    // The Devices tile at the top of the page already says "Nothing paired";
    // the row says the way out instead of the same fact twice.
    paired == 0 -> "Pair a TV or join a hub"
    !answered -> "$paired paired"
    else -> listOfNotNull(
        "$paired paired",
        "$offline offline",
        revoked.takeIf { it > 0 }?.let(::needsPairingText),
        asking.takeIf { it > 0 }?.let { "$it asking to manage" }
    ).joinToString(" · ")
}

/** "Mum", "Mum and Dad", "Mum, Dad and Gran": a parent reads these, not a log. */
internal fun nameList(names: List<String>): String = when (names.size) {
    0 -> ""
    1 -> names[0]
    else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
}

/**
 * One line of "What this phone holds": a device, this phone's standing on
 * it, and whether that wants a parent's attention.
 */
internal data class Holding(val device: PairedDevice, val line: String, val amber: Boolean)

/** A device that has not answered this process: nothing about it is claimed. */
internal const val NOT_REACHED_YET = "Not reached yet."

/**
 * What this phone holds, device by device, from what the last sweep found.
 *
 * The Devices list already names every peer; what it cannot show is this
 * phone's standing on each. On the hub, which kind of enrolment it holds (a
 * parent's phone filed as a kid's device is never handed the AI key, and
 * nothing else says so). On a television, who else manages it, and the one
 * case that strands a TV: this phone as its only manager. A sole admin
 * cannot hand a TV back (`/admin-leave` answers 409), so losing this phone
 * then leaves the TV needing a reinstall, and this is the early warning.
 *
 * Read from the fleet's last answers, never asked for: it adds no LAN call.
 * Pure, so a JVM test pins every line.
 */
internal fun holdings(
    devices: List<PairedDevice>,
    syncStates: Map<String, DeviceSync>,
    lastAnswer: Map<String, DeviceSync.Reachable>,
    adminsByDevice: Map<String, List<Pair<String, String>>>,
    myToken: String
): List<Holding> = devices.map { d ->
    val revoked = syncStates[d.key] is DeviceSync.Revoked
    if (d.isHub) {
        // lastAnswer outlives an Offline, so a hub that is switched off
        // still says how it filed this phone. "Open it": the row opens the
        // hub's page, whose hub card rejoins in place.
        val last = lastAnswer[d.key]
        when {
            revoked -> Holding(d, "The hub no longer knows this phone. Open it to rejoin.", true)
            last?.enrolledAs == "device" -> Holding(
                d,
                "Joined as a kid's device, so the hub never hands this phone the AI key. " +
                    "Open it to rejoin as a parent.",
                true
            )
            last?.enrolledAs == "parent" -> Holding(d, "Joined as a parent's phone.", false)
            // A hub older than enrolledAs: it took this phone, and says no more.
            last != null -> Holding(d, "Joined.", false)
            else -> Holding(d, NOT_REACHED_YET, false)
        }
    } else {
        val admins = adminsByDevice[d.key].orEmpty()
        val others = admins.filter { (_, token) -> token != myToken }.map { (name, _) -> name }
        when {
            revoked -> Holding(d, "It no longer trusts this phone. Scan its QR again.", true)
            admins.isEmpty() -> Holding(d, NOT_REACHED_YET, false)
            others.isEmpty() -> Holding(
                d,
                "Only this phone manages it. Scan its QR with a second phone and approve " +
                    "that phone on its page, so losing this one doesn't lock you out.",
                true
            )
            else -> Holding(d, "${nameList(listOf("This phone") + others)} manage it.", false)
        }
    }
}

/**
 * "1.0.3", or null when the device has never said. The versionCode is what
 * [behind] compares, but it is not shown: every release bumps both numbers,
 * so the name already tells a parent which build this is, and "(4)" beside
 * it only ever prompted the question of what it was.
 */
internal fun DeviceSync.Reachable.versionText(): String? = versionName?.ifBlank { null }

/**
 * Older than this phone. An APK by versionCode, the one number that compares.
 * The hub is not an APK and sends no code, only `hubVersion` (folded into
 * versionName by LanClient.fullStatus), so it is judged by name, through the
 * same [BuildSkew] its console uses. [isHub] is this phone's own record
 * ([PairedDevice.isHub]), never the peer's `kind`: what a peer says about
 * itself does not choose the rule it is judged by. A device that never said
 * is not "behind": the amber dot has to mean something is known, not that
 * something is unknown.
 */
internal fun DeviceSync.Reachable.behind(
    isHub: Boolean,
    myVersionCode: Int = BuildConfig.VERSION_CODE,
    myVersionName: String = BuildConfig.VERSION_NAME
): Boolean =
    if (isHub) BuildSkew.older(versionName, myVersionName)
    else versionCode != null && versionCode < myVersionCode

/**
 * Whether "Update now" is worth offering: behind this phone, AND on a build
 * that has an update check to be sent to. A build older than
 * [Updater.FIRST_SELF_UPDATING_VERSION_CODE] has no manifest URL, so asking
 * it can only ever come back "off"; the banner and the page name those with
 * the by-hand wording instead of a button that cannot work. An APK's
 * question, judged by versionCode: a hub sends none, so it is never offered.
 */
internal fun DeviceSync.Reachable.canBeAskedToUpdate(myVersionCode: Int = BuildConfig.VERSION_CODE): Boolean =
    behind(isHub = false, myVersionCode = myVersionCode) &&
        (versionCode ?: 0) >= Updater.FIRST_SELF_UPDATING_VERSION_CODE

/**
 * The one by-hand sentence, for the banner and the device page alike. Null
 * when nobody needs it. "Once", because the build installed by hand is the
 * first that can update itself, so the walk to the TV is not a routine.
 */
internal fun installByHandText(names: List<String>, myVersionName: String): String? = when (names.size) {
    0 -> null
    1 -> "${names.single()} is on a build with no update check: install $myVersionName on it " +
        "by hand once, and every later version arrives on its own."
    else -> "${names.joinToString(", ")} are on builds with no update check: install " +
        "$myVersionName on them by hand once, and every later version arrives on its own."
}

/**
 * What a hub older than this phone costs, and the one thing that fixes it,
 * for the banner over Devices & sync and the hub's card. The sentence is
 * :core's, the one the hub's own console shows.
 */
internal fun hubBehindText(hubVersion: String, myVersionName: String = BuildConfig.VERSION_NAME): String =
    BuildSkew.hubBehind("The hub", hubVersion, "this phone", myVersionName) + " " + BuildSkew.UPDATE_HUB

/**
 * What Push says when [device] took the config and still disagrees.
 *
 * Two honest causes: it merged in something this phone has not pulled yet,
 * or it is an older build that does not know a setting this phone does. The
 * first is the common one, and blaming a version for it sent a parent to
 * update a hub built from the same commit. Against a hub known to be older
 * the second is known rather than guessed, so it is named: a push lands on
 * an older hub as JSON, and a setting it has no name for stays out of its
 * fingerprint until it is updated.
 */
internal fun stillDiffersText(
    device: PairedDevice,
    last: DeviceSync.Reachable?,
    myVersionName: String = BuildConfig.VERSION_NAME
): String {
    val hubVersion = last
        ?.takeIf { device.isHub && it.behind(isHub = true, myVersionName = myVersionName) }
        ?.versionText()
    return if (hubVersion != null)
        "${device.name} saved it but still holds different settings: it runs $hubVersion, " +
            "older than this phone's $myVersionName, and does not know every setting this " +
            "phone has, so the two stay apart until it is updated. " + BuildSkew.UPDATE_HUB
    else
        "${device.name} saved it but still holds different " +
            "settings — it knows something this phone hasn't " +
            "pulled yet. Pull, then push again. If that never " +
            "settles, it may be on an older build."
}

/**
 * What the phone says after "Update now", from what the device answered.
 *
 * Plain words per outcome, because the parent is looking at a phone and the
 * thing that matters is on another screen across the room. Pure, so the
 * wording for every branch — including the two a device never sends (null
 * for unreachable, [LanClient.NO_ROUTE] for a build older than the route) —
 * is pinned by a test rather than found by a parent.
 *
 * @param kind the device's [io.yosemitekids.app.data.DeviceKind], for "with
 *   the remote": a kid's tablet has no remote, and being told to use one
 *   reads as the phone not knowing what it is talking to.
 */
internal fun updateOutcomeText(
    deviceName: String,
    answer: LanClient.UpdateAnswer?,
    kind: String? = null,
    myVersionName: String = BuildConfig.VERSION_NAME
): String {
    val confirm = if (kind == io.yosemitekids.app.data.DeviceKind.TV) "there with the remote" else "there on its screen"
    return when (answer?.status) {
        null -> "$deviceName didn't answer. Is it awake and on this Wi-Fi?"
        RemoteUpdate.OFFERED ->
            "The install prompt" + (answer.versionName?.let { " for $it" } ?: "") +
                " is on $deviceName. Confirm it $confirm."
        // The device judged itself against version.json and this phone judged
        // it against itself; when they disagree, the release is what is behind.
        RemoteUpdate.UP_TO_DATE ->
            "$deviceName checked and found nothing newer than " +
                "${answer.versionName ?: "its build"} published yet — this phone's " +
                "$myVersionName may be ahead of the release."
        RemoteUpdate.OFF -> installByHandText(listOf(deviceName), myVersionName)!!
        // A 404: the build predates the route. Not "off" — from 1.0.3 on the
        // device's own settings screen offers the install, and a parent who
        // is sent to sideload when a button on the TV would do wastes a walk.
        LanClient.NO_ROUTE ->
            "$deviceName's build can't start an update from this phone. On its own " +
                "settings screen, Check for updates offers the install — or install " +
                "$myVersionName on it by hand once."
        RemoteUpdate.BUSY ->
            "$deviceName is already fetching an update. Give it a minute, then look at its screen."
        RemoteUpdate.NOT_ON_SCREEN ->
            "Open Yosemite Kids on $deviceName first, then try again — the install " +
                "prompt only shows while the app is on screen."
        RemoteUpdate.FAILED ->
            "$deviceName couldn't fetch the update. Is it online? Try again in a minute."
        else ->
            "$deviceName answered “${answer.status}”, which this phone doesn't " +
                "understand — it may be on a newer build than this one."
    }
}

/**
 * One device's line under its name — "In sync · 1.0.3", "Offline ·
 * seen 20m ago · 1.0.2", "Checking…" — and whether it wants amber.
 *
 * Pure: the caller has already judged [inSync] through `matches()`, and
 * [last] is the device's most recent answer, which outlives an Offline —
 * a switched-off TV is still the build it was an hour ago.
 */
internal fun deviceStatusLine(
    sync: DeviceSync?,
    last: DeviceSync.Reachable?,
    seenAt: Long?,
    inSync: Boolean,
    /**
     * A hub "no longer knows" this phone; a television "no longer trusts" it.
     * And a hub is judged behind by its build's name ([behind]).
     */
    isHub: Boolean = false,
    myVersionCode: Int = BuildConfig.VERSION_CODE,
    myVersionName: String = BuildConfig.VERSION_NAME,
    now: Long = System.currentTimeMillis()
): Pair<String, Boolean> {
    val version = last?.versionText()
    // Update now cannot reach a container, so a hub's row offers no update;
    // it says which side is behind, and the banner says what to do.
    val update = if (last?.behind(isHub, myVersionCode, myVersionName) == true) {
        if (isHub) "older than this phone" else "update available"
    } else null
    // A hub's crawl standing aside for a child watching in a browser, in the
    // words the hub renders for the console's Search index card (CrawlWords).
    // Only from an answer just now: an Offline hub's last count says nothing
    // about this minute. Not amber, because it is the crawl doing what it
    // should, and it ends by itself.
    val crawl = if (isHub && sync is DeviceSync.Reachable) {
        sync.crawlWaits.takeIf { it > 0 }?.let { n -> "crawl " + io.yosemitekids.app.data.CrawlWords.standingAside(n) }
    } else null
    return when (sync) {
        is DeviceSync.Reachable ->
            listOfNotNull(if (inSync) "In sync" else "Out of sync", version, update, crawl)
                .joinToString(" · ") to !inSync
        is DeviceSync.Offline -> listOfNotNull(
            "Offline",
            seenAt?.let { changeAge(it, now) }?.let { "seen $it" },
            version
        ).joinToString(" · ") to true
        is DeviceSync.Revoked -> listOfNotNull(revokedLine(isHub), version).joinToString(" · ") to true
        is DeviceSync.Checking, null -> listOfNotNull("Checking…", version).joinToString(" · ") to false
    }
}

/** [deviceStatusLine] for one row, judged against this phone's fingerprints. */
private fun rowStatusLine(
    device: PairedDevice,
    fleet: DeviceFleet,
    localHash: String,
    localSecretlessHash: String,
    localSyncHash: String
): Pair<String, Boolean> {
    val sync = fleet.syncStates[device.key]
    val inSync = (sync as? DeviceSync.Reachable)
        ?.matches(device, expectedHash(device, localHash, localSecretlessHash), localSyncHash) == true
    return deviceStatusLine(
        sync = sync,
        last = fleet.lastAnswer[device.key],
        seenAt = fleet.lastSeen[device.key],
        inSync = inSync,
        isHub = device.isHub
    )
}
/** The kid-device badge, from what the device said about itself. Null = say nothing. */
private fun kindBadge(kind: String?): String? = when (kind) {
    io.yosemitekids.app.data.DeviceKind.TV -> "TV"
    io.yosemitekids.app.data.DeviceKind.TABLET -> "TABLET"
    io.yosemitekids.app.data.DeviceKind.PHONE -> "PHONE"
    else -> null
}

/**
 * The fleet: one row per device, the hub and this phone among them, and the
 * amber banner when any of them is behind. See raw-devices.png.
 *
 * Rows, not tiles: every device used to be a card with its own button row,
 * and five devices was a screen and a half of buttons a parent scrolled past
 * to find the one that said "offline". Now the row says it, and the actions
 * are on the page the row opens.
 */
@Composable
internal fun PhoneDevicesSection(
    fleet: DeviceFleet,
    pairingStore: PairingStore,
    /**
     * Fingerprint of the form as it stands right now (unsaved edits included) —
     * what a device must match to count as in sync. Derived by the caller, so it
     * follows every edit; a value snapshotted from disk here would go stale the
     * moment the parent changed anything.
     */
    localHash: String,
    /**
     * The same form fingerprint as [localHash], computed without the API key.
     * What a peer that deliberately holds no secrets should be reporting.
     */
    localSecretlessHash: String,
    /**
     * Fingerprint of this phone's sync bookkeeping. Read from disk rather than
     * derived from the form, because the form has no opinion about it — the
     * stamper mints it at save time. Compared alongside [localHash] so a peer
     * that knows about a deletion this phone does not cannot read as in sync.
     */
    localSyncHash: String,
    /** The parent device that builds the search index; null = never chosen. */
    masterToken: String?,
    /** Force a config sweep now rather than waiting for the five-minute poll. */
    onSyncNow: () -> Unit,
    onOpenDevice: (PairedDevice) -> Unit,
    onOpenThisPhone: () -> Unit,
    onOpenParent: (DeviceFleet.Parent) -> Unit,
    onOpenHub: () -> Unit,
    onAddDevice: () -> Unit
) {
    // The sweep runs behind the list, never in front of it: the rows are on
    // screen from the last answers before the first request leaves.
    LaunchedEffect(fleet.devices) { fleet.checkAll() }
    // A fresh edit makes any previous "Pushed ✓" a lie — drop the notes the
    // moment the form diverges again.
    LaunchedEffect(localHash) { fleet.pushMessage = emptyMap() }

    val asking = fleet.askingCount()
    // Amber holdings: a revoked peer, a misfiled hub enrolment, or a TV this
    // phone alone manages. Counted on This phone's row, which opens the list.
    val toCheck = fleet.holdings().count { it.amber }
    val behind = fleet.behind()
    if (behind.isNotEmpty()) {
        // A build older than the first self-updating one has no "Check for
        // updates" to be sent to; name those, so the parent sideloads once
        // instead of hunting for a button that build does not have.
        val cannotSelfUpdate = behind
            .filter { d -> (fleet.lastAnswer[d.key]?.versionCode ?: Int.MAX_VALUE) < Updater.FIRST_SELF_UPDATING_VERSION_CODE }
            .map { it.name }
        UpdateBanner(behind.size, cannotSelfUpdate)
        Spacer(Modifier.height(16.dp))
    }
    // The hub, on its own: Update now cannot reach a container, and a walk
    // with an APK is the wrong remedy. A person updates it where it runs.
    fleet.hubBehind()?.versionText()?.let { hubVersion ->
        HubBehindBanner(hubVersion)
        Spacer(Modifier.height(16.dp))
    }

    // "Devices ⟳ · 5 paired": the label carries the check-again control, and
    // the count sits where a value would. The ⟳ is teal here and grey on the
    // rows — this one checks every device, so it is the section's action.
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            "Devices",
            // The same spelling of the section label as SectionTitle, which
            // every other group on this page is titled with.
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 12.5.sp,
                lineHeight = 14.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Medium
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp)
        )
        RefreshButton(
            busy = fleet.checking,
            contentDescription = "Check every device now",
            tint = MaterialTheme.colorScheme.primary,
            onClick = { fleet.checkNow(onSyncNow) }
        )
        Spacer(Modifier.weight(1f))
        Text(
            "${fleet.devices.size} paired",
            fontSize = 11.5.sp,
            color = SettingsPlaceholder,
            modifier = Modifier.padding(end = if (asking > 0) 0.dp else 4.dp)
        )
        // Where the parent already looks: a request used to be visible only
        // on the one television's page it was made to.
        if (asking > 0) Text(
            " · $asking asking to manage",
            fontSize = 11.5.sp,
            color = WarningAmber,
            modifier = Modifier.padding(end = 4.dp)
        )
    }
    Spacer(Modifier.height(8.dp))
    // What a Disconnect did, said once it has finished: its dialog is gone
    // by then, and "told 2 of 3" is the part a parent acts on.
    fleet.notice?.let { notice ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)) {
            Text(
                notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            CompactButton(onClick = { fleet.notice = null }) { Text("Got it") }
        }
    }

    SettingsCard(padded = false) {
        // The hub first, whether or not there is one: the row is how a parent
        // finds out a hub is possible, and where the card that sets it up
        // went (it used to be the heaviest thing on this page).
        val hub = fleet.hub
        if (hub != null) {
            val (line, amber) = rowStatusLine(hub, fleet, localHash, localSecretlessHash, localSyncHash)
            DeviceRow(
                name = hub.name, badge = "HUB",
                // The hub's identity token arrives on /status and backfills
                // PairedDevice.id; when the master slot names it, say so here
                // like the phone rows do.
                status = listOfNotNull(
                    // The same phrase the phone rows use: one wording for one
                    // slot, whichever device holds it.
                    if (hub.id != null && hub.id == masterToken) "Search-index master" else null,
                    line
                ).joinToString(" · "),
                amber = amber,
                dot = fleet.hubBehind() != null,
                refreshing = fleet.syncStates[hub.key] is DeviceSync.Checking,
                onRefresh = { fleet.refresh(hub) },
                onClick = { onOpenDevice(hub) }
            )
        } else {
            DeviceRow(
                name = "A hub you run", badge = null,
                status = "Optional · not connected", amber = false,
                dot = false, refreshing = false, onRefresh = null, onClick = onOpenHub
            )
        }
        SettingsDivider()

        // This phone. Nothing to reach over the LAN, so no ⟳: the version and
        // the master mark are facts it holds itself.
        DeviceRow(
            name = pairingStore.myName(),
            badge = "PARENT · THIS DEVICE",
            status = listOfNotNull(
                if (masterToken == fleet.myToken.value) "Search-index master" else null,
                "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                if (toCheck > 0) "$toCheck to check" else null
            ).joinToString(" · "),
            amber = toCheck > 0, dot = false, refreshing = false, onRefresh = null,
            onClick = onOpenThisPhone
        )

        // Co-parents, as the TVs report them. They appear once a sweep has
        // asked, which is honest: this phone has no other way to know.
        fleet.otherParents().forEach { parent ->
            SettingsDivider()
            DeviceRow(
                name = parent.name,
                badge = "PARENT",
                status = listOfNotNull(
                    if (parent.token == masterToken) "Search-index master" else null,
                    "Manages " + parent.manages.joinToString(", ") { it.name }
                ).joinToString(" · "),
                amber = false, dot = false, refreshing = false, onRefresh = null,
                onClick = { onOpenParent(parent) }
            )
        }

        fleet.kidDevices.forEach { device ->
            SettingsDivider()
            val (line, amber) = rowStatusLine(device, fleet, localHash, localSecretlessHash, localSyncHash)
            val last = fleet.lastAnswer[device.key]
            DeviceRow(
                name = device.name,
                badge = kindBadge(last?.kind),
                status = line, amber = amber,
                dot = last?.behind(isHub = false) == true,
                refreshing = fleet.syncStates[device.key] is DeviceSync.Checking,
                onRefresh = { fleet.refresh(device) },
                onClick = { onOpenDevice(device) },
                // Only while it answers: a switched-off TV's last list is not
                // a request anyone can approve right now.
                asking = fleet.syncStates[device.key] is DeviceSync.Reachable &&
                    fleet.pendingByDevice[device.key].orEmpty().isNotEmpty()
            )
        }

        SettingsDivider()
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .tvFocusHighlight()
                .clickable(onClick = onAddDevice)
                .heightIn(min = 52.dp)
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Icon(
                Icons.Filled.Add, contentDescription = null,
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp)
            )
            Text(
                "Add a device",
                fontSize = 14.5.sp,
                lineHeight = 19.sp,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    Text(
        fleet.lastChecked?.let { "Last checked ${changeAge(it) ?: "just now"}" }
            ?: "Checks every few minutes on its own.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp)
    )
}

/**
 * "What this phone holds", on the This phone page: one row per device with
 * this phone's standing on it ([holdings]), amber where a parent should act,
 * each opening that device's page. A card, not a `*Section`: it is not a
 * settings group (guard 2 would ask SettingsSurface to declare one).
 */
@Composable
internal fun HoldingsCard(fleet: DeviceFleet, onOpen: (PairedDevice) -> Unit) {
    val held = fleet.holdings()
    SettingsCard(padded = held.isEmpty()) {
        if (held.isEmpty()) {
            Text(
                "Nothing yet. Pair a TV or join a hub under Devices & sync.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else Column(Modifier.padding(horizontal = 16.dp)) {
            held.forEachIndexed { i, h ->
                if (i > 0) SettingsDivider()
                ValueRow(
                    h.device.name,
                    summary = h.line,
                    onClick = { onOpen(h.device) },
                    summaryColor = if (h.amber) WarningAmber else null
                )
            }
        }
    }
}

/**
 * "2 devices behind on updates", over the version they are behind.
 *
 * Still no "Update all", which the design draws here: a phone can make a
 * device fetch the release and put up its install prompt, but Android hands
 * the APK to its own installer, which asks the person standing in front of
 * that device — and no LAN route can press that button for them. So the ask
 * stays one device at a time, on the page that row opens.
 */
@Composable
private fun UpdateBanner(count: Int, cannotSelfUpdate: List<String>) {
    Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
        color = WarningAmberSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, WarningAmberBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp)) {
            Text(
                "$count ${if (count == 1) "device" else "devices"} behind on updates",
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                color = WarningAmber
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "Latest is ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // Only for builds with no update check at all: those need the walk
            // to the device, and nothing else on this screen says so.
            installByHandText(cannotSelfUpdate, BuildConfig.VERSION_NAME)?.let {
                Text(
                    it,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

/**
 * "The hub is behind this phone", over what that can cost and the one fix.
 * Not part of [UpdateBanner]: its remedies (Update now, an APK by hand)
 * cannot reach a container, and its count is of kid devices.
 */
@Composable
private fun HubBehindBanner(hubVersion: String) {
    Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
        color = WarningAmberSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, WarningAmberBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 11.dp)) {
            Text(
                "The hub is behind this phone",
                fontSize = 13.5.sp,
                lineHeight = 18.sp,
                color = WarningAmber
            )
            Spacer(Modifier.height(2.dp))
            Text(
                hubBehindText(hubVersion),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * ⟳ with a spinner while the read is in flight, so a tap is seen to do
 * something. [size] never goes below 32dp — the design's targets bottom out
 * there and a smaller one is a miss on a phone and unreachable on a TV.
 */
@Composable
private fun RefreshButton(
    busy: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    size: androidx.compose.ui.unit.Dp = 32.dp,
    icon: androidx.compose.ui.unit.Dp = 16.dp,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    IconButton(
        onClick = onClick,
        enabled = !busy,
        modifier = Modifier.size(size).tvFocusHighlight()
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(icon), strokeWidth = 2.dp)
        else Icon(
            androidx.compose.material.icons.Icons.Filled.Refresh,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(icon)
        )
    }
}

/**
 * "HUB", "PARENT · THIS DEVICE", "TV": the small caps tag beside a name.
 *
 * Coloured by what the device is, not decorated: the hub is the household's
 * server (success green), a parent device is the one that can change things
 * (the destructive red, which is this palette's "you" colour), and a kid
 * device is neutral. Matched on the prefix so "PARENT · THIS DEVICE" reads
 * as a parent without a second branch. [ASKS_TO_MANAGE] is the one tag about
 * a state rather than a kind, so it is the one in amber: a phone is waiting
 * on this parent's answer.
 */
@Composable
private fun DeviceBadge(text: String) {
    val fill: Color
    val ink: Color
    // The design's own fills (Theme.kt), not tints derived from Material's
    // roles: PARENT was borrowing colorScheme.error, so this phone announced
    // itself in the colour the rest of the app uses for something broken.
    when {
        text.startsWith("HUB") -> {
            ink = SettingsSuccess; fill = ChipHubSurface
        }
        text.startsWith("PARENT") -> {
            ink = ChipParentText; fill = ChipParentSurface
        }
        text == ASKS_TO_MANAGE -> {
            ink = WarningAmber; fill = ChipNeutralSurface
        }
        else -> {
            ink = SettingsTextTertiary; fill = ChipNeutralSurface
        }
    }
    Text(
        text,
        fontSize = 9.5.sp,
        lineHeight = 15.sp,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
        letterSpacing = 0.57.sp,
        color = ink,
        maxLines = 1,
        modifier = Modifier
            .background(fill, androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp)
    )
}

/** The tag on a television's row while a phone is asking to manage it. */
private const val ASKS_TO_MANAGE = "ASKS TO MANAGE"

/**
 * One device: name + badge, status line, amber dot when behind, ⟳, chevron.
 *
 * Two lines and nothing else. A behind device says so in its status line and
 * carries the dot; the ask that fixes it lives on the page this row opens,
 * where there is room for the answer it comes back with. The same goes for
 * [asking]: the row says a phone is asking, and the device's page approves.
 */
@Composable
private fun DeviceRow(
    name: String,
    badge: String?,
    status: String,
    amber: Boolean,
    dot: Boolean,
    refreshing: Boolean,
    onRefresh: (() -> Unit)?,
    onClick: () -> Unit,
    asking: Boolean = false
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusHighlight()
            .clickable(onClick = onClick)
            .heightIn(min = 62.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontSize = 14.5.sp, lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (badge != null) {
                    Spacer(Modifier.width(7.dp))
                    DeviceBadge(badge)
                }
                if (asking) {
                    Spacer(Modifier.width(7.dp))
                    DeviceBadge(ASKS_TO_MANAGE)
                }
            }
            Spacer(Modifier.height(3.dp))
            Text(
                status,
                fontSize = 12.sp, lineHeight = 17.sp,
                color = if (amber) WarningAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (dot) Box(
            Modifier
                .size(7.dp)
                .background(WarningAmber, androidx.compose.foundation.shape.CircleShape)
        )
        if (onRefresh != null) {
            RefreshButton(busy = refreshing, contentDescription = "Check $name now", onClick = onRefresh)
        }
        Icon(
            YosemiteIcons.ChevronRight, contentDescription = null,
            tint = SettingsPlaceholder,
            modifier = Modifier.size(17.dp)
        )
    }
}

/** "Watching as" chips: Shared or one kid — for this phone and each device. */
@Composable
internal fun WatchingAsRow(
    label: String,
    deviceToken: PairingToken?,
    profiles: List<io.yosemitekids.app.data.Profile>,
    deviceProfiles: Map<PairingToken, String>,
    onAssign: (PairingToken, String?) -> Unit
) {
    if (profiles.size < 2) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.horizontalScroll(rememberScrollState())
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 6.dp)
        )
        if (deviceToken == null) {
            Text(
                "device must be online to set this",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@Row
        }
        val assigned = deviceProfiles[deviceToken]
        FilterChip(
            modifier = Modifier.tvFocusHighlight(),
            selected = assigned == null,
            onClick = { onAssign(deviceToken, null) },
            label = { Text("Shared") }
        )
        profiles.forEach { p ->
            Spacer(Modifier.width(4.dp))
            FilterChip(
                modifier = Modifier.tvFocusHighlight(),
                selected = assigned == p.id,
                onClick = { onAssign(deviceToken, p.id) },
                label = { Text(p.name) }
            )
        }
    }
}

/**
 * One device's own page: its sync state and the actions on it. Everything
 * the old per-device card carried, one tap in — Push/Pull, Stats, rename,
 * who watches on it, which parents manage it, and Unpair.
 *
 * For the hub the same page carries [HubSection] in place of the kid-device
 * parts, so "Connect my TVs" is still reachable — behind the hub's row, not
 * on top of every other device.
 */
@Composable
internal fun DevicePage(
    fleet: DeviceFleet,
    device: PairedDevice,
    pairingStore: PairingStore,
    configStore: ConfigStore,
    profiles: List<io.yosemitekids.app.data.Profile>,
    deviceProfiles: Map<PairingToken, String>,
    /** Which screens are turned off, by device token. See `Whitelist.devicePaused`. */
    devicePaused: Map<PairingToken, Long>,
    localHash: String,
    localSecretlessHash: String,
    localSyncHash: String,
    /** Saves the form's current state to disk and returns its JSON — what Push sends. */
    saveCurrent: () -> String,
    /** Assign a device (by its own token) to a kid; null = shared (picker). */
    onAssign: (PairingToken, String?) -> Unit,
    /**
     * Turn watching off on one device (by its own token) until that instant;
     * null resumes it. [PAUSE_UNTIL_RESUMED] for "until a grown-up says so".
     */
    onPauseDevice: (PairingToken, Long?) -> Unit,
    masterToken: String?,
    /** Promote an admin phone to master (it takes over indexing). */
    onMakeMaster: (String) -> Unit,
    onOpenStats: (PairedDevice) -> Unit,
    onConfigReplaced: () -> Unit,
    /** The hub joined or left, or the device was unpaired: the caller re-reads. */
    onFleetChanged: () -> Unit
) {
    val scope = rememberCoroutineScope()
    /** A revoke awaiting confirmation: (adminName, adminToken). */
    var pendingRevoke by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingPull by remember { mutableStateOf(false) }
    var pendingUnpair by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var pullMessage by remember { mutableStateOf<String?>(null) }

    val expected = expectedHash(device, localHash, localSecretlessHash)
    val sync = fleet.syncStates[device.key]
    val last = fleet.lastAnswer[device.key]
    val inSync = (sync as? DeviceSync.Reachable)?.matches(device, expected, localSyncHash)

    pendingRevoke?.let { (adminName, adminToken) ->
        RevokeDialog(
            device = device, adminName = adminName,
            onConfirm = {
                pendingRevoke = null
                scope.launch { LanClient.revokeAdmin(device, adminToken); fleet.refreshOne(device) }
            },
            onDismiss = { pendingRevoke = null }
        )
    }
    if (pendingPull) {
        PullDialog(
            device = device, configStore = configStore,
            onCopied = { message ->
                pullMessage = message
                onConfigReplaced()
                fleet.checkAll()
            },
            onDismiss = { pendingPull = false }
        )
    }
    if (pendingUnpair) {
        // Both tell the device before this phone forgets it: otherwise it
        // keeps this phone approved (or, for the hub, enrolled and served
        // the API key) for ever, list or no list.
        if (device.isHub) {
            DisconnectHubDialog(
                fleet, pairingStore, device,
                onDismiss = { pendingUnpair = false },
                onDone = { pendingUnpair = false; fleet.reload(); onFleetChanged() }
            )
        } else {
            UnpairDialog(
                device, fleet, pairingStore,
                onGone = { pendingUnpair = false; onFleetChanged() },
                onDismiss = { pendingUnpair = false }
            )
        }
    }
    if (renaming) {
        var name by remember { mutableStateOf(device.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename device") },
            text = {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    singleLine = true, label = { Text("Name") }
                )
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank(),
                    onClick = {
                        // Display name only — pairing identity stays device.key.
                        pairingStore.renamePaired(device.key, name.trim())
                        fleet.reload()
                        renaming = false
                    }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } }
        )
    }

    SettingsCard {
        Text(
            when (sync) {
                is DeviceSync.Checking, null -> "Checking…"
                is DeviceSync.Offline -> "Offline — open Yosemite Kids on it, on home Wi-Fi"
                // It answered and refused: waiting fixes nothing, so the line
                // says what does. For the hub that is the hub card further
                // down this page, which rejoins in place.
                is DeviceSync.Revoked ->
                    if (device.isHub) "The hub no longer knows this phone — rejoin it below"
                    else "${device.name} no longer trusts this phone — scan its QR again"
                is DeviceSync.Reachable ->
                    if (inSync == true) "In sync ✓" else "Out of sync — #${sync.hash} on device"
            },
            color = when {
                sync is DeviceSync.Reachable && inSync == true -> StatusOkGreen
                sync is DeviceSync.Reachable || sync is DeviceSync.Offline || sync is DeviceSync.Revoked -> StatusAmber
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold
        )
        if (sync is DeviceSync.Revoked && !device.isHub) Text(
            "If another parent manages it, they approve the request on their phone.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val facts = listOfNotNull(
            last?.let { l ->
                l.versionText()?.let { v ->
                    "Running $v" + if (l.behind(device.isHub)) " · behind this phone's ${BuildConfig.VERSION_NAME}" else ""
                }
            },
            fleet.lastSeen[device.key]?.let { changeAge(it) }?.let { "Last answered $it" }
        )
        if (facts.isNotEmpty()) Text(
            facts.joinToString("\n"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // Where the install actually happens, in plain words: the phone can
        // bring the prompt up, and only a person at the device can accept it.
        // Not for the hub: no APK reaches a container, and the hub card under
        // "Hub setup" below says what its build costs and how to update it.
        if (!device.isHub && last?.behind(isHub = false) == true) Text(
            if (last.canBeAskedToUpdate())
                "Update now has it fetch the latest release and put up its install " +
                    "prompt. Someone at ${device.name} still confirms the install on its " +
                    "own screen — nothing on this phone can press that for them."
            else installByHandText(listOf(device.name), BuildConfig.VERSION_NAME).orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.horizontalScroll(rememberScrollState())
        ) {
            if (fleet.canAskToUpdate(device)) {
                val busy = device.key in fleet.updating
                Button(
                    modifier = Modifier.tvFocusHighlight(),
                    enabled = !busy,
                    onClick = { fleet.updateNow(device) }
                ) { Text(if (busy) "Updating…" else "Update now") }
                Spacer(Modifier.width(4.dp))
            }
            if (sync is DeviceSync.Reachable && (inSync != true || sync.syncV == null)) {
                Button(modifier = Modifier.tvFocusHighlight(), onClick = {
                    // Push = "make the device match this screen": saves the
                    // form (unsaved edits included), then overwrites the device.
                    scope.launch {
                        fleet.pushMessage = fleet.pushMessage + (device.key to "Pushing…")
                        val json = withContext(kotlinx.coroutines.Dispatchers.IO) { saveCurrent() }
                        val sent = LanClient.pushConfig(device, json)
                        // Re-read the device rather than trusting the 200:
                        // "it saved and now matches" and "it saved but still
                        // reports something else" are different problems and
                        // only the second one needs explaining.
                        val after = fleet.refreshOne(device)
                        // Judged against what was just written, not against
                        // the values this composition was drawn with. The
                        // save above minted this phone's stamps, so the
                        // composition-time syncHash is one save behind, and
                        // every Push carrying an unsaved edit read "still
                        // holds different settings" while the tile, a
                        // recomposition later, said in sync.
                        val (expectedNow, syncNow) = withContext(kotlinx.coroutines.Dispatchers.IO) {
                            expectedAfterPush(device, json) to configStore.syncHash()
                        }
                        fleet.pushMessage = fleet.pushMessage + (device.key to when {
                            !sent ->
                                "Push failed — ${device.name} didn't answer. " +
                                    "Is it awake and on this Wi-Fi?"
                            after == null ->
                                "Sent, but ${device.name} stopped answering — check it arrived."
                            // Through matches(), not a second copy of its rule.
                            after.matches(device, expectedNow, syncNow) -> "Pushed ✓"
                            // The device took the config and still disagrees;
                            // stillDiffersText says which of the two causes,
                            // from the answer refreshOne just read.
                            else -> stillDiffersText(device, fleet.lastAnswer[device.key])
                        })
                    }
                }) { Text("Push") }
                Spacer(Modifier.width(4.dp))
                // The reverse direction: adopt the device's settings — the
                // recovery path when this phone was reinstalled and the
                // device still holds the family's blocks/safe-list.
                CompactButton(onClick = { pendingPull = true }) { Text("Pull") }
                Spacer(Modifier.width(4.dp))
            }
            CompactButton(
                enabled = sync !is DeviceSync.Checking,
                onClick = { fleet.refresh(device) }
            ) { Text("Check again") }
        }
        fleet.pushMessage[device.key]?.let { msg ->
            Text(
                msg,
                style = MaterialTheme.typography.bodySmall,
                color = if (msg.startsWith("Pushed")) StatusOkGreen else MaterialTheme.colorScheme.primary
            )
        }
        pullMessage?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        fleet.updateMessage[device.key]?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary)
        }
    }

    if (device.isHub) {
        SectionTitle("Hub setup")
        // Not removable here: the Disconnect row under "This entry" below
        // already is, and the same action twice on one page reads as two.
        HubSection(pairingStore, fleet, onFleetChanged = { fleet.reload(); onFleetChanged() })
    } else {
        SectionTitle("On this device")
        SettingsCard(padded = false) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                ValueRow(
                    "Stats", "What's been watched on it",
                    onClick = { onOpenStats(device) }
                )
                // A phone can be a kid's own device too — dedicate it and it
                // never asks who's watching.
                if (profiles.size >= 2) {
                    SettingsDivider()
                    Spacer(Modifier.height(8.dp))
                    WatchingAsRow(
                        "Watching:", last?.deviceId, profiles, deviceProfiles, onAssign
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
            // Outside the profiles check above: a one-kid household still wants
            // the lounge television off at dinner, and that has nothing to do
            // with how many children are in the config.
            //
            // Keyed by the token the device REPORTS, like the row above it, so
            // it needs a device that has answered at least once. That is the
            // same constraint "Watching:" already has and it is said the same
            // way — and a device nobody can reach is not playing anything.
            SettingsDivider()
            val myToken = last?.deviceId
            if (myToken == null) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        "Turn off watching here",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Device must be online to set this",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                PauseTodayRow(
                    pausedUntil = devicePaused[myToken],
                    who = SettingsLines.PauseFor.Device(device.name),
                    onChanged = { until -> onPauseDevice(myToken, until) }
                )
            }
        }

        // Admin phones approved on this device (revocable, except this phone).
        val admins = fleet.adminsByDevice[device.key].orEmpty()
        val pending = fleet.pendingByDevice[device.key].orEmpty()
        if (admins.isNotEmpty() || pending.isNotEmpty()) {
            SectionTitle("Parents who manage it")
            SettingsCard {
                // Before the trap, not after it: a sole admin cannot hand the
                // TV back (/admin-leave answers 409), so losing this phone
                // would leave it needing a reinstall.
                if (admins.isNotEmpty() && admins.all { (_, token) -> token == fleet.myToken.value }) Text(
                    "Only this phone manages ${device.name}. Scan its QR with a second phone " +
                        "and approve it here, so losing this one doesn't lock you out.",
                    style = MaterialTheme.typography.bodySmall,
                    color = WarningAmber
                )
                admins.forEach { (adminName, adminToken) ->
                    val isThisPhone = adminToken == fleet.myToken.value
                    val isMaster = adminToken == masterToken
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            adminName +
                                (if (isMaster) "  ★ master" else "") +
                                (if (isThisPhone) "  (this phone)" else ""),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isMaster) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        // Not while a hub holds the slot: it would reclaim on its
                        // next tick (an armed hub outranks a phone), and the button
                        // would read as broken. The hub steps aside on its own when
                        // it has been off for a day.
                        if (!isMaster && !io.yosemitekids.app.data.MasterToken.isHub(masterToken)) {
                            CompactButton(onClick = { onMakeMaster(adminToken) }) { Text("Make master") }
                        }
                        if (!isThisPhone) {
                            CompactButton(onClick = { pendingRevoke = adminName to adminToken }) {
                                Text("Remove")
                            }
                        }
                    }
                }
                // New phones asking to become admins for this device.
                pending.forEach { (reqName, reqToken) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "“$reqName” asks to manage ${device.name}",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Button(modifier = Modifier.tvFocusHighlight(), onClick = {
                            scope.launch { LanClient.approveRequest(device, reqToken); fleet.refreshOne(device) }
                        }) { Text("Approve") }
                        Spacer(Modifier.width(4.dp))
                        CompactButton(onClick = {
                            scope.launch { LanClient.denyRequest(device, reqToken); fleet.refreshOne(device) }
                        }) { Text("Deny") }
                    }
                }
            }
        }
    }

    SectionTitle("This entry")
    SettingsCard(padded = false) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            ValueRow("Name", value = device.name, onClick = { renaming = true })
            SettingsDivider()
            ValueRow(
                if (device.isHub) "Disconnect from this hub" else "Unpair",
                summary = if (device.isHub) "This phone stops syncing with it"
                else "This phone stops managing it",
                onClick = { pendingUnpair = true }
            )
        }
    }
}

/**
 * A co-parent's page: which devices they manage, and the two things this
 * phone can do about that — make them the search-index master, or remove
 * them from a device. A co-parent is not a paired device (the two phones
 * only meet on a TV's admin list), so this is per device by construction.
 */
@Composable
internal fun ParentPage(
    fleet: DeviceFleet,
    parent: DeviceFleet.Parent,
    masterToken: String?,
    onMakeMaster: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var pendingRevoke by remember { mutableStateOf<PairedDevice?>(null) }
    pendingRevoke?.let { device ->
        RevokeDialog(
            device = device, adminName = parent.name,
            onConfirm = {
                pendingRevoke = null
                scope.launch { LanClient.revokeAdmin(device, parent.token); fleet.refreshOne(device) }
            },
            onDismiss = { pendingRevoke = null }
        )
    }
    SettingsCard {
        val hubHoldsIt = io.yosemitekids.app.data.MasterToken.isHub(masterToken)
        Text(
            when {
                parent.token == masterToken -> "Search-index master — their phone builds the index every device searches."
                hubHoldsIt -> "A parent's phone, approved on the devices below. The hub builds the search index; a phone takes over only if the hub is off for a day."
                else -> "A parent's phone, approved on the devices below."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (parent.token != masterToken && !hubHoldsIt) {
            CompactButton(onClick = { onMakeMaster(parent.token) }) { Text("Make search-index master") }
        }
    }
    SectionTitle("Manages")
    SettingsCard(padded = false) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            parent.manages.forEachIndexed { i, device ->
                if (i > 0) SettingsDivider()
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                    Text(device.name, modifier = Modifier.weight(1f))
                    CompactButton(onClick = { pendingRevoke = device }) { Text("Remove") }
                }
            }
        }
    }
}

@Composable
private fun RevokeDialog(
    device: PairedDevice,
    adminName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove \"$adminName\" from ${device.name}?") },
        text = {
            Text(
                "That phone will no longer be able to manage ${device.name}. " +
                    "It can re-pair later, but will need approval again."
            )
        },
        confirmButton = { Button(onClick = onConfirm) { Text("Remove") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * What an unpair does next, from what the television said to `/admin-leave`.
 * Pure, so a JVM test pins that a 409 keeps the device: the phone used to
 * forget a TV whose only admin it was, and that TV, its approved list no
 * longer empty, could never be claimed again.
 */
internal enum class UnpairStep {
    /** It let go of this phone, or already had: forget it here. */
    FORGET,

    /** This phone is its only admin: keep it, and say how to get out. */
    LAST_ADMIN,

    /** Nothing answered, so it still lists this phone: ask before forgetting. */
    NO_ANSWER,

    /** A build too old for the route, so it still lists this phone: ask before forgetting. */
    TOO_OLD
}

internal fun unpairStep(answer: LanClient.LeaveAnswer): UnpairStep = when (answer) {
    LanClient.LeaveAnswer.LEFT, LanClient.LeaveAnswer.ALREADY_GONE -> UnpairStep.FORGET
    LanClient.LeaveAnswer.LAST_ADMIN -> UnpairStep.LAST_ADMIN
    LanClient.LeaveAnswer.NO_ROUTE -> UnpairStep.TOO_OLD
    LanClient.LeaveAnswer.UNREACHABLE -> UnpairStep.NO_ANSWER
}

/**
 * Unpair a television: ask, tell it, and only then forget it here.
 *
 * What the TV answers decides what is honest to do next ([unpairStep]). A
 * 409 means this phone is its only admin, and forgetting it anyway was the
 * trap: the TV kept a non-empty approved list, so the first-admin bootstrap
 * could never fire again, and a reinstalled phone landed in pending with
 * nobody to approve it. A TV that does not answer still lists this phone,
 * so forgetting it is offered rather than done.
 *
 * Not dismissable while the TV is being told: the answer decides whether
 * the device stays, and a dialog dismissed mid-call would leave that to
 * chance. The call is bounded by the LAN client's timeouts.
 */
@Composable
private fun UnpairDialog(
    device: PairedDevice,
    fleet: DeviceFleet,
    pairingStore: PairingStore,
    onGone: () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var telling by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf<UnpairStep?>(null) }
    // Prefs off the main thread; the list is re-read on it.
    fun forget() {
        scope.launch {
            withContext(kotlinx.coroutines.Dispatchers.IO) { pairingStore.removePaired(device.key) }
            fleet.reload()
            onGone()
        }
    }
    when (step) {
        null -> AlertDialog(
            onDismissRequest = { if (!telling) onDismiss() },
            title = { Text("Unpair ${device.name}?") },
            text = {
                if (telling) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Telling ${device.name}…")
                } else Text(
                    "This phone stops managing it. Its settings stay as they are, and " +
                        "it can be paired again from its own screen."
                )
            },
            confirmButton = {
                Button(enabled = !telling, onClick = {
                    telling = true
                    scope.launch {
                        val next = unpairStep(LanClient.leave(device))
                        // A FORGET keeps the spinner up until the dialog goes,
                        // so the question never flashes back with its buttons.
                        if (next == UnpairStep.FORGET) forget() else { telling = false; step = next }
                    }
                }) { Text("Unpair") }
            },
            dismissButton = { TextButton(enabled = !telling, onClick = onDismiss) { Text("Cancel") } }
        )
        UnpairStep.LAST_ADMIN -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("${device.name} needs another parent first") },
            text = {
                Text(
                    "This phone is the only one that manages ${device.name}, so it can't let go: " +
                        "nobody could manage it after. Scan its QR with the other phone, approve " +
                        "that phone here, then unpair. Or reinstall Yosemite Kids on ${device.name} " +
                        "to start over."
                )
            },
            confirmButton = { Button(onClick = onDismiss) { Text("OK") } }
        )
        UnpairStep.NO_ANSWER, UnpairStep.TOO_OLD -> AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(
                    if (step == UnpairStep.TOO_OLD) "${device.name} can't let go by itself"
                    else "${device.name} didn't answer"
                )
            },
            text = {
                Text(
                    (if (step == UnpairStep.TOO_OLD) "Its build is too old to drop this phone when asked, so it"
                    else "It") +
                        " still lists this phone as one that manages it. Forget it here anyway? " +
                        "Scanning its QR from this phone brings it back."
                )
            },
            confirmButton = { Button(onClick = { forget() }) { Text("Forget it anyway") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Keep it") } }
        )
        // Never held: a FORGET runs forget() instead of becoming a step.
        UnpairStep.FORGET -> Unit
    }
}

/**
 * Copy a device's settings onto this phone, having first shown what that
 * discards.
 *
 * Fetched before the parent decides rather than after. A Pull replaces
 * everything on this phone, and until now it did so blind — the parent had
 * no way to see which of their own edits they were discarding. Fetching
 * here also means Copy writes the exact bytes the diff described, instead
 * of re-fetching a config that may have moved in the seconds since.
 */
@Composable
private fun PullDialog(
    device: PairedDevice,
    configStore: ConfigStore,
    onCopied: (message: String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var fetched by remember(device.key) { mutableStateOf<String?>(null) }
    var unreachable by remember(device.key) { mutableStateOf(false) }
    var diff by remember(device.key) {
        mutableStateOf<List<io.yosemitekids.app.data.ConfigMerge.Change>?>(null)
    }
    LaunchedEffect(device.key) {
        val remote = withContext(kotlinx.coroutines.Dispatchers.IO) { LanClient.fetchConfig(device) }
        if (remote == null) {
            unreachable = true
            return@LaunchedEffect
        }
        diff = withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                io.yosemitekids.app.data.ConfigMerge.describe(
                    configStore.load(), ConfigJson.fromJson(remote)
                )
            }.getOrNull()
        }
        fetched = remote
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Copy settings from ${device.name}?") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                when {
                    unreachable -> Text(
                        "Couldn't reach ${device.name}. Is it switched on and on home Wi-Fi?"
                    )
                    fetched == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Checking what's on ${device.name}…")
                    }
                    diff.isNullOrEmpty() -> Text(
                        if (diff == null)
                            "${device.name} sent settings this phone couldn't read. " +
                                "Copying is still possible, but check the result afterwards."
                        else "${device.name} already has the same settings as this phone. " +
                            "Copying changes nothing."
                    )
                    else -> {
                        Text("Copying from ${device.name} will:")
                        // Capped, and honest about the cap: an unbounded
                        // list in a dialog is scrolled past, not read.
                        diff.orEmpty().take(PULL_DIFF_MAX).forEach {
                            Text("•  ${it.text}", style = MaterialTheme.typography.bodySmall)
                        }
                        val extra = diff.orEmpty().size - PULL_DIFF_MAX
                        if (extra > 0) {
                            Text(
                                "…and $extra more change${if (extra == 1) "" else "s"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (!unreachable) {
                    Text(
                        "Everything on this phone is replaced by what's on ${device.name}. " +
                            "Any unsaved edits on this screen are discarded.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            if (!unreachable) {
                Button(
                    enabled = fetched != null,
                    onClick = {
                        val remote = fetched ?: return@Button
                        onDismiss()
                        scope.launch {
                            val message = if (configStore.saveRaw(remote)) {
                                "Copied ${device.name}'s settings to this phone ✓"
                            } else "Couldn't copy from ${device.name} — it sent something unreadable"
                            onCopied(message)
                        }
                    }
                ) { Text("Copy") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(if (unreachable) "Close" else "Cancel") }
        }
    )
}

/**
 * Behind "+ Add a device": how a TV or tablet is paired, and the two other
 * ways in — a hub, and the no-TV household whose kid device is the phone in
 * hand.
 */
@Composable
internal fun AddDevicePage(
    fleet: DeviceFleet,
    pairingStore: PairingStore,
    onOpenHub: () -> Unit,
    /** The parent confirmed this very device belongs to a kid (no-TV household). */
    onBecameKidDevice: () -> Unit
) {
    SectionTitle("A TV or tablet")
    SettingsCard {
        Text(
            // Numbered, because it is a procedure across two devices and the
            // old single sentence read as one instruction when it is three.
            // The scan itself uses the phone's ordinary camera app — the QR is
            // a yosemitekids:// link — so there is nothing to tap here, and saying
            // that plainly beats a parent hunting for a scan button.
            "1.  On the TV or tablet, open Yosemite Kids → Settings.\n" +
                "2.  Choose \"Pair with a parent phone\". A QR code appears.\n" +
                "3.  Point this phone's normal camera at it and tap the link.\n\n" +
                "The TV's screen says when it is waiting, when this phone has " +
                "asked, and when you are done.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (fleet.hub == null) {
        SectionTitle("A hub you run")
        SettingsCard(padded = false) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                ValueRow(
                    "Connect a hub",
                    "Optional · a NAS or Pi that stays on, so two parents stay in step",
                    onClick = onOpenHub
                )
            }
        }
    }
    // No-TV household bootstrap: the device in hand IS the kid's. Without
    // this there is no way in — the pairing QR only shows on a device that
    // already knows it's a kid's, and nothing else can make it one. Offered
    // only while this device administers nobody; a phone with kid devices
    // is unambiguously the parent's.
    if (fleet.kidDevices.isEmpty()) {
        var confirmDedicate by remember { mutableStateOf(false) }
        SectionTitle("No TV?")
        SettingsCard {
            Text(
                "If this phone or tablet is the one your kid will use, it can be " +
                    "their device instead of yours.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            CompactButton(onClick = { confirmDedicate = true }) {
                Text("This device is my kid's…")
            }
        }
        if (confirmDedicate) {
            AlertDialog(
                onDismissRequest = { confirmDedicate = false },
                title = { Text("Hand this device to a kid?") },
                text = {
                    Text(
                        "These parent settings will be replaced by a pairing QR " +
                            "code — scan it with a parent's phone to manage this " +
                            "device from there, just like a TV.\n\n" +
                            "This is permanent: the only way to make it a " +
                            "parent device again is reinstalling the app."
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        pairingStore.dedicateAsKid()
                        confirmDedicate = false
                        onBecameKidDevice()
                    }) { Text("Make it a kid's device") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDedicate = false }) { Text("Cancel") }
                }
            )
        }
    }
}

// --- Advanced: URL lists (power users) --------------------------------------
// --- App / updates ----------------------------------------------------------

@Composable
internal fun UpdateSection(tv: Boolean = false, onUpdateFound: () -> Unit = {}) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val updater = remember { Updater(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var update by remember { mutableStateOf<Updater.UpdateInfo?>(null) }
    /**
     * What the button says once a manual check has come back clean: the answer
     * belongs on the control that asked the question. Only [checkNow] sets it,
     * never the check that runs on open — arriving at the page and being told
     * "Up to date" would claim the parent asked something they did not.
     */
    var settled by remember { mutableStateOf<String?>(null) }

    // Check the moment the screen opens — the parent shouldn't need to know
    // there's a button to press to find out. Offline falls back to the cached
    // answer from the daily launch check, so the Install offer still shows.
    LaunchedEffect(Unit) {
        busy = true
        val found = updater.check() ?: updater.pending()
        update = found
        if (found != null) {
            // On TV the button itself names the version, so the status line is
            // free to carry the thing a remote user actually needs told.
            message = if (tv) "Press OK on the remote to install"
            else "Version ${found.versionName} is available"
            onUpdateFound()
        }
        busy = false
    }

    /** The manual check, phone only — see the note on the button that runs it. */
    fun checkNow() {
        scope.launch {
            busy = true
            // The button says "Checking…" on its own; a second copy of the
            // word under it is not a second piece of news.
            message = null
            settled = null
            val found = updater.check()
            update = found
            when {
                // Not "Up to date". UPDATE_MANIFEST_URL is blank in every
                // build shipped so far, and check() returns null for that
                // without making a request — so the reassuring answer was
                // reporting the result of a check that never happened. It
                // matters most in the one case this exists for: extraction
                // breaks, and a parent presses this to find out whether a fix
                // is waiting.
                !io.yosemitekids.app.data.Updater.canCheck() ->
                    message = "Updates aren't set up for this build"
                found == null -> settled = "Up to date"
                else -> message = "Version ${found.versionName} is available"
            }
            busy = false
        }
    }

    fun install(pending: Updater.UpdateInfo) {
        scope.launch {
            busy = true
            message = "Downloading ${pending.versionName}…"
            runCatching { updater.downloadAndInstall(pending) }
                .onSuccess { message = "Follow the install prompt" }
                .onFailure { message = "Update failed: ${it.message}" }
            busy = false
        }
    }

    if (!tv) {
        // raw-backup.png: the version as the card's headline, the build under
        // it, and one full-width button — Check, or Install once a version is
        // known. The old row put "Yosemite Kids 0.12" on the left and a text
        // button on the right, which read as a caption with a link in it.
        Text("Yosemite Kids ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
        Text(
            "Build ${BuildConfig.VERSION_CODE}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp)
        )
        Spacer(Modifier.height(11.dp))
        val pending = update
        // .height, not heightIn: M3's own defaultMinSize(40.dp) wins over a
        // smaller minimum, and only an exact incoming constraint moves it.
        if (pending == null) {
            OutlinedButton(
                modifier = Modifier.fillMaxWidth().height(32.dp).tvFocusHighlight(cornerRadius = 8.dp),
                enabled = !busy,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                // Darker than the card it sits on, as the design draws it.
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ),
                border = androidx.compose.foundation.BorderStroke(1.dp, SettingsStrongBorder),
                contentPadding = PaddingValues(horizontal = 12.dp),
                onClick = { checkNow() }
            ) {
                Text(
                    if (busy) "Checking…" else settled ?: "Check for updates",
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.5.sp)
                )
            }
        } else {
            // Same red as the settings-gear dot, so the nudge that got the
            // parent here and the button that resolves it read as one thing.
            Button(
                modifier = Modifier.fillMaxWidth().height(32.dp).tvFocusHighlight(cornerRadius = 8.dp),
                enabled = !busy,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = UpdateDot,
                    contentColor = Color.White
                ),
                contentPadding = PaddingValues(horizontal = 12.dp),
                onClick = { install(pending) }
            ) {
                Text(
                    if (busy) "Downloading…" else "Install ${pending.versionName}",
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.5.sp)
                )
            }
        }
        message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        // The rest of the TV screen is a centred column; a weighted text would
        // stretch this row to the full width and leave the version stranded on
        // the left of it.
        horizontalArrangement = Arrangement.Center
    ) {
        // No version line here. The pairing panel directly above prints the
        // device name and this same version, and two version lines a
        // centimetre apart on a 10-foot screen reads as a bug rather than as
        // thoroughness.
        val pending = update
        if (pending != null) {
            // Nothing when there is no update: this screen already re-checks
            // every time it opens, so a manual button here can never report
            // anything the screen isn't about to say on its own — it would
            // just be a dead control the D-pad can't reach.
            //
            // The rest of the TV settings screen is static text and a QR image,
            // so this button is the only focusable thing on it — without an
            // explicit request nothing holds focus and the D-pad does nothing.
            // Retried because the node isn't placed on the first composition.
            val installFocus = remember { FocusRequester() }
            // Re-requested when [busy] clears: disabling the button during a
            // download drops focus, and with nothing else focusable a failed
            // attempt would leave the remote dead with no way to retry.
            LaunchedEffect(pending.versionCode, busy) {
                if (busy) return@LaunchedEffect
                repeat(10) {
                    if (runCatching { installFocus.requestFocus() }.isSuccess) return@LaunchedEffect
                    delay(100)
                }
            }
            // The shared 1.04 focus scale vanishes against a solid fill, and this
            // button arrives already focused — with nothing else on screen to
            // move focus between, a parent can't tell it's live. A ring makes the
            // selection legible from the couch; the hint line below names the key.
            var focused by remember { mutableStateOf(false) }
            // Same red as the settings-gear dot, so the nudge that got the
            // parent here and the button that resolves it read as one thing.
            Button(
                modifier = Modifier
                    .focusRequester(installFocus)
                    .tvFocusHighlight { focused = it }
                    .then(
                        if (focused) Modifier.border(3.dp, Color.White, RectangleShape)
                        else Modifier
                    ),
                shape = RectangleShape,
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = UpdateDot,
                    contentColor = Color.White
                ),
                onClick = { install(pending) }
            ) {
                // The TV has no comfortable place for a separate status line to
                // be read from ten feet, so the button states the version itself.
                Text(if (busy) "Downloading…" else "Version ${pending.versionName} available")
            }
        }
    }
    message?.let {
        Text(it, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Lines the Pull dialog shows before it says "…and N more". A parent skims a
 * confirmation; a forty-line diff in one is scrolled past rather than read,
 * which would put us back where we started.
 */
private const val PULL_DIFF_MAX = 8
