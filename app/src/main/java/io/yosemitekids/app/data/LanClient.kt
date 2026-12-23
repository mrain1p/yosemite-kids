package io.yosemitekids.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * App-lifetime scope for fire-and-forget LAN pushes. Config syncs must survive
 * the settings UI closing — a composable-tied scope would cancel them mid-push.
 */
object LanPushScope {
    val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
    )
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
                request(device, "GET", IndexSourceParam.path(sourceId), null).use { resp ->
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
                request(device, "POST", IndexSourceParam.path(sourceId), body).use { it.isSuccessful }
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
