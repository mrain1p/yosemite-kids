package io.yosemitekids.app.data

import kotlinx.coroutines.Dispatchers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Joining a Docker hub.
 *
 * Two steps, and the split is the security: the device asks to join and is
 * given a code, then a human holding the hub's admin secret approves that
 * code. The code proves someone is at the device; the admin token proves they
 * may add one. Neither alone is enough.
 *
 * What comes back is an ordinary [PairedDevice]. That is the whole trick — the
 * hub answers `/status` and `/config` exactly as a TV does, so once it is in
 * the paired list the existing reconcile treats it as a peer and no sync code
 * had to learn anything new.
 */
object HubEnrolment {

    /**
     * The port a hub listens on unless its compose file says otherwise —
     * the bottom of the range the app's own LAN server uses, so a parent
     * who has seen one number has seen both. The join form assumes it when
     * the address typed carries none; the hub card omits it when it holds.
     */
    const val DEFAULT_PORT = 8765

    /**
     * Its own client rather than [Http.client]: a hub is on the LAN or one hop
     * away, so the internet client's five-second connect and retry
     * interceptor would turn "wrong address" into a ten-second wait behind a
     * spinner. Same reasoning as `LanClient`'s own client.
     */
    private val client = okhttp3.OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    /** Why joining failed, in terms a parent can act on. */
    sealed interface Failure {
        /** Nothing answered — wrong address, hub not running, different network. */
        data object Unreachable : Failure
        /** Something answered but it is not a Yosemite Kids hub. */
        data object NotAHub : Failure
        /**
         * The secret was refused.
         *
         * One case, not two, because there is one header: the hub decides
         * whether what arrived was the password or the recovery token
         * ([HubTokens.verifyAdminSecret] on that side), and this phone never
         * asks a parent which of the two they are holding.
         */
        data object BadAdminSecret : Failure
        /**
         * Too many wrong secrets: the hub is refusing every attempt, the
         * right one included, for [retryAfterSeconds].
         *
         * Its own case because 429 used to arrive here as [NotAHub] —
         * "something answered, but it isn't a Yosemite Kids hub" — which sends
         * a parent to check an address that was right all along, while the
         * lockout they actually hit doubles behind them.
         */
        data class Throttled(val retryAfterSeconds: Int) : Failure
        /** The hub refused the code: expired, or too many wrong guesses. */
        data class Refused(val reason: String) : Failure
    }

    class HubError(val failure: Failure) : Exception(failure.toString())

    /**
     * What a hub says about itself before anyone has authenticated: whether it
     * has been claimed with a password.
     *
     * The only thing it decides is which word the phone's one secret field
     * uses. A hub too old to answer `/setup` reads as `hasPassword = false`,
     * which is what it is — that build has no password to have.
     */
    data class Setup(val hasPassword: Boolean)

    /**
     * [host] may be typed by a parent, so it is accepted in the forms people
     * actually write: bare address, with a port, or with a scheme.
     */
    private fun base(host: String, port: Int): String {
        val trimmed = host.trim().removeSuffix("/")
        val withScheme = if (trimmed.startsWith("http")) trimmed else "http://$trimmed"
        // A port already in the address wins over the field, since someone who
        // typed one meant it.
        return if (Regex(":\\d+$").containsMatchIn(withScheme)) withScheme else "$withScheme:$port"
    }

    /**
     * Is something there, is it a Yosemite Kids hub, and has it been claimed?
     *
     * `/health` answers the first two, as it always has. `/setup` answers the
     * third, unauthenticated and with exactly one key, so the field a parent
     * is about to type into can be labelled correctly before they type.
     *
     * A hub older than `/setup` does not 404 it: `HubServer` registers `"/"`
     * last, so an unknown GET comes back 200 with the admin page's HTML. That
     * is why this reads the body rather than the status — anything that is not
     * the one JSON object means "no password", which is the truth on every
     * build that predates one.
     */
    suspend fun probe(host: String, port: Int): Result<Setup> = withContext(Dispatchers.IO) {
        runCatching {
            val root = base(host, port)
            val req = okhttp3.Request.Builder().url("$root/health").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw HubError(Failure.NotAHub)
            }
            Setup(hasPassword = get(root, "/setup").let { (status, body) ->
                status == 200 && runCatching { JSONObject(body).optBoolean("password") }.getOrDefault(false)
            })
        }.recoverCatching { e ->
            throw if (e is HubError) e else HubError(Failure.Unreachable)
        }
    }

    /**
     * Join, and come back as a paired device.
     *
     * [deviceName] is what the hub will show beside this device's changes, so
     * it is the phone's name rather than anything generated.
     */
    suspend fun join(
        host: String,
        port: Int,
        adminToken: String,
        deviceName: String
    ): Result<PairedDevice> = withContext(Dispatchers.IO) {
        runCatching {
            val root = base(host, port)

            // A parent's phone, said by the thing holding the admin secret —
            // which here is this phone, and it is entitled to. It is what
            // decides whether the hub ever serves this device the API key.
            val token = mint(root, adminToken, deviceName, PARENT)

            // Stored like any other peer. From here the ordinary reconcile
            // takes over — the hub is simply a device that never sleeps.
            PairedDevice(
                name = PairedDevice.HUB_NAME,
                host = host.trim().removePrefix("http://").removePrefix("https://")
                    .substringBefore(':').removeSuffix("/"),
                port = Regex(":(\\d+)$").find(host.trim())?.groupValues?.get(1)?.toIntOrNull() ?: port,
                token = token,
                // Recorded now, by the side that knows: this is a hub, and
                // this phone put it in the list. Nothing the peer says can
                // set that.
                isHub = true,
                // Keyless until the hub's own /status says otherwise. A hub
                // with no key store strips the API key before writing, so its
                // fingerprint is the keyless one and comparing it against this
                // phone's full form could never match. The sweep flips this
                // from `holdsKey` — which is a claim about the peer's own
                // storage and not about this phone's checks.
                secretless = true
            )
        }.recoverCatching { e ->
            throw if (e is HubError) e else HubError(Failure.Unreachable)
        }
    }

    /**
     * Mint a hub token for a device that is not this phone.
     *
     * A TV cannot enrol itself: its entire parent settings screen is a QR
     * code, so there is no field to type a hub address into, and a remote is
     * the worst imaginable way to enter one. This phone is already paired
     * with both the TV and the hub, so it does the introduction.
     *
     * [deviceName] is what the hub lists the device as, so it should be the
     * name the parent already calls it — "Living Room", not a token.
     */
    suspend fun tokenFor(
        host: String,
        port: Int,
        adminToken: String,
        deviceName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        // A kid's screen. It is handed its API key by this phone, so it has no
        // reason to be handed one by the hub as well.
        runCatching { mint(base(host, port), adminToken, deviceName, DEVICE) }
            .recoverCatching { e -> throw if (e is HubError) e else HubError(Failure.Unreachable) }
    }

    /**
     * What disconnecting from a hub did. [hub] is what the hub said to this
     * phone's own `/unenrol`; [told] are the devices that now no longer use
     * it (or never did), [missed] the ones that did not answer and are owed
     * the message, [untrusted] the ones that refused this phone and so could
     * not be told. Names, for the sentence; the debt is written by key.
     */
    data class HubLeave(
        val hub: LanClient.LeaveAnswer,
        val told: List<String>,
        val missed: List<String>,
        val untrusted: List<String>,
        val everywhere: Boolean
    )

    /**
     * Disconnect this phone from [hub] and, when [everywhere], every device it
     * manages too.
     *
     * Devices first, then this phone: once this phone has left, its devices
     * would still be pointed at the hub with nobody left to tell them. Each
     * device that answers and still syncs with the hub is told `/leave-hub`
     * (LanClient.clearHub), and then takes itself off the hub with its own
     * token. One that is off is owed it (`hub_leave_owed`, settled by
     * ConfigSync's sweep, or by "Connect my TVs" before it hands the device a
     * hub: [hubAfterDebt]). Every call runs phone to device or
     * device to hub with that device's own credential, so the hub still
     * initiates nothing (guard 7).
     *
     * "Just this phone" is everywhere = false: a co-parent disconnecting
     * their own phone must not take the household's televisions off the hub.
     */
    suspend fun leave(pairing: PairingStore, hub: PairedDevice, everywhere: Boolean): HubLeave =
        withContext(Dispatchers.IO) {
            leave(pairing.paired(), hub, everywhere, pairing::removePaired) { owed -> pairing.oweHubLeave(owed) }
        }

    /** [leave] over plain collaborators, so a JVM test can drive it against a real hub. */
    internal suspend fun leave(
        paired: List<PairedDevice>,
        hub: PairedDevice,
        everywhere: Boolean,
        forget: (String) -> Unit,
        owe: (Collection<String>) -> Unit
    ): HubLeave {
        val told = mutableListOf<String>()
        val missed = mutableListOf<PairedDevice>()
        val untrusted = mutableListOf<String>()
        if (everywhere) {
            for (d in paired.filterNot { it.isHub }) {
                when (val a = LanClient.fullStatus(d)) {
                    is LanClient.StatusAnswer.Ok ->
                        if (!a.status.hasHub || LanClient.clearHub(d)) told += d.name else missed += d
                    is LanClient.StatusAnswer.Refused -> untrusted += d.name
                    LanClient.StatusAnswer.Unreachable -> missed += d
                }
            }
        }
        val answer = LanClient.leave(hub)
        forget(hub.key)
        owe(missed.map { it.key })
        return HubLeave(answer, told, missed.map { it.name }, untrusted, everywhere)
    }

    /**
     * Whether [device] still has a hub of its own once any leave it is owed
     * has been delivered: "Connect my TVs" asks this before skipping a device
     * that answers `hub: true`.
     *
     * A device that was off when this phone stopped using a hub still points
     * at that hub, and its `/status` says so for as long as the hub does not
     * refuse it, which a hub that is gone never does. Read as "already done",
     * it never joined the family's new hub and nothing said so. Told to leave
     * first and settled, it is handed the new hub like any other; settled
     * before the new hub reaches it, so the sweep cannot then tell it to drop
     * that one. A device owed nothing answers as it did.
     *
     * @return the device's hub, or null when it is owed a leave, still points
     *   at the old hub and could not be told (counted as missed).
     */
    internal suspend fun hubAfterDebt(
        device: PairedDevice,
        hasHub: Boolean,
        owed: Set<String>,
        clear: suspend (PairedDevice) -> Boolean,
        settle: (Collection<String>) -> Unit
    ): Boolean? {
        if (device.key !in owed) return hasHub
        if (hasHub && !clear(device)) return null
        settle(listOf(device.key))
        return false
    }

    /**
     * Join [stale]'s hub again as a parent, in place: the answer to a hub row
     * that reads "No longer knows this phone" (the console removed it), and
     * to a phone the hub filed as a kid's device, which it never hands the
     * AI key (`enrolledAs` on `/status`; an enrolment from before kinds).
     *
     * The new enrolment first, then the old one given up with its own token
     * (`/unenrol`; a 401 when the console already removed it, which is
     * fine), then the entry re-pointed. In that order, so a refused secret
     * leaves this phone exactly as it was, and a hub never lists the phone
     * twice for longer than one call. The entry keeps its name and identity,
     * so the row, its master mark and anything keyed by it stay put.
     */
    suspend fun rejoin(pairing: PairingStore, stale: PairedDevice, secret: String): Result<PairedDevice> =
        withContext(Dispatchers.IO) {
            rejoin(stale, secret, pairing.myName()) { fresh -> pairing.replacePaired(stale, fresh) }
        }

    /** [rejoin] over plain collaborators, so a JVM test can drive it against a real hub. */
    internal suspend fun rejoin(
        stale: PairedDevice,
        secret: String,
        deviceName: String,
        replace: (PairedDevice) -> Unit
    ): Result<PairedDevice> =
        join(stale.host, stale.port, secret, deviceName).map { joined ->
            LanClient.leave(stale)
            joined.copy(name = stale.name, id = stale.id).also(replace)
        }

    /**
     * What is being enrolled, as the hub's `/approve` spells it. The hub fails
     * closed on anything it does not recognise, so an older hub simply files
     * everything as a device and serves nobody a key — which is what it did
     * before this existed.
     */
    private const val PARENT = "parent"
    private const val DEVICE = "device"

    /** enrol + approve, shared by [join] and [tokenFor] so they cannot drift. */
    private fun mint(root: String, adminToken: String, deviceName: String, kind: String): String {
        val code = post(root, "/enrol", JSONObject().put("name", deviceName).toString(), null)
            .let { (status, body) ->
                if (status != 200) throw HubError(Failure.NotAHub)
                JSONObject(body).optString("code").takeIf { it.isNotBlank() }
                    ?: throw HubError(Failure.NotAHub)
            }
        return post(
            root, "/approve",
            JSONObject().put("code", code).put("kind", kind).toString(),
            adminToken
        )
            .let { (status, body) ->
                when (status) {
                    200 -> JSONObject(body).optString("token").takeIf { it.isNotBlank() }
                        ?: throw HubError(Failure.NotAHub)
                    401 -> throw HubError(Failure.BadAdminSecret)
                    // The hub's own number, not a guess: it names the wait in
                    // the body and repeats it in Retry-After, and the two are
                    // the same value. A default of a full window is the safe
                    // way round — telling a parent to come back too early is
                    // another failed attempt, which lengthens the lockout.
                    429 -> throw HubError(
                        Failure.Throttled(
                            runCatching { JSONObject(body).optInt("retryAfter") }.getOrDefault(0)
                                .takeIf { it > 0 } ?: DEFAULT_RETRY_AFTER_SECONDS
                        )
                    )
                    409 -> throw HubError(
                        Failure.Refused(JSONObject(body).optString("refused", "UNKNOWN_CODE"))
                    )
                    else -> throw HubError(Failure.NotAHub)
                }
            }
    }

    /** What to tell a parent when a 429 carries no number of its own. */
    private const val DEFAULT_RETRY_AFTER_SECONDS = 15 * 60

    /**
     * At most this much of the hub's reply is ever read into memory.
     *
     * The same rule the LAN client is held to, for the same reason: `root`
     * is an address a parent typed or a QR carried, and whatever answers on
     * it has said what it is and been believed. Nothing this file asks for is
     * larger than a claim outcome or a refusal; a body past the cap arrives
     * truncated and fails to parse, which is the right answer for a reply
     * that long.
     */
    private val REPLY_CAP = 256L * 1024

    private fun okhttp3.Response.text(): String =
        runCatching { peekBody(REPLY_CAP).string() }.getOrDefault("")

    private fun post(root: String, path: String, body: String, adminToken: String?): Pair<Int, String> {
        val req = okhttp3.Request.Builder()
            .url("$root$path")
            // One header for one secret. The hub decides whether what arrived
            // was the password or the recovery token; this side never asks a
            // parent to classify what they are holding, and never keeps it.
            .apply { adminToken?.let { header("X-Admin-Token", it) } }
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            return resp.code to resp.text()
        }
    }

    private fun get(root: String, path: String): Pair<Int, String> {
        val req = okhttp3.Request.Builder().url("$root$path").get().build()
        client.newCall(req).execute().use { resp ->
            return resp.code to resp.text()
        }
    }
}
