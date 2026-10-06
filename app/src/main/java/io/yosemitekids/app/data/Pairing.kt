package io.yosemitekids.app.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * App-lifetime scope for fire-and-forget LAN pushes. Config syncs must survive
 * the settings UI closing — a composable-tied scope would cancel them mid-push.
 */
object LanPushScope {
    val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
    )
}

/** A kid device (TV) this phone administers. */
data class PairedDevice(
    val name: String,
    val host: String,
    val port: Int,
    /**
     * OUR token, presented as X-Token — the credential, not the device's name.
     * For a TV, this phone's own [PairingToken] as a string: its identity,
     * which that TV takes as its credential. For the hub, the
     * [EnrolmentToken] it minted. Two kinds, so it stays a String, and it is
     * never a deviceProfiles key (guard 88 refuses `PairingToken(device.token)`).
     */
    val token: String,
    /**
     * The remote device's own identity token, learned from its /status reply.
     * host:port are just where the device happened to live when the QR was
     * scanned — DHCP re-leases and port drift both invalidate them — so this
     * is the only stable way to recognize "our TV" during re-discovery.
     * Null on entries written by older builds until the first successful
     * sync backfills it.
     */
    val id: String? = null,
    /**
     * Which fingerprint this peer is judged on: true = the keyless form,
     * because this peer holds no API key.
     *
     * **Not** "this peer is a hub" — that is [isHub], and the two stopped
     * meaning the same thing the moment a hub could hold a key of its own
     * (`HubSecrets`). They coincided for as long as a hub was the only
     * keyless peer in the fleet, which is exactly why one flag did both jobs
     * and why reading this one to answer "is this the hub?" now silently
     * re-enables the /24 subnet sweep for a NAS, offers to introduce the hub
     * to itself, and leaves `POST /leave-hub` removing nothing.
     *
     * For a kid device this is recorded at pairing and never moves. For a hub
     * it follows the hub's own `holdsKey` on `/status`, and that is safe in a
     * way the general case is not: claiming `holdsKey = false` only makes
     * this phone compare the keyless hash, which is what it does today, and
     * claiming `true` only makes it compare a hash the liar then has to
     * produce. Neither buys the liar anything, and the phone pushes the key
     * to the hub either way.
     */
    val secretless: Boolean = false,
    /**
     * This peer is the family's hub — a NAS container, not a television.
     *
     * Identity, recorded by this phone at enrolment (`HubEnrolment.join`, or
     * `POST /join-hub` on a device a phone introduced) and never claimed by
     * the peer. Everything that asks "what kind of thing is this?" reads this
     * flag: rediscovery never sweeps a subnet for it, the hub card finds it,
     * the index relay skips it, and unpairing calls it Disconnect.
     */
    val isHub: Boolean = false
) {
    /**
     * Stable list key: the remote identity when known, else the address the
     * device was paired at. Never [token] — every entry carries THIS phone's
     * token, so token-keyed list operations match every entry at once and
     * collapse the list to a single device.
     */
    val key: String get() = id ?: "$host:$port"

    companion object {
        /**
         * The name [io.yosemitekids.app.data.HubEnrolment] gives a hub it joins.
         * A constant because it is load-bearing in two places: the settings
         * screen finds the hub by it, and entries written before [isHub]
         * existed are migrated by it on read.
         */
        const val HUB_NAME = "Yosemite Kids hub"
    }
}

/**
 * Add-or-replace, keyed the same way [PairedDevice.key] is: an entry is the
 * same device if the identities match, or failing that if it lives at the same
 * address — a re-pair of a moved TV (known id, new address) must replace the
 * stale entry, and a re-pair of an id-less legacy entry can only match on
 * where it lives.
 */
internal fun List<PairedDevice>.upsertPaired(device: PairedDevice): List<PairedDevice> =
    filterNot {
        (device.id != null && it.id == device.id) ||
            (it.host == device.host && it.port == device.port)
    } + device

internal fun List<PairedDevice>.removePaired(key: String): List<PairedDevice> =
    filterNot { it.key == key }

internal fun List<PairedDevice>.renamePaired(key: String, newName: String): List<PairedDevice> =
    map { if (it.key == key) it.copy(name = newName) else it }

/** Both roles: the TV's own pairing token, and the phone's list of paired devices. */
class PairingStore(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("pairing", Context.MODE_PRIVATE)

    /**
     * What this device IS in the family: a parent administers kid devices, a
     * kid device is administered. Explicit rather than inferred from the
     * paired/approved lists — a freshly reinstalled parent phone has an empty
     * paired list and must not start behaving like a kid device (its search
     * index and master claim ride on this). Set by the first pairing act in
     * either direction; TV hardware defaults to kid.
     */
    enum class Role { PARENT, KID }

    fun role(): Role? =
        prefs.getString("role", null)?.let { runCatching { Role.valueOf(it) }.getOrNull() }

    fun setRole(role: Role) {
        if (role() == null) prefs.edit().putString("role", role.name).apply()
    }

    /**
     * The one deliberate role change: a parent dedicating this phone/tablet to
     * a kid (the no-TV household — nothing else ever shows a pairing QR on a
     * non-TV device). Bypasses [setRole]'s first-writer-wins guard because it
     * is an explicit, confirmed parent action, not an inference. One-way by
     * design: the admin editor never comes back without a reinstall, same as
     * a TV.
     */
    fun dedicateAsKid() {
        prefs.edit().putString("role", Role.KID.name).apply()
    }

    /**
     * This device's stable identity token (a phone presents it when pairing).
     * The one place a device resolves its own identity, so it is typed here:
     * every `deviceProfiles`/`devicePaused` lookup and `limitsFor` call that
     * names this device takes a [PairingToken] (guard 88). What is stored is
     * wrapped as written, so an install keeps the identity it has.
     */
    fun deviceToken(): PairingToken {
        val token = prefs.getString("device_token", null)?.let(::PairingToken)
            ?: PairingToken.mint(SecureRandom())
                .also { prefs.edit().putString("device_token", it.value).apply() }
        // Published for LanClient, which has no Context and stamps this on
        // every outbound call (X-Device-Id). Here rather than at the call
        // sites because this is the one place the identity is resolved, so
        // nothing that reaches a peer can forget to say who it is — the
        // background worker has no Activity to be told by.
        LanClient.selfId = token.value
        return token
    }

    /**
     * This device's short identity in the change log. Derived from the pairing
     * token rather than the name, because names collide: two parents both
     * carrying a Pixel 7 Pro would otherwise be indistinguishable, and a log
     * whose whole purpose is attribution would credit one for the other's
     * edits. Eight hex is plenty to tell two phones in a house apart, and the
     * config travels the LAN so there is no reason to put more of the token
     * in it than that.
     */
    fun by(): String = deviceToken().value.take(8)

    /**
     * What the change log calls this device. Defaults to the model name and is
     * editable in Settings, because "Pixel 7 Pro" is no help when both parents
     * have one and "Dad's phone" is exactly what a co-parent needs to read.
     */
    fun myName(): String = prefs.getString("my_name", null)?.takeIf { it.isNotBlank() }
        ?: android.os.Build.MODEL.orEmpty().ifBlank { "This phone" }

    fun setMyName(name: String) {
        val clean = name.trim().take(40)
        prefs.edit().apply {
            if (clean.isBlank()) remove("my_name") else putString("my_name", clean)
        }.apply()
    }

    // --- TV role: which phones may administer this device -------------------

    private fun readMap(key: String): Map<String, String> = runCatching {
        val o = JSONObject(prefs.getString(key, "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    private fun writeMap(key: String, map: Map<String, String>) {
        prefs.edit().putString(key, JSONObject(map).toString()).apply()
    }

    /** token → phone name. Empty until the first phone is approved. */
    fun approvedPhones(): Map<String, String> = readMap("approved")

    fun isApproved(token: String): Boolean = approvedPhones().containsKey(token)

    fun approvePhone(token: String, name: String) {
        writeMap("approved", approvedPhones() + (token to name))
        writeMap("pending", pendingRequests() - token)
    }

    /**
     * Requests still waiting on a parent, minus any that have sat longer than
     * [PENDING_TTL_MS]. Five slots is all there are, and without expiry anyone
     * on the LAN could fill them once and lock a real new phone out until an
     * admin came along to deny each one by hand.
     */
    fun pendingRequests(): Map<String, String> {
        val pending = readMap("pending")
        if (pending.isEmpty()) return pending
        val at = readMap("pending_at")
        val live = prunePending(pending, at, System.currentTimeMillis())
        if (live.size != pending.size) {
            writeMap("pending", live)
            writeMap("pending_at", at.filterKeys { it in live })
        }
        return live
    }

    fun addPendingRequest(token: String, name: String) {
        var pending = pendingRequests()
        if (token in pending) return
        val at = readMap("pending_at").toMutableMap()
        if (pending.size >= MAX_PENDING) {
            // Full: the oldest request gives way — it has had its chance, and
            // the phone in the parent's hand right now is the one that matters.
            val oldest = pending.keys.minByOrNull { at[it]?.toLongOrNull() ?: 0L } ?: return
            pending = pending - oldest
            at.remove(oldest)
        }
        // The name is attacker-supplied and lands in SharedPreferences —
        // bound it so a request can't bloat the prefs file.
        writeMap("pending", pending + (token to name.take(40)))
        at[token] = System.currentTimeMillis().toString()
        writeMap("pending_at", at)
    }

    fun denyRequest(token: String) {
        writeMap("pending", pendingRequests() - token)
        writeMap("pending_at", readMap("pending_at") - token)
    }

    companion object {
        const val MAX_PENDING = 5
        const val PENDING_TTL_MS = 10 * 60_000L

        /** `pairing` prefs: device keys still to be told to leave a hub. */
        private const val HUB_LEAVE_OWED = "hub_leave_owed"

        /**
         * The stored form of the paired list. Pure and in the companion so a
         * JVM test can reach it without a Context — the migration below is
         * exactly the kind of thing that is written once, never exercised,
         * and quietly wrong.
         */
        internal fun parsePaired(stored: String?): List<PairedDevice> = runCatching {
            val arr = JSONArray(stored ?: "[]")
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val name = o.getString("name")
                // Whether this entry was written by a build that tells the two
                // flags apart. Before the split there was one flag meaning
                // both things, and the name was the only record of a hub that
                // predated even that — so the fallbacks below apply to those
                // entries and to nothing else. Reading the name for an entry
                // that states `isHub` would put a hub holding an API key back
                // on the keyless fingerprint every time the list was loaded.
                val split = o.has("isHub")
                PairedDevice(
                    name, o.getString("host"), o.getInt("port"),
                    o.getString("token"), o.optString("id").ifEmpty { null },
                    // A hub is the only peer this phone ever named HUB_NAME,
                    // and it wrote that name itself at enrolment, so the name
                    // is this phone's own record rather than the peer's claim.
                    o.optBoolean("secretless", !split && name == PairedDevice.HUB_NAME),
                    // Pre-split entries carry only `secretless`, and back then
                    // it meant both things — so one that was keyless was a
                    // hub. The name covers the entries that predate both.
                    o.optBoolean(
                        "isHub",
                        o.optBoolean("secretless", false) || name == PairedDevice.HUB_NAME
                    )
                )
            }
        }.getOrDefault(emptyList())

        internal fun serializePaired(list: List<PairedDevice>): String {
            val arr = JSONArray()
            list.forEach { d ->
                arr.put(JSONObject().apply {
                    put("name", d.name); put("host", d.host)
                    put("port", d.port); put("token", d.token)
                    d.id?.let { put("id", it) }
                    // Both written only when true, so a family with no hub
                    // keeps the bytes it already had on disk.
                    if (d.secretless) put("secretless", true)
                    if (d.isHub) put("isHub", true)
                })
            }
            return arr.toString()
        }

        /**
         * The expiry rule on its own: a request with no stamp (written by an
         * older build) is kept — it predates the rule and there is no honest
         * age for it; anything stamped older than the TTL is gone.
         */
        internal fun prunePending(
            pending: Map<String, String>,
            stampedAt: Map<String, String>,
            now: Long,
            ttlMs: Long = PENDING_TTL_MS
        ): Map<String, String> = pending.filterKeys { token ->
            val at = stampedAt[token]?.toLongOrNull() ?: return@filterKeys true
            now - at < ttlMs
        }
    }

    fun revokePhone(token: String) {
        writeMap("approved", approvedPhones() - token)
    }

    /** Phone role: devices this phone administers. */
    fun paired(): List<PairedDevice> = parsePaired(prefs.getString("paired", "[]"))

    // Adding a hub leaves any debt below alone. Clearing it here forgot the
    // TV that was off when the family moved to a new hub: it kept the old
    // one, its /status said hub:true, and "Connect my TVs" skipped it for
    // ever. Connect settles the debt itself before handing a device a hub
    // (HubEnrolment.hubAfterDebt), which is what stops the sweep telling it
    // to drop the new one.
    fun addPaired(device: PairedDevice) = savePaired(paired().upsertPaired(device))

    fun removePaired(key: String) = savePaired(paired().removePaired(key))

    // --- devices still to be told to leave a hub ---------------------------
    //
    // "Stop using it everywhere" tells every device this phone manages to
    // leave the hub (LanClient.clearHub). One that was off at the time is
    // owed it, by [PairedDevice.key], and ConfigSync's sweep, which already
    // talks to every device, tells it when it next answers. Without the debt
    // "told 2 of 3" would leave the third pointed at the hub for ever.

    fun hubLeaveOwed(): Set<String> = prefs.getStringSet(HUB_LEAVE_OWED, null)?.toSet().orEmpty()

    fun oweHubLeave(keys: Collection<String>) {
        if (keys.isEmpty()) return
        prefs.edit().putStringSet(HUB_LEAVE_OWED, hubLeaveOwed() + keys).apply()
    }

    fun settleHubLeave(keys: Collection<String>) {
        val left = hubLeaveOwed() - keys.toSet()
        prefs.edit().apply { if (left.isEmpty()) remove(HUB_LEAVE_OWED) else putStringSet(HUB_LEAVE_OWED, left) }.apply()
    }

    /** Parent-chosen display name ("Living room TV"); identity stays [PairedDevice.key]. */
    fun renamePaired(key: String, newName: String) = savePaired(paired().renamePaired(key, newName))

    /**
     * Re-point an entry after re-discovery or an identity backfill. Matched on
     * the old host:port (the only stable key an id-less legacy entry has);
     * everything else about the entry is replaced.
     */
    fun replacePaired(old: PairedDevice, new: PairedDevice) = savePaired(
        paired().map { if (it.host == old.host && it.port == old.port) new else it }
    )

    private fun savePaired(list: List<PairedDevice>) {
        prefs.edit().putString("paired", serializePaired(list)).apply()
        PairingEvents.notifyChanged()
    }
}

/**
 * Bumped after any change to the paired list, so a screen holding a snapshot
 * of it can re-read. The pairing dialog lives in the activity, above every
 * page: a TV paired while Settings was open landed in the store and nowhere
 * on screen until Settings was left and reopened. Process-local, like
 * [DownloadEvents]; the store itself is the truth.
 */
object PairingEvents {
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0)
    fun notifyChanged() { changes.value = changes.value + 1 }
}

/** Fired on the TV when a paired phone pushes new config. */
object ConfigEvents {
    @Volatile
    var onConfigChanged: (() -> Unit)? = null
}

/**
 * Open only while the TV is actually showing its pairing QR, and gates
 * first-admin approval.
 *
 * Without it, any device on the LAN — including a web page in a browser, since
 * a cross-site POST needs no preflight — could claim the admin slot on a fresh
 * install just by asking first. That is worse than it sounds: only an approved
 * phone can approve another one, so a stolen slot leaves the family with no
 * route back except an uninstall, which wipes their curation.
 *
 * The QR on screen is the parent's consent. [keepOpen] is pumped by the
 * pairing screen's existing tick, so the window lapses seconds after that
 * screen goes away.
 */
object PairingWindow {
    internal const val LINGER_MS = 15_000L

    @Volatile
    private var openUntil = 0L

    // elapsedRealtime, not wall clock: an NTP correction or timezone change
    // while the QR is up must not silently close (or stretch) the window.
    // The clock is a parameter so PairBootstrapTest can state the lapse on
    // the JVM; every caller in the app takes the default.
    fun keepOpen(now: Long = android.os.SystemClock.elapsedRealtime()) {
        openUntil = now + LINGER_MS
    }

    fun close() {
        openUntil = 0L
    }

    fun isOpen(now: Long = android.os.SystemClock.elapsedRealtime()): Boolean = now < openUntil
}

/**
 * Minimal HTTP listener the TV runs so a paired phone can push config and grants.
 * Plain HTTP on the home LAN, gated by the pairing token — appropriate for the
 * household threat model this app lives in.
 *
 * It does face the whole LAN before any token has been checked, though, so
 * every read here is bounded and connections run on a fixed pool: an
 * unbounded header, body or thread count is a remote crash of the kids' TV
 * that needs no credential at all.
 */
class LanServer(
    private val configStore: ConfigStore,
    /**
     * Applies a grant to the right kid's guard (null profile = legacy/active).
     * [grant] is the config-carried form of the same tap when the phone is
     * new enough to mint one; null from a build that predates grants in the
     * config, which only ever sent minutes.
     */
    private val grantHandler: (minutes: Int, profileId: String?, grant: Grant?) -> Unit,
    private val pairingStore: PairingStore,
    /** Stats for one kid (`?profile=`), or the device's current kid when null. */
    private val statsProvider: (profileId: String?) -> String = { "{}" },
    private val watchStateProvider: () -> String = { "{}" },
    /** Mergers answer whether the body was even the right shape — a peer that
     *  posts garbage gets a 400 to log, not a "merged" it will trust. */
    private val watchStateMerger: (String) -> Boolean = { false },
    /** A kid's own restyle waiting for the phone to adopt it — see ProfileLooks. */
    private val looksProvider: () -> String = { "{}" },
    /** AI verdict-sharing: serve ours, merge a peer's — see ScreeningStore. */
    private val verdictsProvider: () -> String = { "{}" },
    private val verdictsMerger: (String) -> Boolean = { false },
    /**
     * The watch ledger: minutes spent, per kid, per day, per device — see
     * [WatchLedgerStore]. Mirrors the verdicts pair exactly, and for the same
     * reason: what only this device knows, served; what a peer knows, joined.
     *
     * A counter, not a rule. Nothing that arrives here can change what a kid
     * may watch — the most it can do is raise a number, which `max` only ever
     * moves upward, so a hostile peer can cost a kid minutes and never grant
     * them. The correction downward is a grant, which merges, appears in the
     * change feed and reaches a device that was asleep.
     */
    private val usageProvider: () -> String = { "{}" },
    private val usageMerger: (String) -> Boolean = { false },
    /** Search-index sync: per-source status, one source's payload, and a merger. */
    private val indexStatusProvider: () -> String = { "{}" },
    private val indexSourceProvider: (String) -> String? = { null },
    private val indexMerger: (sourceId: String, body: String) -> Boolean = { _, _ -> false },
    /**
     * An accepted config push, with what this device held a moment before it.
     * The diff is what decides whether the kid hears about it — see
     * [KidNotices.configChange]; which kid's rules those are is the caller's
     * to resolve, so both configs travel whole.
     */
    private val onConfigApplied: (before: Whitelist, after: Whitelist) -> Unit = { _, _ -> },
    /**
     * A peer said "something changed, come and look" (`POST /sync-now`).
     *
     * Runs the ordinary reconcile. Kept as a callback rather than calling
     * [ConfigSync] from here because the server must not block one peer's
     * request on a sweep across every other peer.
     */
    private val onSyncRequested: () -> Unit = {},
    /**
     * What this device is — "tv", "tablet" or "phone" — for the badge on the
     * admin phone's device list. A phone cannot see a peer's Build, and
     * the form factor is the one fact about a device that never changes, so
     * it is served here rather than guessed at from a name.
     */
    private val deviceKind: () -> String? = { null },
    /**
     * A paired phone asked this device to update itself (`POST
     * /check-updates`). Answers the JSON [RemoteUpdate.Outcome] puts on the
     * wire, and blocks for the download — the caller is a LAN worker, and the
     * phone waits on it with a timeout sized for that. The default is what a
     * build with no manifest URL would say, so a server built without the
     * hook still answers rather than 500s.
     */
    private val onUpdateRequested: () -> String = {
        RemoteUpdate.Outcome(
            RemoteUpdate.OFF,
            io.yosemitekids.app.BuildConfig.VERSION_NAME,
            io.yosemitekids.app.BuildConfig.VERSION_CODE
        ).toJson()
    }
) {
    @Volatile
    var port: Int = 0
        private set

    private var serverSocket: ServerSocket? = null

    /**
     * Fixed pool rather than a thread per connection: a flood of open sockets
     * must cost a bounded number of threads. When both the pool and its short
     * queue are full the connection is dropped, which keeps the TV responsive
     * instead of letting it be talked into exhaustion.
     */
    private val workers = java.util.concurrent.ThreadPoolExecutor(
        CORE_WORKERS, MAX_WORKERS, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue(MAX_QUEUED)
    ) { r -> Thread(r, "YosemiteKids-lan-worker").apply { isDaemon = true } }
        // Core threads time out too: an idle TV should hold none, but a status
        // poll shouldn't have to wait behind a slow config push either.
        .apply { allowCoreThreadTimeOut(true) }

    /**
     * Closes a socket whose connection has outlived [MAX_CONNECTION_MS].
     *
     * One daemon thread for the whole server. The task is not cancelled when a
     * request finishes normally: `use` has already closed the socket by then
     * and closing a closed socket is a no-op, so cancelling would buy nothing
     * but a handle to keep.
     */
    private val watchdog = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "YosemiteKids-lan-watchdog").apply { isDaemon = true }
    }

    /** Last /pair-request per caller address — one every few seconds is plenty. */
    private val pairRequestAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Last /sync-now per caller address. See SYNC_NUDGE_MIN_GAP_MS. */
    private val syncNudgeAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun start() {
        if (serverSocket != null) return
        for (candidate in PORT_RANGE) {
            try {
                serverSocket = ServerSocket(candidate)
                port = candidate
                // Published so LanClient can tell peers where to reach us. A
                // hub cannot work this out for itself: it only ever sees
                // inbound connections, whose source port is ephemeral and
                // says nothing about where we listen.
                boundPort = candidate
                break
            } catch (_: Exception) { /* port busy — try next */ }
        }
        val socket = serverSocket ?: return
        thread(isDaemon = true, name = "YosemiteKids-lan") {
            // A failed accept used to end the loop for the life of the
            // process, with the QR still advertising the dead port. Only a
            // closed socket ends it now; anything else (a transient EMFILE,
            // a network reset) gets a breath and another try.
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: Exception) {
                    if (socket.isClosed) break
                    Diag.w("lan accept failed, retrying", e)
                    Thread.sleep(250)
                    continue
                }
                val queued = runCatching {
                    workers.execute { runCatching { handle(client) } }
                }.isSuccess
                if (!queued) runCatching { client.close() }
            }
        }
    }

    /** Releases the port; a later [start] binds afresh. */
    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        port = 0
    }

    private fun handle(client: Socket) = client.use { sock ->
        // See REQUEST_DEADLINE_MS: soTimeout bounds one read, this bounds the
        // request. Past it the next read throws the same SocketTimeoutException
        // a silent caller already threw, which the accept loop already swallows
        // and `use` already closes — no new failure path and no new words.
        // Whatever this connection is doing, it stops eventually — including
        // the reply write, which soTimeout does not reach. See MAX_CONNECTION_MS.
        watchdog.schedule(
            { runCatching { sock.close() } },
            MAX_CONNECTION_MS, java.util.concurrent.TimeUnit.MILLISECONDS
        )
        var deadline = System.nanoTime() + REQUEST_DEADLINE_MS * 1_000_000L
        // Re-armed before every blocking read, including the per-byte ones in
        // readLine: a caller that dribbles WITHIN one header line would
        // otherwise get a fresh ten seconds per buffer refill, fifty headers
        // deep. Only when the number actually moves, though - setSoTimeout is
        // a setsockopt, and eight thousand of them per header line is a cure
        // with a cost of its own. While more than one read's worth of budget
        // remains the value does not change at all, so a real client arms it
        // once.
        var armed = -1
        fun armRead() {
            val w = readWindowMs(System.nanoTime(), deadline)
            if (w != armed) {
                sock.soTimeout = w
                armed = w
            }
        }
        armRead()
        // Bytes, not a Reader: Content-Length counts bytes, and a Reader-based
        // body loop stalls forever on any multi-byte UTF-8 (kid-profile avatar
        // emoji were the first non-ASCII to ever enter a config push — every
        // push then died in a silent socket timeout).
        val input = java.io.BufferedInputStream(sock.getInputStream())
        // A line that never ends is as good as an OOM, so give up past the cap
        // instead of growing the buffer. `aborted` separates that from a clean
        // end of stream, which reads the same to the caller.
        var aborted = false
        fun readLine(): String? {
            val buf = java.io.ByteArrayOutputStream()
            while (true) {
                armRead()
                val b = input.read()
                if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
                if (b == '\n'.code) break
                if (buf.size() >= MAX_LINE_BYTES) {
                    aborted = true
                    return null
                }
                if (b != '\r'.code) buf.write(b)
            }
            return buf.toString("UTF-8")
        }
        val requestLine = readLine() ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) return
        val (method, target) = parts

        var contentLength = 0
        var reqToken: String? = null
        var contentType = ""
        var hasOrigin = false
        var headerCount = 0
        while (true) {
            val line = readLine() ?: break
            if (line.isEmpty()) break
            if (++headerCount > MAX_HEADERS) {
                aborted = true
                break
            }
            val lower = line.lowercase()
            when {
                lower.startsWith("content-length:") ->
                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                lower.startsWith("x-token:") -> reqToken = line.substringAfter(':').trim()
                lower.startsWith("content-type:") -> contentType = lower.substringAfter(':').trim()
                // Browsers attach Origin to every cross-site request; no real
                // client of this server ever sets it. See the /pair-request gate.
                lower.startsWith("origin:") -> hasOrigin = true
            }
        }
        if (aborted) return

        fun respond(code: Int, text: String) {
            val payload = text.toByteArray()
            sock.getOutputStream().apply {
                // text/plain + nosniff for every reply, JSON included: nothing
                // here is meant for a browser, and the clients parse by shape
                // rather than by content type.
                write(
                    ("HTTP/1.1 $code ${reason(code)}\r\n" +
                        "Content-Length: ${payload.size}\r\n" +
                        "Content-Type: text/plain; charset=utf-8\r\n" +
                        "X-Content-Type-Options: nosniff\r\n" +
                        "Connection: close\r\n\r\n").toByteArray()
                )
                write(payload)
                flush()
            }
        }

        // Read only once we've decided the request is worth reading — see the
        // auth gate below, which answers unauthenticated callers without ever
        // allocating their body.
        fun readBody(): String {
            if (contentLength <= 0) return ""
            val bytes = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                armRead()
                val n = input.read(bytes, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            return String(bytes, 0, read, Charsets.UTF_8)
        }

        val path = target.substringBefore('?')

        // Refusals read (a bounded slice of) the body they refuse before
        // answering: closing a socket with unread bytes in it sends a RST,
        // and the client then sees "connection reset" instead of our 403/413
        // — which on the phone debugged as "the TV is offline".
        fun discardBody() {
            var left = minOf(contentLength, MAX_DISCARD_BYTES)
            val buf = ByteArray(8 * 1024)
            while (left > 0) {
                armRead()
                val n = runCatching { input.read(buf, 0, minOf(buf.size, left)) }.getOrDefault(-1)
                if (n < 0) break
                left -= n
            }
        }

        // Declared length is attacker-controlled and allocated in one go, so
        // this check has to come before any body read. The index push carries a
        // whole channel's video list (a deep channel passes 1 MB easily) and is
        // only ever read behind the approved-token gate, so it gets a larger
        // cap — the declared number alone allocates nothing.
        val bodyCap = if (path == "/index") MAX_INDEX_BODY_BYTES else MAX_BODY_BYTES
        if (contentLength > bodyCap) {
            discardBody()
            respond(413, "too large")
            return
        }
        // A body that fits the cap buys the time to arrive at a floor rate.
        // After the cap check, never before it: the declared number is
        // attacker-controlled, and an unchecked one would buy an attacker an
        // afternoon. See MIN_BODY_BYTES_PER_SECOND.
        if (contentLength > 0) {
            deadline += contentLength * 1_000_000_000L / MIN_BODY_BYTES_PER_SECOND
        }

        // "Something changed, come and look." Carries no data and grants
        // nothing: this device then runs the reconcile it would have run on its
        // own timer, pulling from peers it already trusts, authenticating as it
        // always does. So the worst a forged nudge achieves is an early sync.
        //
        // Unauthenticated by necessity — a hub has no credential on a device
        // and deliberately never gets one. It is the component most exposed by
        // design (a NAS, eventually reachable from outside), so it must not be
        // able to command devices; it may only ask them to check in. That is
        // why this is a nudge and not the hub pushing config.
        if (method == "POST" && path == "/sync-now") {
            val caller = sock.inetAddress?.hostAddress ?: "?"
            val now = System.currentTimeMillis()
            val verdict = nudgeVerdict(
                hasOrigin, contentType, now - (syncNudgeAt[caller] ?: Long.MIN_VALUE / 2)
            )
            if (verdict != 200) {
                discardBody()
                respond(verdict, if (verdict == 429) "slow down" else "forbidden"); return
            }
            syncNudgeAt[caller] = now
            if (syncNudgeAt.size > 256) syncNudgeAt.clear()
            discardBody()
            // Answered before the sweep runs, not after: the caller is telling
            // us, not waiting on us, and a hub blocking on one asleep TV would
            // delay the nudge to every other device behind it.
            respond(200, "ok")
            onSyncRequested()
            return
        }

        // Unauthenticated pairing endpoints: requesting is open (approval is the
        // security), so a photographed QR grants nothing by itself.
        if (method == "POST" && path == "/pair-request") {
            // Drive-by defence and the per-address throttle, decided by
            // pairGate (see its KDoc): a browser on the LAN cannot reach the
            // admin slot, and a loop cannot churn the five pending slots.
            val caller = sock.inetAddress?.hostAddress ?: "?"
            val now = System.currentTimeMillis()
            val gate = pairGate(hasOrigin, contentType, now - (pairRequestAt[caller] ?: 0L))
            if (gate != 200) {
                discardBody()
                respond(gate, if (gate == 429) "slow down" else "forbidden"); return
            }
            pairRequestAt[caller] = now
            if (pairRequestAt.size > 256) pairRequestAt.clear()
            val json = runCatching { JSONObject(readBody()) }.getOrNull()
            val phoneToken = json?.optString("token").orEmpty()
            val phoneName = json?.optString("name").orEmpty().ifEmpty { "Phone" }
            if (!isPairToken(phoneToken)) {
                respond(400, "bad token"); return
            }
            // One decision at a time: two requests racing through the
            // empty-approved check would otherwise both bootstrap as admin.
            // pairVerdict decides; this block only carries out what it said,
            // and the window is read on the verdict's own line (guard 89).
            val verdict = synchronized(pairingStore) {
                pairVerdict(phoneToken, pairingStore.approvedPhones().keys, PairingWindow.isOpen()).also { v ->
                    when (v) {
                        PairVerdict.PENDING -> pairingStore.addPendingRequest(phoneToken, phoneName)
                        PairVerdict.BOOTSTRAP -> {
                            pairingStore.approvePhone(phoneToken, phoneName.take(40))
                            // Accepting an admin makes this device a managed (kid) one.
                            pairingStore.setRole(PairingStore.Role.KID)
                        }
                        PairVerdict.KNOWN, PairVerdict.CLOSED -> Unit
                    }
                }
            }
            respond(200, JSONObject().put("status", verdict.wire).toString())
            return
        }
        if (method == "GET" && path == "/pair-status") {
            val me = Regex("me=([0-9a-f]{32})").find(target)?.groupValues?.get(1)
            val status = when {
                me == null -> "unknown"
                pairingStore.isApproved(me) -> "approved"
                me in pairingStore.pendingRequests() -> "pending"
                else -> "unknown"
            }
            respond(200, JSONObject().put("status", status).toString())
            return
        }

        // Everything else requires an approved phone token.
        if (reqToken == null || !pairingStore.isApproved(reqToken)) {
            discardBody()
            respond(403, "forbidden"); return
        }
        when {
            method == "GET" && path == "/pair-pending" -> {
                val arr = org.json.JSONArray()
                pairingStore.pendingRequests().forEach { (token, name) ->
                    arr.put(JSONObject().put("token", token).put("name", name))
                }
                respond(200, arr.toString())
            }
            method == "POST" && path == "/pair-approve" -> {
                val t = Regex("token=([0-9a-f]{32})").find(target)?.groupValues?.get(1)
                val name = pairingStore.pendingRequests()[t]
                if (t != null && name != null) {
                    pairingStore.approvePhone(t, name)
                    respond(200, "approved")
                } else respond(400, "unknown request")
            }
            method == "POST" && path == "/pair-deny" -> {
                val t = Regex("token=([0-9a-f]{32})").find(target)?.groupValues?.get(1)
                if (t != null) {
                    pairingStore.denyRequest(t)
                    respond(200, "denied")
                } else respond(400, "bad token")
            }
            method == "GET" && path == "/stats" -> {
                // A shared TV has one kid on screen but several in the family;
                // the phone names which one's day it wants to see.
                val profileId = Regex("profile=([0-9a-f]{8})").find(target)?.groupValues?.get(1)
                respond(200, statsProvider(profileId))
            }
            method == "GET" && path == "/looks" -> respond(200, looksProvider())
            method == "GET" && path == "/watchstate" -> respond(200, watchStateProvider())
            method == "POST" && path == "/watchstate" -> {
                if (watchStateMerger(readBody())) respond(200, "merged")
                else respond(400, "bad watch state")
            }
            method == "GET" && path == "/verdicts" -> respond(200, verdictsProvider())
            method == "POST" && path == "/verdicts" -> {
                if (verdictsMerger(readBody())) respond(200, "merged")
                else respond(400, "bad verdicts")
            }
            method == "GET" && path == "/usage" -> respond(200, usageProvider())
            method == "POST" && path == "/usage" -> {
                // Bounded like every other body here (MAX_BODY_BYTES above),
                // and bounded again by UsageLedger.MAX_CELLS inside the
                // merger, which refuses rather than truncating so this can
                // answer 400 instead of storing half a ledger.
                if (usageMerger(readBody())) respond(200, "merged")
                else respond(400, "bad usage")
            }
            method == "GET" && path == "/index-status" -> respond(200, indexStatusProvider())
            method == "GET" && path == "/index" -> {
                val id = Regex("source=([A-Za-z0-9_-]{1,$MAX_SOURCE_ID_CHARS})").find(target)?.groupValues?.get(1)
                val json = id?.let(indexSourceProvider)
                if (json != null) respond(200, json) else respond(404, "unknown source")
            }
            method == "POST" && path == "/index" -> {
                // Bounded id: it becomes a filename, and an admin token must
                // not be able to mint arbitrarily long ones (or arbitrarily many).
                val id = Regex("source=([A-Za-z0-9_-]{1,$MAX_SOURCE_ID_CHARS})").find(target)?.groupValues?.get(1)
                if (id == null) {
                    discardBody()
                    respond(400, "bad source")
                } else {
                    // First line is the source state, rest is the video array —
                    // one body, no second round trip.
                    val body = readBody()
                    if (indexMerger(id, body)) respond(200, "merged")
                    else respond(400, "bad index payload")
                }
            }
            method == "GET" && path == "/admins" -> {
                val arr = org.json.JSONArray()
                pairingStore.approvedPhones().forEach { (token, name) ->
                    arr.put(JSONObject().put("token", token).put("name", name))
                }
                respond(200, arr.toString())
            }
            method == "POST" && path == "/admin-revoke" -> {
                val t = Regex("token=([0-9a-f]{32})").find(target)?.groupValues?.get(1)
                when {
                    t == null -> respond(400, "bad token")
                    // Lockout guard: a phone can never revoke itself.
                    t == reqToken -> respond(400, "cannot revoke yourself")
                    !pairingStore.isApproved(t) -> respond(400, "unknown admin")
                    else -> {
                        pairingStore.revokePhone(t)
                        respond(200, "revoked")
                    }
                }
            }
            // The phone unpairing from this device: drop its own approval so
            // it can't keep administering a TV it no longer lists. Refused
            // while it is the only admin — that would strand the device.
            method == "POST" && path == "/admin-leave" -> {
                if (pairingStore.approvedPhones().size <= 1) respond(409, "last admin")
                else {
                    pairingStore.revokePhone(reqToken)
                    respond(200, "left")
                }
            }
            method == "GET" && path == "/status" -> respond(
                200,
                JSONObject()
                    .put("hash", ConfigJson.fingerprint(configStore.load()))
                    .put("updatedAt", configStore.updatedAt())
                    // Additive, and the absence of syncV is the signal: a peer
                    // that does not send it cannot merge, so it is a push-only
                    // destination and no tombstone may ever be derived from a
                    // document it produced.
                    .put("syncV", SyncMeta.VERSION)
                    .put("syncHash", configStore.syncHash())
                    // Our own identity token, so the admin phone can key this
                    // device in deviceProfiles (dedicated-to-a-kid assignment).
                    .put("token", pairingStore.deviceToken().value)
                    // What build answered: "pushed, still out of sync" is a
                    // version skew nine times in ten, and this is how the
                    // phone gets to say so instead of guessing.
                    .put("versionCode", io.yosemitekids.app.BuildConfig.VERSION_CODE)
                    .put("versionName", io.yosemitekids.app.BuildConfig.VERSION_NAME)
                    // Whether this device already syncs with a hub of its
                    // own. A phone brokering hub access for the TVs it
                    // administers needs to know which ones are already done,
                    // or it mints a second token on every attempt and leaves
                    // orphans enrolled on the hub forever.
                    //
                    // A hub that refuses this device's token is not a hub it
                    // syncs with: said false, so "Connect my TVs" introduces it
                    // again after a console Remove. The episode is this
                    // process's own sweep's (LanClient.refusals), which is the
                    // process this server runs in.
                    .put("hub", pairingStore.paired().any { it.isHub && !LanClient.refusals.isOpen(it.key) })
                    .apply { deviceKind()?.let { put("kind", it) } }
                    .toString()
            )
            // Disaster recovery: a freshly reinstalled phone starts with an empty
            // config while this device still holds the family's full one (blocks,
            // safe-list, channels, rules). Serving it back means a reinstall costs
            // one re-pair, not the curation history.
            method == "GET" && path == "/config" -> respond(200, configStore.rawJson())
            method == "POST" && path == "/config" -> {
                val body = readBody()
                // Merged, not replaced. This used to overwrite the file, so
                // two parents pushing to the same TV meant one of them lost
                // everything they had changed. The before/after pair comes
                // from inside the lock, so the notice this raises cannot
                // describe a transition another worker caused.
                //
                // Attribution is free: the pushing phone already authenticated
                // with a token we can name, so no wire change is needed.
                val who = reqToken?.let { pairingStore.approvedPhones()[it] }
                val outcome = configStore.mergeIncoming(body, who)
                if (outcome != null) {
                    if (outcome.changed) {
                        ConfigEvents.onConfigChanged?.invoke()
                        onConfigApplied(outcome.before, outcome.after)
                    }
                    // The body tells the pusher whether we learned anything and
                    // whether they are now behind us, so a phone can stop
                    // guessing from a bare 200.
                    respond(
                        200,
                        JSONObject()
                            .put("changed", outcome.changed)
                            .put("peerBehind", outcome.peerBehind)
                            .put("hash", ConfigJson.fingerprint(outcome.after))
                            .put("syncHash", ConfigMerge.syncHash(outcome.after.sync))
                            .toString()
                    )
                } else respond(400, "bad config")
            }
            method == "POST" && path == "/player" -> {
                val cmd = Regex("cmd=(pause|play)").find(target)?.groupValues?.get(1)
                when {
                    cmd == null -> respond(400, "bad command")
                    RemotePlayerControl.handler?.invoke(cmd) == true -> respond(200, "ok")
                    else -> respond(409, "nothing playing")
                }
            }
            // "Play this on the TV": the parent picked a video on their phone.
            // The device decides whether it may play (blocks, kid visibility)
            // — the phone only asks. 409 = refused or nothing to show it on.
            method == "POST" && path == "/play" -> {
                val json = runCatching { JSONObject(readBody()) }.getOrNull()
                val req = json?.let {
                    RemotePlayerControl.PlayRequest(
                        url = it.optString("url"),
                        title = it.optString("title"),
                        channel = it.optString("channel"),
                        thumb = it.optString("thumb").ifEmpty { null },
                        timePercent = it.optInt("timePercent", 100).coerceIn(0, 400)
                    )
                }
                when {
                    req == null || req.url.isBlank() -> respond(400, "bad request")
                    RemotePlayerControl.playHandler?.invoke(req) == true -> respond(200, "playing")
                    else -> respond(409, "refused")
                }
            }
            // A phone handing this device a hub to sync with.
            //
            // The device cannot do this for itself: a TV has no settings UI
            // at all — its whole parent screen is a QR code — so there is
            // nowhere to type an address, and a remote is the worst possible
            // way to enter one. The phone is already paired with both ends,
            // so it mints a hub token for this device and posts it here.
            //
            // Stored as an ordinary peer, which is the entire point: the
            // reconcile in MainViewModel is gated only on the paired list
            // being non-empty, never on role or device kind, so a TV that
            // has one starts syncing with no new sync code anywhere.
            method == "POST" && path == "/join-hub" -> {
                val body = readBody()
                val hub = runCatching { JSONObject(body) }.getOrNull()
                val host = hub?.optString("host").orEmpty().trim()
                val hubPort = hub?.optInt("port") ?: 0
                val hubToken = hub?.optString("token").orEmpty().trim()
                if (host.isBlank() || hubPort !in 1..65535 || hubToken.isBlank()) {
                    respond(400, "bad hub")
                } else {
                    pairingStore.addPaired(
                        PairedDevice(
                            name = PairedDevice.HUB_NAME,
                            host = host,
                            port = hubPort,
                            token = hubToken,
                            // A hub, and — until its own /status says
                            // otherwise — a keyless one: it strips the API
                            // key before writing, so judged on the full
                            // fingerprint this device would decide it is out
                            // of sync forever. A hub that holds a key of its
                            // own advertises `holdsKey` and this flips on the
                            // first sweep; the identity above never does.
                            secretless = true,
                            isHub = true
                        )
                    )
                    respond(200, "joined")
                }
            }
            // The other direction, so removing a hub on the phone can undo
            // this rather than leaving every TV pointed at a box that is no
            // longer there.
            method == "POST" && path == "/leave-hub" -> {
                discardBody()
                val hubs = pairingStore.paired().filter { it.isHub }
                hubs.forEach { pairingStore.removePaired(it.key) }
                respond(200, "left")
                // And take this device off each of those hubs, with the token
                // that hub gave it, or its row sits on the console for ever.
                // After the answer and off this worker: the phone is telling
                // us, not waiting on us, and the hub may be the thing that is
                // gone. Device to hub with the device's own credential, so the
                // hub still initiates nothing (guard 7).
                hubs.forEach { hub -> LanPushScope.scope.launch { LanClient.leave(hub) } }
            }
            method == "POST" && path == "/grant" -> {
                val minutes = Regex("minutes=(\\d+)").find(target)?.groupValues?.get(1)?.toIntOrNull()
                val profileId = Regex("profile=([0-9a-f]{8})").find(target)?.groupValues?.get(1)
                // The fast path of a tap the config also carries: the same id,
                // so the guard counts it once however it hears. Shapes are
                // pinned (8 hex, yyyy-mm-dd) because both become delimiters
                // in the merge key and the fingerprint. A phone that sends no
                // id is an older build; its grant is applied the legacy way.
                val id = Regex("id=([0-9a-f]{8})").find(target)?.groupValues?.get(1)
                val date = Regex("date=([0-9]{4}-[0-9]{2}-[0-9]{2})").find(target)?.groupValues?.get(1)
                val at = Regex("at=([0-9]{1,16})").find(target)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                if (minutes != null && minutes in 1..240) {
                    val grant = if (id != null && date != null) Grant(id, profileId, date, minutes, at) else null
                    grantHandler(minutes, profileId, grant)
                    respond(200, "granted")
                } else respond(400, "bad minutes")
            }
            // "Update now" from the phone. This device fetches version.json,
            // downloads the APK and puts the system installer's prompt on its
            // own screen; whoever holds the remote confirms it. Nothing over
            // the LAN can press that prompt, which is the point — an admin
            // token gets to ask, not to change what is installed on the TV.
            //
            // Always 200 with a JSON status, never 4xx/5xx for the outcomes:
            // "busy", "off" and "failed" are answers about this device, not
            // about the request, and the phone prints them in plain words.
            // The body is ignored and drained (an old client might send `{}`).
            // Rate limit: one in flight per device (RemoteUpdate's gate); a
            // second request during a download answers {"status":"busy"}.
            method == "POST" && path == "/check-updates" -> {
                discardBody()
                respond(200, onUpdateRequested())
            }
            else -> respond(404, "not found")
        }
    }

    /**
     * What `POST /pair-request` decided about a phone, and the word it
     * answers with. [grants] says whether the phone leaves holding a
     * credential it did not hold when it asked.
     */
    internal enum class PairVerdict(val wire: String, val grants: Boolean) {
        /** Already approved here: told so, and given nothing new. */
        KNOWN("approved", false),

        /**
         * A phone already manages this device, so the request waits in the
         * pending list for an admin to approve it on their own phone.
         */
        PENDING("pending", false),

        /**
         * The first phone of an unmanaged device, while its QR is on screen,
         * becomes its admin. The only arm anywhere in the product that grants
         * a credential to a caller holding none, which is why it is decided
         * here and nowhere else (guard 89).
         */
        BOOTSTRAP("approved", true),

        /**
         * Nobody manages this device and its QR is not up: said plainly,
         * rather than parking the request where no one can ever reach it.
         */
        CLOSED("closed", false)
    }

    companion object {
        /** Where the server may live: first free port wins. One spelling for
         *  the bind loop and the re-discovery sweep, so they can't drift. */
        val PORT_RANGE = 8765..8775

        /**
         * The port this device's server actually bound, or 0 before it has.
         *
         * Read by [LanClient] to announce our address on every outbound LAN
         * call. Static rather than reached through the holder in the ui layer,
         * which data must not depend on — and there is only ever one server
         * per process, so there is nothing to disambiguate.
         */
        @Volatile
        var boundPort: Int = 0
            private set

        /** Generous for a request line or header, far below anything harmful. */
        /** One read's worth of silence before the socket gives up. */
        private const val READ_TIMEOUT_MS = 10_000L

        /**
         * The whole request — request line, headers and body.
         *
         * Thirty seconds because `/index` pushes a deep channel's whole video
         * list, a megabyte and more, from a phone that is crawling at the same
         * time over house wifi; and because a television that refuses a real
         * push is worse than one that is briefly busy.
         *
         * It exists because [READ_TIMEOUT_MS] bounds a READ and not a REQUEST.
         * A caller dribbling one byte every nine seconds resets that clock for
         * ever and holds a worker thread with it — and there are four of them,
         * on a TV, facing the whole LAN before any token is checked. Four such
         * connections and the parent's phone cannot reach the television at
         * all, with nothing on either screen to say why.
         */
        private const val REQUEST_DEADLINE_MS = 30_000L

        /**
         * The slowest a declared body may arrive and still be waited for.
         *
         * [REQUEST_DEADLINE_MS] alone is not a rule about a body: `/index`
         * pushes a deep channel's whole listing, up to [MAX_INDEX_BODY_BYTES],
         * and eight megabytes inside thirty seconds needs 2.2 Mbit/s sustained
         * across a house. A phone on the far side of a wall would be cut off
         * mid-push, the accept loop would swallow the timeout by design, and
         * the symptom is a television whose search index quietly stops
         * advancing — no message on either screen.
         *
         * So a body that declares its size buys time at this rate. A caller
         * dribbling to hold a thread still cannot: one byte every nine seconds
         * buys nine bytes of allowance, and the clock runs out anyway.
         */
        private const val MIN_BODY_BYTES_PER_SECOND = 32L * 1024

        /**
         * The ceiling on one connection, whatever it is doing.
         *
         * `soTimeout` bounds reads and does not apply to WRITES. A caller that
         * asks for `/index` and then locks its screen leaves this server's
         * worker parked in `write(payload)` with nothing to wake it — four of
         * those and the parent's phone cannot reach the television at all,
         * which is the precise outcome [REQUEST_DEADLINE_MS] was introduced to
         * prevent, on the half of the request it does not cover.
         *
         * Java offers no write timeout, so this is a watchdog that closes the
         * socket; the blocked write then throws and the worker is free. It is
         * deliberately far longer than any read deadline: it is a backstop for
         * a hang, not a policy about speed.
         */
        private const val MAX_CONNECTION_MS = 300_000L

        /**
         * How long the next blocking read may wait: whatever is left of the
         * request's budget, capped at one read's silence.
         *
         * Never zero — `Socket.setSoTimeout(0)` means *block for ever*, which
         * would turn the deadline into its exact opposite at the moment it
         * expires. Pure, and `internal`, because that inversion is the whole
         * risk here and it is the one part a JVM test can reach: the server
         * around it needs a ConfigStore, and therefore Android.
         */
        internal fun readWindowMs(nowNanos: Long, deadlineNanos: Long): Int {
            val leftMs = (deadlineNanos - nowNanos) / 1_000_000L
            return maxOf(1L, minOf(READ_TIMEOUT_MS, leftMs)).toInt()
        }

        private const val MAX_LINE_BYTES = 8 * 1024
        private const val MAX_HEADERS = 50

        /**
         * Config pushes and verdict merges are the big ones — a family with a
         * long safe-list and a season of cached verdicts still lands well
         * inside this, and it caps what a single request can make us allocate.
         */
        private const val MAX_BODY_BYTES = 1024 * 1024

        /** /index only (see the cap check): ~250 bytes/video means 1 MB tops out
         *  near 4,000 videos, and big channels go far past that. */
        private const val MAX_INDEX_BODY_BYTES = 8 * 1024 * 1024

        private const val CORE_WORKERS = 2
        private const val MAX_WORKERS = 8
        private const val MAX_QUEUED = 16

        /** How much of a refused body is read before answering (see discardBody). */
        private const val MAX_DISCARD_BYTES = 256 * 1024

        /** One /pair-request per address every few seconds is plenty. */
        internal const val PAIR_REQUEST_MIN_GAP_MS = 3_000L

        /**
         * A nudge is cheap to send and costs a full peer sweep to honour, so
         * the gap is wider than pairing's. Ten seconds still collapses a burst
         * of edits in the hub GUI into about one sweep, which is the point.
         */
        internal const val SYNC_NUDGE_MIN_GAP_MS = 10_000L

        /**
         * Whether to honour a `POST /sync-now`: 200, 403 or 429.
         *
         * Pure, and separate from the route, because this is the whole security
         * surface of the one unauthenticated write-ish endpoint on the device —
         * and `LanServer.handle` needs a Context, so nothing about it could
         * otherwise be asserted. The route is a thin caller.
         *
         * @param sinceLastFromCaller ms since this address last nudged us.
         */
        internal fun nudgeVerdict(
            hasOrigin: Boolean,
            contentType: String,
            sinceLastFromCaller: Long
        ): Int = when {
            // Drive-by defence, as on /pair-request. A page open in a browser
            // on this LAN must not be able to put every TV in the house into a
            // sweep on a timer.
            fromABrowser(hasOrigin, contentType) -> 403
            sinceLastFromCaller < SYNC_NUDGE_MIN_GAP_MS -> 429
            else -> 200
        }

        /**
         * A browser cannot send application/json cross-site without a
         * preflight, and always says where it came from, so requiring both
         * closes the no-preflight cross-site POST. One spelling for the two
         * unauthenticated writes, /sync-now and /pair-request.
         */
        private fun fromABrowser(hasOrigin: Boolean, contentType: String): Boolean =
            hasOrigin || !contentType.startsWith("application/json")

        /**
         * Whether to look at a `POST /pair-request` at all: 200, 403 or 429.
         * Pure for the reason [nudgeVerdict] is: the route needs a
         * ConfigStore, and therefore Android, and this is the whole of what
         * stands in front of the admin slot before a token is read.
         *
         * @param sinceLastFromCaller ms since this address last asked.
         */
        internal fun pairGate(hasOrigin: Boolean, contentType: String, sinceLastFromCaller: Long): Int = when {
            fromABrowser(hasOrigin, contentType) -> 403
            sinceLastFromCaller < PAIR_REQUEST_MIN_GAP_MS -> 429
            else -> 200
        }

        private val PAIR_TOKEN = Regex("^[0-9a-f]{32}$")

        /** Only a token shaped like one every build has minted is considered: 32 lowercase hex. */
        internal fun isPairToken(token: String): Boolean = PAIR_TOKEN.matches(token)

        /**
         * The first-admin bootstrap, decided: what a well-formed
         * `/pair-request` from [phoneToken] gets on a device whose approved
         * phones are [approved], while the pairing window is [windowOpen].
         *
         * The one path in the product that grants a credential to a caller
         * holding none ([PairVerdict.BOOTSTRAP]), so it is pure and pinned
         * (PairBootstrapTest) rather than eight lines inside a route the JVM
         * cannot reach. The order is the rule: a known phone is told so; a
         * managed device never bootstraps, whatever the window says; only an
         * unmanaged one with its QR up grants.
         */
        internal fun pairVerdict(phoneToken: String, approved: Set<String>, windowOpen: Boolean): PairVerdict = when {
            phoneToken in approved -> PairVerdict.KNOWN
            approved.isNotEmpty() -> PairVerdict.PENDING
            windowOpen -> PairVerdict.BOOTSTRAP
            else -> PairVerdict.CLOSED
        }

        /** Source ids are YouTube ids or URL-path forms — nowhere near this. */
        private const val MAX_SOURCE_ID_CHARS = 64

        private fun reason(code: Int): String = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            409 -> "Conflict"
            413 -> "Payload Too Large"
            429 -> "Too Many Requests"
            else -> "OK"
        }

        /** The TV's LAN IPv4, for the pairing QR. */
        fun localIp(): String? =
            NetworkInterface.getNetworkInterfaces().asSequence()
                .flatMap { it.inetAddresses.asSequence() }
                .firstOrNull { it.isSiteLocalAddress && it is java.net.Inet4Address }
                ?.hostAddress
    }
}

/**
 * How long to wait before sweeping the subnet for a device again.
 *
 * A flat five minutes was written for a phone sweeping while a parent watched
 * a settings screen. The same code now runs from a periodic worker on a TV
 * nobody is looking at, where a device that is simply switched off would cost
 * a full /24 × port-range scan on every tick, for as long as it stays off —
 * unattended, on living-room hardware, forever.
 *
 * Doubling per consecutive miss keeps the first few attempts prompt (a TV
 * rebooting, a router restarting) and lets a genuine absence go quiet.
 *
 * Backing off is close to free, because the common recovery never needs a
 * sweep at all: a device that comes back on the address it left answers
 * `fullStatus` and is found without one. A sweep is only for a device that
 * MOVED while it was away, which is the rare case.
 *
 * Kept pure, and out of [LanClient], so a JVM unit test can state the rule
 * without a Context or a network.
 */
internal object SweepBackoff {
    /** The first wait, and the one a device that was just found gets again. */
    internal const val BASE_MS = 5 * 60_000L

    /**
     * Four sweeps a day for a device that has been off for a week. Long
     * enough to be negligible, short enough that a TV moved to a new subnet
     * and left off overnight is still found the next day without anyone
     * opening settings.
     */
    internal const val MAX_MS = 6 * 60 * 60_000L

    /** [BASE_MS] doubled once per consecutive miss, capped at [MAX_MS]. */
    fun cooldownMs(misses: Int): Long {
        if (misses <= 0) return BASE_MS
        // Shift rather than pow, and clamp the shift itself: 1L shl 64 is a
        // no-op in the JVM (the count is taken mod 64), so a device missed
        // often enough would silently drop back to five minutes.
        val doubled = BASE_MS shl misses.coerceAtMost(20)
        return if (doubled <= 0L || doubled > MAX_MS) MAX_MS else doubled
    }
}

/**
 * The form factor a device reports on `/status` (`kind`).
 *
 * Three answers, deliberately coarse: a TV is what leanback mode says it is,
 * and the tablet/phone line is the 600dp one Android itself draws. Anything
 * finer would be a guess, and the list this feeds shows no badge sooner
 * than a wrong one.
 */
object DeviceKind {
    const val TV = "tv"
    const val TABLET = "tablet"
    const val PHONE = "phone"

    fun of(context: android.content.Context): String {
        val cfg = context.resources.configuration
        val tv = (context.getSystemService(android.content.Context.UI_MODE_SERVICE)
            as? android.app.UiModeManager)?.currentModeType ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        return when {
            tv -> TV
            cfg.smallestScreenWidthDp >= 600 -> TABLET
            else -> PHONE
        }
    }
}

/** Phone side: pushes to paired TVs. */
object LanClient {

    /**
     * At most this much of a peer's reply is ever read into memory.
     *
     * `ResponseBody.string()` reads whatever arrives. What is at the other
     * end of these calls is a device on a home LAN that said what it was and
     * was believed: a television, a NAS, or whatever else answered on the
     * port a QR code once named.
     *
     * The SERVER half of this file has bounded every read since it was
     * written - the request line, the header count, the body, the discard -
     * with a comment saying why, because it faces the LAN before any token is
     * checked. The client half faces the same LAN and read without a limit at
     * fifteen call sites. A peer that answers with an endless body takes the
     * phone down with it, and the phone is where a parent goes to fix things.
     *
     * The number is the server's own [MAX_INDEX_BODY_BYTES] — the largest
     * body anything in this product sends — so this side accepts no more than
     * the other side would have sent, and no legitimate reply is ever cut.
     *
     * It was briefly [MAX_BODY_BYTES] (1 MB), which is the peer's REQUEST cap
     * and bounds none of the replies this reads: `/verdicts` and
     * `/watchstate` pass a megabyte in an ordinary year of use, and a
     * truncated one parses to nothing, silently, for ever — every device
     * re-billing the AI provider for videos a peer had already judged, with
     * no message on any screen. A cap that is wrong in the small direction
     * fails quietly; this one only ever fails loudly.
     */
    private const val REPLY_CAP = 8L * 1024 * 1024

    /**
     * A peer's reply, bounded.
     *
     * `peekBody` reads at most [cap] bytes and no more. It throws what
     * `body.string()` threw — an IOException on a timeout or a reset — and
     * that is deliberate: [probeHost] catches IOException and nothing else,
     * and a version of this that swallowed the throw returned "" instead, so
     * `JSONObject("")` raised a JSONException the catch could not take. It
     * escaped the probe, cancelled the whole re-discovery sweep, and reached
     * viewModelScope with no handler — the phone dying during exactly the
     * flaky-network moment re-discovery exists to survive.
     */
    private fun okhttp3.Response.text(cap: Long = REPLY_CAP): String =
        peekBody(cap).string()

    /**
     * This device's own pairing token, stamped on every outbound call as
     * `X-Device-Id`.
     *
     * Published by [PairingStore.deviceToken] rather than injected, for the
     * same reason [LanServer.boundPort] is: this object has no Context, there
     * is one identity per process, and a caller that had to be handed it is a
     * caller that can forget.
     *
     * A hub needs this because the token it authenticates us by is one **it**
     * minted at enrolment, which no device has ever heard of — while every
     * device reads `config.deviceProfiles` by the token here. Without it the
     * hub could record a device→kid assignment only under a key nothing would
     * ever look up, and "this device is for Emma" did nothing at all.
     */
    @Volatile
    internal var selfId: String? = null

    data class DeviceStatus(
        val hash: String,
        val updatedAt: Long,
        val deviceToken: String?,
        /**
         * The peer's sync-format version, or null for a build that predates it.
         * Null means push-only: this device may send it a config but must
         * never treat what it sends back as a merge source, because a legacy
         * document restamps `updatedAt` at serialization time and therefore
         * always claims to be brand new.
         */
        val syncV: Int? = null,
        val syncHash: String? = null,
        /** The build this peer is running, for a version-skew answer. */
        val versionName: String? = null,
        /** Its versionCode, for "behind on updates" — comparable where versionName is not. */
        val versionCode: Int? = null,
        /** Whether this peer already syncs with a hub of its own. */
        val hasHub: Boolean = false,
        /** "tv", "tablet" or "phone", or null for a build that predates the key. */
        val kind: String? = null,
        /**
         * A hub saying it holds the family's API key **and serves it to this
         * caller**. False everywhere else, including on every build older than
         * the feature, which is why the phone keeps working unchanged against
         * a hub that has not been updated.
         *
         * Both halves matter. A peer that will never be given the key must
         * keep being judged on the keyless fingerprint, or it reads as out of
         * sync for ever and the reconcile takes the merge arm on every sweep.
         */
        val holdsKey: Boolean = false,
        /**
         * The fingerprint this peer computes **with** that key, which is what
         * a phone holding the same key must compare against. Null when there
         * is no shared key, and then [hash] — the keyless form, which the hub
         * advertises for ever — is the one to use.
         */
        val hashWithKey: String? = null,
        /**
         * What a hub filed this phone's own enrolment as, "parent" or
         * "device"; null from a television, and from a hub older than the key.
         * A parent's phone filed as a device is never handed the API key.
         */
        val enrolledAs: String? = null,
        /**
         * A hub's crawl ticks in a row stood aside for a child watching in a
         * browser, while it does; 0 otherwise, and from every television and
         * every hub older than the key. The hub row says it.
         */
        val crawlWaits: Int = 0
    ) {
        /**
         * Which of the two fingerprints to judge this peer on.
         *
         * [keyless] is `PairedDevice.secretless`: this phone's own record of
         * whether the peer holds the key, never the peer's claim about the
         * comparison. The peer only reports the fact ([holdsKey]); what that
         * means for a check is decided here.
         */
        fun hashFor(keyless: Boolean): String =
            if (keyless) hash else (hashWithKey ?: hash)
    }

    /**
     * What a peer said to `GET /status`.
     *
     * An answer that said no is not silence. A 401 or 403 means the peer no
     * longer trusts this phone's token, and re-pairing (or rejoining a hub)
     * is the only fix; read as "unreachable", the Devices row said "Offline —
     * open Yosemite Kids on it" and the sweep scanned the /24 for a device
     * that had answered from where it always was. Anything else that is not
     * a 2xx is [Unreachable]: a squatted port is not our device.
     */
    sealed interface StatusAnswer {
        /**
         * The status when there is one, for a caller that does not care why
         * there is not. Each such caller chooses this out loud; one that does
         * care switches on the answer.
         */
        val status: DeviceStatus? get() = null

        data class Ok(override val status: DeviceStatus) : StatusAnswer
        data class Refused(val code: Int) : StatusAnswer
        data object Unreachable : StatusAnswer
    }

    /**
     * The words for a refusal, in one place: [attempt]'s line, the sweep's
     * line and the rows all say it the same way.
     */
    const val NO_LONGER_TRUSTS = "it no longer trusts this phone"

    /**
     * Refusal episodes, one per device key, process-local like [SweepBackoff]'s
     * state.
     *
     * A refusal earns one /24 sweep and one Diag line per episode, then
     * nothing until the device answers again. Not zero sweeps: a television
     * that moved can leave a sibling Yosemite Kids device at its old address,
     * and that one answers 403 too, so the sweep is what tells the two apart.
     * Not a sweep per tick either: for a revoked device it can never succeed,
     * and the ring would fill with the same line.
     */
    internal class RefusalEpisodes {
        private val open = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        /** True when this starts an episode: sweep once, and say it once. */
        fun begin(key: String): Boolean = open.add(key)
        fun end(key: String) { open.remove(key) }
        fun isOpen(key: String): Boolean = key in open
    }

    /** The one tally, shared by the sweep and the device's own `/status`. */
    internal val refusals = RefusalEpisodes()

    /**
     * A paired device stopped answering at its stored host:port — usually a
     * DHCP re-lease after the TV sat powered off, sometimes the server binding
     * a different port in its 8765..8775 range. Sweep our own /24 for a device
     * that (a) accepts our token and (b) reports the identity we paired with,
     * and return the entry re-pointed at wherever it actually is.
     *
     * Identity is the gate against adopting the wrong device: a kid tablet and
     * the TV both accept this phone's token, and both answer /status. An
     * id-less legacy entry (pre-backfill) is only re-pointed when the sweep
     * finds exactly one candidate — ambiguity means keep the stale address and
     * let the parent re-pair, rather than silently binding to the wrong kid.
     *
     * Null result = nothing found (device off / other network) or the cooldown
     * hasn't lapsed. The cooldown keeps the periodic sync from sweeping the
     * LAN every minute while a TV is legitimately powered down.
     */
    suspend fun rediscover(device: PairedDevice): PairedDevice? = withContext(Dispatchers.IO) {
        // A hub is never swept for. Its address was typed in by a parent
        // rather than discovered, it is normally a server with a DHCP
        // reservation or a static lease, and scanning the subnet to guess at
        // something a human can retype is not a trade worth making on TV
        // hardware. If a hub really moved, it gets re-entered. Judged on the
        // identity flag, not the name: a parent can rename the hub, and a hub
        // that holds an API key is no less a hub for it.
        if (device.isHub) return@withContext null
        val now = System.currentTimeMillis()
        // Per device, not global: one cooldown for the whole list meant a
        // powered-off TV's fruitless sweep locked the kid's tablet — sitting
        // right there at a new address — out of re-discovery for five minutes.
        val key = device.key
        val last = lastSweepAt[key] ?: 0L
        if (now - last < SweepBackoff.cooldownMs(sweepMisses[key] ?: 0)) return@withContext null
        lastSweepAt[key] = now
        val prefixes = localV4Prefixes()
        if (prefixes.isEmpty()) return@withContext null

        val candidates = kotlinx.coroutines.coroutineScope {
            val gate = Semaphore(48)
            prefixes.flatMap { prefix -> (1..254).map { "$prefix.$it" } }
                .map { host ->
                    async {
                        gate.withPermit { probeHost(host, device.token) }
                    }
                }.awaitAll().filterNotNull()
        }

        // One line per sweep so "found nothing" and "found the wrong thing"
        // are distinguishable from logcat without a debugger.
        android.util.Log.i("YosemiteKids",
            "lan sweep for ${device.name}: ${candidates.size} candidate(s) " +
                candidates.joinToString { "${it.first.first}:${it.first.second}" }
        )
        val match = when {
            device.id != null -> candidates.firstOrNull { it.second == device.id }
            candidates.size == 1 -> candidates.single()
            else -> null
        } ?: run {
            // Nothing here. Wait longer before the next scan — see SweepBackoff.
            sweepMisses[key] = (sweepMisses[key] ?: 0) + 1
            return@withContext null
        }

        val (hostPort, identity) = match
        // Found: the next failure may sweep straight away — a TV that moves
        // twice in an evening (reboot, router restart) is not an attack.
        lastSweepAt.remove(key)
        sweepMisses.remove(key)
        device.copy(host = hostPort.first, port = hostPort.second, id = identity ?: device.id)
    }

    /**
     * One host's slice of the sweep: walk the server's port range in order.
     * A raw connect classifies each port BEFORE any HTTP: no SYN-ACK inside
     * the timeout means nobody lives at this address at all — skip the whole
     * host, which is what keeps a full-subnet sweep at seconds, not minutes.
     * Refused means the host is alive on some other port; connected-but-mute
     * (a hung app still holding the port) means move on to the next port —
     * an HTTP-level timeout must NOT be read as "dead host".
     */
    private fun probeHost(host: String, token: String): Pair<Pair<String, Int>, String?>? {
        for (port in LanServer.PORT_RANGE) {
            try {
                java.net.Socket().use { s ->
                    s.connect(java.net.InetSocketAddress(host, port), CONNECT_PROBE_MS)
                }
            } catch (e: java.net.SocketTimeoutException) {
                return null // dead host: don't walk ten more ports into the void
            } catch (e: java.io.IOException) {
                continue // refused: alive, just nothing on this port
            }
            try {
                scanClient.newCall(
                    Request.Builder()
                        .url("http://$host:$port/status")
                        .header("X-Token", token)
                        .build()
                ).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val json = JSONObject(resp.text())
                        return (host to port) to json.optString("token").ifEmpty { null }
                    }
                    // Answered but refused us (403: another family's device, or
                    // our approval was revoked — nothing a rescan can fix).
                    return null
                }
            } catch (e: java.io.IOException) {
                // Listening but not speaking our HTTP: try the next port.
            }
        }
        return null
    }

    /** The /24 prefixes of our own site-local IPv4 addresses ("192.168.0"). */
    private fun localV4Prefixes(): List<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .filterIsInstance<java.net.Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .map { it.hostAddress.substringBeforeLast('.') }
            .distinct()
            .toList()
    }.getOrDefault(emptyList())

    /** Sweep-only client: hundreds of probes, most of them dead addresses —
     *  the shared client's 5 s connect timeout and retry interceptor would
     *  stretch one sweep into minutes. */
    private val scanClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(400, java.util.concurrent.TimeUnit.MILLISECONDS)
        .readTimeout(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val lastSweepAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Consecutive fruitless sweeps per device; the backoff's only input. */
    private val sweepMisses = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private const val CONNECT_PROBE_MS = 400

    /**
     * The ceiling on one LAN call, end to end.
     *
     * Generous because `/index` carries a deep channel's whole listing over
     * house wifi, and short enough that a peer which stops talking mid-reply
     * cannot hold a sweep open for the life of the process. [updateClient]
     * raises it, because that call waits on a download.
     */
    private const val LAN_CALL_TIMEOUT_S = 60L

    /**
     * The LAN's own client. The shared [Http.client] is tuned for the
     * internet — 5 s connect, a retry interceptor, connection-failure retries
     * — which turns one call to a TV that is switched off into ~10 s of
     * waiting, and a settings screen that checks three things per device into
     * half a minute of "checking…". Across a living room a device answers in
     * milliseconds or not at all; a large config push still gets its read time.
     */
    private val lanClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        // The whole call, not one read of it. A read timeout is reset by every
        // byte, so a peer that trickles — a device asleep behind a NAT that
        // holds the connection, or whatever squatted the port after a DHCP
        // re-lease — answers `/status` with a 200 and then never finishes.
        // `fullStatus` never returns, `reconcile` never lets go of the sweep
        // (ConfigSync's SweepGate), and config push, verdict exchange and the
        // hub index pull are all silent no-ops until the app is force-stopped.
        // This is the server's own REQUEST_DEADLINE_MS pointed the other way.
        .callTimeout(LAN_CALL_TIMEOUT_S, java.util.concurrent.TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    /**
     * How long [checkUpdates] waits for a device's answer. The device answers
     * only once it has fetched the manifest AND downloaded the APK — tens of
     * megabytes from GitHub over home Wi-Fi — so the LAN client's 10 s read
     * timeout would give up on nearly every real update while the device
     * carried on and put the prompt up anyway, and the phone would then say
     * "failed" about an install that was waiting on the TV. Same 1.5 s
     * connect as every other LAN call: an off device is still found out fast.
     */
    internal const val UPDATE_READ_TIMEOUT_S = 180L

    private val updateClient = lanClient.newBuilder()
        .readTimeout(UPDATE_READ_TIMEOUT_S, java.util.concurrent.TimeUnit.SECONDS)
        // And the call ceiling with it: this one waits on a device fetching an
        // APK from GitHub, so the LAN default would cut it off mid-download.
        .callTimeout(UPDATE_READ_TIMEOUT_S + 30L, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /**
     * What a device said to "Update now". [status] is one of the
     * [RemoteUpdate] wire statuses, or [NO_ROUTE] — the phone's own word for
     * a 404, which is what a build older than the route answers. Kept apart
     * from `off`: that build may well offer the update on its own screen.
     */
    data class UpdateAnswer(val status: String, val versionName: String?, val versionCode: Int?)

    const val NO_ROUTE = "no-route"

    /**
     * Ask a device to fetch and offer its update. Null = unreachable, or an
     * answer that was neither JSON nor a 404 (a 403 means our approval was
     * dropped, and re-pairing is the fix — as for every other call).
     */
    suspend fun checkUpdates(device: PairedDevice): UpdateAnswer? = withContext(Dispatchers.IO) {
        runCatching {
            raw(device.host, device.port, "POST", "/check-updates", "{}", device.token, updateClient)
                .use { resp ->
                    when {
                        resp.code == 404 -> UpdateAnswer(NO_ROUTE, null, null)
                        !resp.isSuccessful -> null
                        else -> {
                            val json = JSONObject(resp.text())
                            UpdateAnswer(
                                json.getString("status"),
                                json.optString("versionName").ifEmpty { null },
                                if (json.has("versionCode")) json.optInt("versionCode") else null
                            )
                        }
                    }
                }
        }.getOrNull()
    }

    /**
     * Status including the device's own identity token (for profile
     * assignment), as a [StatusAnswer]: a refusal is its own answer, never
     * folded into "unreachable".
     */
    suspend fun fullStatus(device: PairedDevice): StatusAnswer = withContext(Dispatchers.IO) {
        runCatching {
            request(device, "GET", "/status", null).use { resp ->
                if (!resp.isSuccessful) {
                    android.util.Log.i("YosemiteKids", "status ${device.name}: HTTP ${resp.code}"
                    )
                    // A 401 or 403 is the peer saying it no longer trusts this
                    // token, which re-pairing fixes and nothing else will.
                    // Anything else (a squatted port answering 404) is not our
                    // device, and reads as unreachable.
                    return@withContext if (resp.code == 401 || resp.code == 403) {
                        StatusAnswer.Refused(resp.code)
                    } else StatusAnswer.Unreachable
                }
                val json = JSONObject(resp.text())
                StatusAnswer.Ok(DeviceStatus(
                    json.getString("hash"),
                    json.optLong("updatedAt", 0L),
                    json.optString("token").ifEmpty { null },
                    syncV = if (json.has("syncV")) json.optInt("syncV") else null,
                    syncHash = json.optString("syncHash").ifEmpty { null },
                    // Both already on the wire and both were being dropped.
                    // The version is how "pushed, still out of sync" gets to
                    // be answered as version skew instead of guessed at.
                    // A hub is not an APK: it names its build `hubVersion`
                    // and sends no versionCode. Folded into the one field, so
                    // every line that shows a peer's build shows the hub's
                    // too; behind() judges it by name, because this phone
                    // filed it as a hub (PairedDevice.isHub).
                    versionName = json.optString("versionName").ifEmpty { json.optString("hubVersion") }.ifEmpty { null },
                    versionCode = if (json.has("versionCode")) json.optInt("versionCode") else null,
                    hasHub = json.optBoolean("hub", false),
                    kind = json.optString("kind").ifEmpty { null },
                    holdsKey = json.optBoolean("holdsKey", false),
                    hashWithKey = json.optString("hashWithKey").ifEmpty { null },
                    enrolledAs = json.optString("enrolledAs").ifEmpty { null },
                    crawlWaits = json.optInt("crawlWaits", 0)
                ))
            }
        }.getOrDefault(StatusAnswer.Unreachable)
    }

    /**
     * Make [call] against [device] and record WHY it failed.
     *
     * Every one of these used to be `runCatching { … }.getOrDefault(false)`,
     * which makes a 403 - an approval this device has dropped, where the only
     * fix is re-pairing - indistinguishable from a television that is asleep,
     * where the fix is nothing at all. Neither reached `Diag`, so "why did the
     * TV not update?" left no trace on the phone and none on the hub, which
     * the ring drains to.
     *
     * Still a Boolean to every caller: the sweep's shape does not change. What
     * changes is that a refusal is now written down, with its code, beside the
     * device it came from.
     */
    private fun attempt(device: PairedDevice, what: String, call: () -> okhttp3.Response): Boolean =
        runCatching {
            call().use { resp ->
                if (!resp.isSuccessful) {
                    // 401 or 403 is a dropped approval, never a network fault,
                    // and this line is drawn on the Devices page: say which.
                    val trust = if (resp.code == 401 || resp.code == 403) " — $NO_LONGER_TRUSTS" else ""
                    Diag.w("$what to ${device.name} was refused with HTTP ${resp.code}$trust")
                }
                resp.isSuccessful
            }
        }.onFailure {
            // Unreachable is ordinary for a sleeping television, so this is a
            // warning and not an error - but it is the difference between "it
            // is asleep" and "it stopped trusting this phone", and a parent
            // reading the device page deserves to be able to tell.
            // Diag appends the exception's class and message itself.
            Diag.w("$what to ${device.name} could not be sent", it)
        }.getOrDefault(false)

    suspend fun pushConfig(device: PairedDevice, configJson: String): Boolean =
        withContext(Dispatchers.IO) {
            attempt(device, "the settings") { request(device, "POST", "/config", configJson) }
        }

    /**
     * Drain this device's diagnostic ring into a hub (`POST /report`). Only
     * a hub answers it; a television or a phone is on `DEVICE_ONLY`'s other
     * side and would 404. True when the hub took it, so the caller can mark
     * those entries sent.
     */
    suspend fun report(device: PairedDevice, body: String): Boolean =
        withContext(Dispatchers.IO) {
            // Deliberately NOT through attempt(): this is what drains the ring,
            // and a failure that wrote to the ring would refill what it is
            // emptying - once per sweep, for ever, on a hub that is down.
            runCatching {
                request(device, "POST", "/report", body).use { it.isSuccessful }
            }.getOrDefault(false)
        }

    /**
     * Hand a device the hub it should sync with.
     *
     * Brokered rather than done on the device, because a TV has no settings
     * UI to type an address into. The token is minted by this phone against
     * the hub and belongs to that device alone.
     */
    suspend fun sendHubDetails(
        device: PairedDevice,
        hubHost: String,
        hubPort: Int,
        hubToken: String
    ): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("host", hubHost).put("port", hubPort).put("token", hubToken)
            .toString()
        attempt(device, "the hub's address") { request(device, "POST", "/join-hub", body) }
    }

    /**
     * Undo the above: the device drops its hub entries, and then takes itself
     * off the hub with its own token (LanServer's `/leave-hub`). Called by
     * HubEnrolment.leave for "Stop using it everywhere", and by the sweep or
     * "Connect my TVs" for a device that was off at the time and is owed it
     * (`hub_leave_owed`).
     * An empty body: the route reads none (see [leave]).
     */
    suspend fun clearHub(device: PairedDevice): Boolean = withContext(Dispatchers.IO) {
        attempt(device, "leaving the hub") { request(device, "POST", "/leave-hub", "") }
    }

    /** The device's full config JSON (channels, blocks, safe-list, rules), or null. */
    suspend fun fetchConfig(device: PairedDevice): String? = withContext(Dispatchers.IO) {
        runCatching {
            request(device, "GET", "/config", null).use { resp ->
                if (resp.isSuccessful) resp.text() else null
            }
        }.getOrNull()
    }

    /** Pause/resume what the TV is playing. False when unreachable or idle. */
    suspend fun playerCommand(device: PairedDevice, cmd: String): Boolean =
        withContext(Dispatchers.IO) {
            attempt(device, "the player command") { request(device, "POST", "/player?cmd=$cmd", "") }
        }

    /**
     * The fast path for a device that is awake: the tap lands now rather than
     * at its next sync. [grant] rides along so the device counts this tap
     * once whichever arrives first, the call or the config that carries it.
     */
    suspend fun grant(
        device: PairedDevice,
        minutes: Int,
        profileId: String? = null,
        grant: Grant? = null
    ): Boolean =
        withContext(Dispatchers.IO) {
            val profileParam = profileId?.let { "&profile=$it" } ?: ""
            val grantParam = grant?.let { "&id=${it.id}&date=${it.date}&at=${it.at}" } ?: ""
            attempt(device, "the extra minutes") {
                request(device, "POST", "/grant?minutes=$minutes$profileParam$grantParam", "")
            }
        }

    /** Ask a TV to pair; returns "approved", "pending", or null (unreachable). */
    suspend fun requestPairing(host: String, port: Int, myName: String, myToken: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                raw(host, port, "POST", "/pair-request",
                    JSONObject().put("name", myName).put("token", myToken).toString(), null
                ).use { resp ->
                    if (!resp.isSuccessful) null
                    else JSONObject(resp.text()).optString("status").ifEmpty { null }
                }
            }.getOrNull()
        }

    /** Poll our request's fate: "approved", "pending", or "unknown" (denied). */
    suspend fun pairStatus(host: String, port: Int, myToken: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                raw(host, port, "GET", "/pair-status?me=$myToken", null, null).use { resp ->
                    if (!resp.isSuccessful) null
                    else JSONObject(resp.text()).optString("status").ifEmpty { null }
                }
            }.getOrNull()
        }

    /** Pending pairing requests on a TV (approver's view): name to token. */
    suspend fun pendingRequests(device: PairedDevice): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "GET", "/pair-pending", null).use { resp ->
                    if (!resp.isSuccessful) return@withContext emptyList()
                    val arr = org.json.JSONArray(resp.text())
                    (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        o.getString("name") to o.getString("token")
                    }
                }
            }.getOrDefault(emptyList())
        }

    /** The looks a kid chose on that device and the phone hasn't adopted yet (`{}` when none); null when unreachable. */
    suspend fun looks(device: PairedDevice): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "GET", "/looks", null).use { resp ->
                    if (resp.isSuccessful) resp.text() else null
                }
            }.getOrNull()
        }

    /** Raw stats JSON from a device (for one kid when [profileId] is set), or null when unreachable. */
    suspend fun stats(device: PairedDevice, profileId: String? = null): String? =
        withContext(Dispatchers.IO) {
            val query = profileId?.let { "?profile=$it" } ?: ""
            runCatching {
                request(device, "GET", "/stats$query", null).use { resp ->
                    if (resp.isSuccessful) resp.text() else null
                }
            }.getOrNull()
        }

    /**
     * Ask a device to play a video now. True = it started; false = refused
     * (blocked there, nothing on screen to play it) or unreachable.
     */
    suspend fun play(device: PairedDevice, req: RemotePlayerControl.PlayRequest): Boolean =
        withContext(Dispatchers.IO) {
            val body = JSONObject()
                .put("url", req.url)
                .put("title", req.title)
                .put("channel", req.channel)
                .put("thumb", req.thumb ?: "")
                .put("timePercent", req.timePercent)
                .toString()
            attempt(device, "the video to play") { request(device, "POST", "/play", body) }
        }

    /**
     * What a peer said to being left. Five answers, because each needs a
     * different sentence and a different action, and a Boolean collapsing
     * them was the bug: a hub answering 404 read as "best effort" and kept
     * serving the key to a phone that had disconnected.
     */
    enum class LeaveAnswer {
        /** It forgot this credential. */
        LEFT,

        /** A television whose only admin is this phone (409): leaving would strand it. */
        LAST_ADMIN,

        /** It had already forgotten this phone (401/403). */
        ALREADY_GONE,

        /** A build too old for the route (404, or an older hub's 405 from its page). */
        NO_ROUTE,

        /** Nothing answered, or something else did. */
        UNREACHABLE
    }

    /**
     * The code to [LeaveAnswer], pure so a JVM test states it. An older hub
     * answers a POST it does not know with 405 from its catch-all page, which
     * is why 405 is [LeaveAnswer.NO_ROUTE] and not unreachable.
     */
    internal fun leaveAnswer(code: Int): LeaveAnswer = when (code) {
        in 200..299 -> LeaveAnswer.LEFT
        409 -> LeaveAnswer.LAST_ADMIN
        401, 403 -> LeaveAnswer.ALREADY_GONE
        404, 405 -> LeaveAnswer.NO_ROUTE
        else -> LeaveAnswer.UNREACHABLE
    }

    /**
     * Give up this phone's credential on [device], in the word each kind of
     * peer understands: a hub forgets an enrolment at `POST /unenrol`, with
     * the token it revokes; a television drops an approval at
     * `/admin-leave`. A hub answers `/admin-leave` with a 404 (it is in
     * `HubServer.DEVICE_ONLY`), which is how the phone's Disconnect used to
     * revoke nothing while its PARENT enrolment kept being served the API
     * key. Guard 90 holds this to naming both words and dispatching on isHub.
     */
    suspend fun leave(device: PairedDevice): LeaveAnswer = withContext(Dispatchers.IO) {
        val path = if (device.isHub) "/unenrol" else "/admin-leave"
        // An empty body, still typed application/json (which /unenrol requires):
        // neither route reads one, and unread bytes on a device's socket turn
        // its answer into a reset (LanServer.discardBody).
        runCatching { request(device, "POST", path, "").use { leaveAnswer(it.code) } }.getOrElse { LeaveAnswer.UNREACHABLE }
    }

    suspend fun fetchWatchState(device: PairedDevice): String? = withContext(Dispatchers.IO) {
        runCatching {
            request(device, "GET", "/watchstate", null).use { resp ->
                if (resp.isSuccessful) resp.text() else null
            }
        }.getOrNull()
    }

    suspend fun pushWatchState(device: PairedDevice, json: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "POST", "/watchstate", json).use { it.isSuccessful }
            }.getOrDefault(false)
        }

    /** A device's AI screening verdicts, or null (unreachable, or a pre-verdict-sharing build). */
    suspend fun fetchVerdicts(device: PairedDevice): String? = withContext(Dispatchers.IO) {
        runCatching {
            request(device, "GET", "/verdicts", null).use { resp ->
                if (resp.isSuccessful) resp.text() else null
            }
        }.getOrNull()
    }

    suspend fun pushVerdicts(device: PairedDevice, json: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "POST", "/verdicts", json).use { it.isSuccessful }
            }.getOrDefault(false)
        }

    /**
     * A peer's watch ledger, or null when it is unreachable or on a build that
     * predates the route.
     *
     * Null is not an error worth surfacing: a device that cannot say how many
     * minutes a kid spent elsewhere enforces its own count, which is exactly
     * what every family has today. Shared scope degrades to device-local and
     * is never stricter than the behaviour it replaced.
     */
    suspend fun fetchUsage(device: PairedDevice): String? = withContext(Dispatchers.IO) {
        runCatching {
            request(device, "GET", "/usage", null).use { resp ->
                if (resp.isSuccessful) resp.text() else null
            }
        }.getOrNull()
    }

    /** Our own cells, to a peer. Device-initiated, like everything else here. */
    suspend fun pushUsage(device: PairedDevice, json: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "POST", "/usage", json).use { it.isSuccessful }
            }.getOrDefault(false)
        }

    /**
     * A peer's per-source index status (hashes), or null when unreachable.
     *
     * @param pull true when this device takes its index FROM [device] rather
     *   than comparing before a push. The header is what arms a hub to claim
     *   the master slot (HubTokens.armed): a hub nobody pulls from never takes
     *   the crawl away from the phone still doing it.
     */
    suspend fun indexStatus(device: PairedDevice, pull: Boolean = false): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val headers = if (pull) mapOf("X-Index-Pull" to "1") else emptyMap()
                request(device, "GET", "/index-status", null, headers).use { resp ->
                    if (resp.isSuccessful) resp.text() else null
                }
            }.getOrNull()
        }

    /**
     * One indexed source from a peer, in the wire format /index speaks (state
     * line, then the video array), or null when it has none or is unreachable.
     * The pull half of the index: what a device fetches from the hub after
     * [indexStatus] said a source differs.
     */
    suspend fun fetchIndexSource(device: PairedDevice, sourceId: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "GET", "/index?source=$sourceId", null).use { resp ->
                    if (resp.isSuccessful) resp.text() else null
                }
            }.getOrNull()
        }

    /**
     * What a hub answered to `GET /index-unscreened`: its status, and the page
     * when it sent one. A hub older than the route answers it from its
     * `/index` context with a 400, or older still with the console's HTML;
     * both are a null page ([CatalogueQueue.parse]).
     */
    data class CatalogueReply(val code: Int, val page: CatalogueQueue.Page?)

    /**
     * Up to [limit] of [device]'s unscreened catalogue rows, leased to this
     * phone, or only the count for a [limit] of 0. Null when the hub did not
     * answer. Only [CatalogueSweep] asks (guard 91): the parent's opt-in and
     * the gap between batches are decided there.
     */
    suspend fun indexUnscreened(device: PairedDevice, limit: Int): CatalogueReply? =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "GET", "/index-unscreened?limit=$limit", null).use { resp ->
                    CatalogueReply(resp.code, if (resp.isSuccessful) CatalogueQueue.parse(resp.text()) else null)
                }
            }.getOrNull()
        }

    /** Push one indexed source (state line + video array) to a device. */
    suspend fun pushIndexSource(device: PairedDevice, sourceId: String, body: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "POST", "/index?source=$sourceId", body).use { it.isSuccessful }
            }.getOrDefault(false)
        }

    /** Approved admin phones on a TV: name to token. */
    suspend fun admins(device: PairedDevice): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "GET", "/admins", null).use { resp ->
                    if (!resp.isSuccessful) return@withContext emptyList()
                    val arr = org.json.JSONArray(resp.text())
                    (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        o.getString("name") to o.getString("token")
                    }
                }
            }.getOrDefault(emptyList())
        }

    suspend fun revokeAdmin(device: PairedDevice, token: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "POST", "/admin-revoke?token=$token", "").use { it.isSuccessful }
            }.getOrDefault(false)
        }

    suspend fun approveRequest(device: PairedDevice, token: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "POST", "/pair-approve?token=$token", "").use { it.isSuccessful }
            }.getOrDefault(false)
        }

    suspend fun denyRequest(device: PairedDevice, token: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                request(device, "POST", "/pair-deny?token=$token", "").use { it.isSuccessful }
            }.getOrDefault(false)
        }

    private fun request(
        device: PairedDevice, method: String, path: String, body: String?,
        headers: Map<String, String> = emptyMap()
    ) = raw(device.host, device.port, method, path, body, device.token, headers = headers)

    private fun raw(
        host: String, port: Int, method: String, path: String, body: String?, token: String?,
        client: okhttp3.OkHttpClient = lanClient,
        headers: Map<String, String> = emptyMap()
    ) = client.newCall(
        Request.Builder()
            .url("http://$host:$port$path")
            .apply { token?.let { header("X-Token", it) } }
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            // Where to reach us back. A hub records this against our token so
            // it can push an edit made in its own admin pages, instead of
            // sitting on it until we next happen to ask. Our address it can
            // see; the port it cannot — an inbound connection's source port is
            // ephemeral. Sent on every call, so a DHCP move or a port change
            // corrects itself on the next sync rather than needing a re-pair.
            //
            // A claim, not a credential: it says only where to deliver a
            // config this peer already trusts us to send, and the recipient
            // still authenticates every push. Omitted before our own server
            // has bound, when there would be nowhere to deliver to.
            .apply {
                LanServer.boundPort.takeIf { it > 0 }
                    ?.let { header("X-Device-Port", it.toString()) }
                // And who we are. Same shape and the same kind of claim as
                // the port: the hub authenticates us by a token it minted
                // itself, so this is the only way it can learn the identity
                // every device actually reads deviceProfiles by. A liar
                // holding an enrolment token could already rewrite the whole
                // config, so claiming another device's id buys nothing it
                // did not already have; the hub keeps the first identity it
                // hears under an enrolment and flags a second.
                selfId?.takeIf { it.isNotBlank() }
                    ?.let { header("X-Device-Id", it) }
                // And which build we are. The hub keeps it per enrolment, so
                // its console can say when a device is newer than the hub: the
                // one state in which a save there can drop a setting, because
                // the hub writes the document back in its own build's shape.
                // A claim like the two above, and a TV ignores it.
                header("X-Device-Build", io.yosemitekids.app.BuildConfig.VERSION_NAME)
            }
            .method(method, body?.toRequestBody("application/json".toMediaType()))
            .build()
    ).execute()
}
