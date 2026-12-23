package io.yosemitekids.app.data

import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Fired on the TV when a paired phone pushes new config. */
object ConfigEvents {
    @Volatile
    var onConfigChanged: (() -> Unit)? = null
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
 *
 * [handle] reads and bounds a request — every limit on the request itself is
 * applied there, before any route or token is looked at — then [Route] says
 * what is answered and whether before the token, and [serve] answers it.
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

    /** /pair-request per caller address — one every few seconds is plenty. */
    private val pairRequests = pairRequestWindow()

    /** /sync-now per caller address. See SYNC_NUDGE_MIN_GAP_MS. */
    private val syncNudges = syncNudgeWindow()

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

    /**
     * Every (method, path) this server answers, and whether it answers a
     * caller holding no token.
     *
     * Three are open. `POST /sync-now` carries nothing and grants nothing, so
     * the worst a forged one buys is an early sync. `POST /pair-request` and
     * `GET /pair-status` are the pairing door's two halves, asking and
     * checking: approval on an admin's phone (or [pairVerdict]'s bootstrap)
     * is the security, not the route. Everything else is answered only after
     * [handle] has matched X-Token against an approved phone — one gate,
     * applied by the dispatcher, so no route can be written above it by being
     * a few lines too high in a file.
     *
     * An enum and an exhaustive `when` in [serve], not a map of handlers: a
     * map literal with two equal keys silently keeps the last, a map of
     * lambdas needs the server (and so a Context) before a test can read it,
     * and nothing makes every key have a handler. Here a route with no arm
     * does not compile, LanRouteTest pins the open set on the JVM, and guard
     * 105 holds the shape around them.
     *
     * The body cap is deliberately not read from here. It is a bound on any
     * method to /index, applied before a route is looked up, and a bound is
     * not a route decision: read from a Route, a PUT to /index would be
     * capped at a megabyte instead of eight.
     */
    internal enum class Route(val method: String, val path: String, val open: Boolean = false) {
        POST_SYNC_NOW("POST", "/sync-now", open = true),
        POST_PAIR_REQUEST("POST", "/pair-request", open = true),
        GET_PAIR_STATUS("GET", "/pair-status", open = true),
        GET_PAIR_PENDING("GET", "/pair-pending"),
        POST_PAIR_APPROVE("POST", "/pair-approve"),
        POST_PAIR_DENY("POST", "/pair-deny"),
        GET_STATS("GET", "/stats"),
        GET_LOOKS("GET", "/looks"),
        GET_WATCHSTATE("GET", "/watchstate"),
        POST_WATCHSTATE("POST", "/watchstate"),
        GET_VERDICTS("GET", "/verdicts"),
        POST_VERDICTS("POST", "/verdicts"),
        GET_USAGE("GET", "/usage"),
        POST_USAGE("POST", "/usage"),
        GET_INDEX_STATUS("GET", "/index-status"),
        GET_INDEX("GET", "/index"),
        POST_INDEX("POST", "/index"),
        GET_ADMINS("GET", "/admins"),
        POST_ADMIN_REVOKE("POST", "/admin-revoke"),
        POST_ADMIN_LEAVE("POST", "/admin-leave"),
        GET_STATUS("GET", "/status"),
        GET_CONFIG("GET", "/config"),
        POST_CONFIG("POST", "/config"),
        POST_PLAYER("POST", "/player"),
        POST_PLAY("POST", "/play"),
        POST_JOIN_HUB("POST", "/join-hub"),
        POST_LEAVE_HUB("POST", "/leave-hub"),
        POST_GRANT("POST", "/grant"),
        POST_CHECK_UPDATES("POST", "/check-updates");

        companion object {
            private val byKey = entries.associateBy { "${it.method} ${it.path}" }

            /**
             * The same answer as `method == M && path == P` for each entry: the
             * request line is split on spaces, so neither half can hold one and
             * the key splits back only one way. Case-sensitive, as `==` is.
             */
            fun of(method: String, path: String): Route? = byKey["$method $path"]
        }
    }

    /**
     * One request after [handle] has framed and bounded it: what a route may
     * read, and the three things it may do. Built from handle()'s own local
     * functions, so every bound on the socket stays where it was written and
     * the socket itself never leaves handle().
     *
     * [serve] is an extension on this, so inside it these names win over a
     * LanServer member of the same name. None exists; one added later (a
     * `respond`, a `target`) would be shadowed there, not called.
     */
    private class Exchange(
        val target: String,
        val reqToken: String?,
        val contentType: String,
        val hasOrigin: Boolean,
        private val callerOf: () -> String,
        private val respondTo: (Int, String) -> Unit,
        private val bodyOf: () -> String,
        private val discard: () -> Unit
    ) {
        /** Read off the socket only when a route asks: the two throttled open ones. */
        val callerAddress: String get() = callerOf()
        fun respond(code: Int, text: String) = respondTo(code, text)
        fun readBody(): String = bodyOf()
        fun discardBody() = discard()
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

        // The route, and whether it answers before the token: see Route. A
        // method or path it does not know is not open, so it meets the gate
        // and then a 404, the order this always had.
        val route = Route.of(method, path)
        val ex = Exchange(
            target, reqToken, contentType, hasOrigin,
            callerOf = { sock.inetAddress?.hostAddress ?: "?" },
            respondTo = ::respond, bodyOf = ::readBody, discard = ::discardBody
        )
        if (route != null && route.open) {
            ex.serve(route); return
        }

        // Everything else requires an approved phone token.
        if (reqToken == null || !pairingStore.isApproved(reqToken)) {
            discardBody()
            respond(403, "forbidden"); return
        }
        if (route == null) respond(404, "not found") else ex.serve(route)
    }

    /**
     * Answers [route]. [handle] calls this for a [Route.open] route before the
     * token is looked at, and for every other route only once the token has
     * passed: nothing in here checks one. The `when` is exhaustive, so a
     * [Route] with no arm does not compile.
     */
    private fun Exchange.serve(route: Route) {
        when (route) {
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
            Route.POST_SYNC_NOW -> {
                val caller = callerAddress
                val now = System.currentTimeMillis()
                val verdict = nudgeVerdict(hasOrigin, contentType, syncNudges.allows(caller, now))
                if (verdict != 200) {
                    discardBody()
                    respond(verdict, if (verdict == 429) "slow down" else "forbidden"); return
                }
                // Counted only on a pass: a refused nudge does not restart the wait.
                syncNudges.record(caller, now)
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
            Route.POST_PAIR_REQUEST -> {
                // Drive-by defence and the per-address throttle, decided by
                // pairGate (see its KDoc): a browser on the LAN cannot reach the
                // admin slot, and a loop cannot churn the five pending slots.
                val caller = callerAddress
                val now = System.currentTimeMillis()
                val gate = pairGate(hasOrigin, contentType, pairRequests.allows(caller, now))
                if (gate != 200) {
                    discardBody()
                    respond(gate, if (gate == 429) "slow down" else "forbidden"); return
                }
                pairRequests.record(caller, now)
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
            Route.GET_PAIR_STATUS -> {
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

            // Everything below is reached only through handle()'s token gate.
            Route.GET_PAIR_PENDING -> {
                val arr = org.json.JSONArray()
                pairingStore.pendingRequests().forEach { (token, name) ->
                    arr.put(JSONObject().put("token", token).put("name", name))
                }
                respond(200, arr.toString())
            }
            Route.POST_PAIR_APPROVE -> {
                val t = Regex("token=([0-9a-f]{32})").find(target)?.groupValues?.get(1)
                val name = pairingStore.pendingRequests()[t]
                if (t != null && name != null) {
                    pairingStore.approvePhone(t, name)
                    respond(200, "approved")
                } else respond(400, "unknown request")
            }
            Route.POST_PAIR_DENY -> {
                val t = Regex("token=([0-9a-f]{32})").find(target)?.groupValues?.get(1)
                if (t != null) {
                    pairingStore.denyRequest(t)
                    respond(200, "denied")
                } else respond(400, "bad token")
            }
            Route.GET_STATS -> {
                // A shared TV has one kid on screen but several in the family;
                // the phone names which one's day it wants to see.
                val profileId = Regex("profile=([0-9a-f]{8})").find(target)?.groupValues?.get(1)
                respond(200, statsProvider(profileId))
            }
            Route.GET_LOOKS -> respond(200, looksProvider())
            Route.GET_WATCHSTATE -> respond(200, watchStateProvider())
            Route.POST_WATCHSTATE -> {
                if (watchStateMerger(readBody())) respond(200, "merged")
                else respond(400, "bad watch state")
            }
            Route.GET_VERDICTS -> respond(200, verdictsProvider())
            Route.POST_VERDICTS -> {
                if (verdictsMerger(readBody())) respond(200, "merged")
                else respond(400, "bad verdicts")
            }
            Route.GET_USAGE -> respond(200, usageProvider())
            Route.POST_USAGE -> {
                // Bounded like every other body here (MAX_BODY_BYTES above),
                // and bounded again by UsageLedger.MAX_CELLS inside the
                // merger, which refuses rather than truncating so this can
                // answer 400 instead of storing half a ledger.
                if (usageMerger(readBody())) respond(200, "merged")
                else respond(400, "bad usage")
            }
            Route.GET_INDEX_STATUS -> respond(200, indexStatusProvider())
            Route.GET_INDEX -> {
                val id = IndexSourceParam.read(target)
                val json = id?.let(indexSourceProvider)
                if (json != null) respond(200, json) else respond(404, "unknown source")
            }
            Route.POST_INDEX -> {
                // Bounded id: it becomes a filename, and an admin token must
                // not be able to mint arbitrarily long ones (or arbitrarily many).
                val id = IndexSourceParam.read(target)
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
            Route.GET_ADMINS -> {
                val arr = org.json.JSONArray()
                pairingStore.approvedPhones().forEach { (token, name) ->
                    arr.put(JSONObject().put("token", token).put("name", name))
                }
                respond(200, arr.toString())
            }
            Route.POST_ADMIN_REVOKE -> {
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
            Route.POST_ADMIN_LEAVE -> {
                if (pairingStore.approvedPhones().size <= 1) respond(409, "last admin")
                else {
                    // handle() refused a missing token before any route that
                    // is not open; if this ever ran without one it would throw,
                    // the worker would close the socket, and nothing would be
                    // revoked.
                    pairingStore.revokePhone(checkNotNull(reqToken))
                    respond(200, "left")
                }
            }
            Route.GET_STATUS -> respond(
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
            Route.GET_CONFIG -> respond(200, configStore.rawJson())
            Route.POST_CONFIG -> {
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
            Route.POST_PLAYER -> {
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
            Route.POST_PLAY -> {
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
            Route.POST_JOIN_HUB -> {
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
            Route.POST_LEAVE_HUB -> {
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
            Route.POST_GRANT -> {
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
            Route.POST_CHECK_UPDATES -> {
                discardBody()
                respond(200, onUpdateRequested())
            }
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

        /** Generous for a request line or header, far below anything harmful. */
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
         * Caller addresses each throttle remembers at once. The table is
         * allocated from request data, so it is bounded; a flood of invented
         * addresses clears it, which is why per-address counting on a LAN is a
         * courtesy and the origin check is the defence (see [RateWindow]).
         */
        internal const val MAX_CALLERS = 256

        /** One /pair-request per address every [PAIR_REQUEST_MIN_GAP_MS]. */
        internal fun pairRequestWindow() = RateWindow(1, PAIR_REQUEST_MIN_GAP_MS, maxKeys = MAX_CALLERS)

        /** One /sync-now per address every [SYNC_NUDGE_MIN_GAP_MS]. */
        internal fun syncNudgeWindow() = RateWindow(1, SYNC_NUDGE_MIN_GAP_MS, maxKeys = MAX_CALLERS)

        /**
         * Whether to honour a `POST /sync-now`: 200, 403 or 429.
         *
         * Pure, and separate from the route, because this is the whole security
         * surface of the one unauthenticated write-ish endpoint on the device —
         * and `LanServer.handle` needs a Context, so nothing about it could
         * otherwise be asserted. The route is a thin caller.
         *
         * @param windowOpen whether this address's [syncNudgeWindow] allows a
         *   nudge now; the route records one only when this says 200.
         */
        internal fun nudgeVerdict(
            hasOrigin: Boolean,
            contentType: String,
            windowOpen: Boolean
        ): Int = when {
            // Drive-by defence, as on /pair-request. A page open in a browser
            // on this LAN must not be able to put every TV in the house into a
            // sweep on a timer.
            fromABrowser(hasOrigin, contentType) -> 403
            !windowOpen -> 429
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
         * @param windowOpen whether this address's [pairRequestWindow] allows
         *   a request now; the route records one only when this says 200.
         */
        internal fun pairGate(hasOrigin: Boolean, contentType: String, windowOpen: Boolean): Int = when {
            fromABrowser(hasOrigin, contentType) -> 403
            !windowOpen -> 429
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
        fun localIp(): String? = pickLanIp(
            runCatching {
                NetworkInterface.getNetworkInterfaces().asSequence()
                    .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
                    .flatMap { nif ->
                        nif.inetAddresses.asSequence()
                            .filter { it is java.net.Inet4Address && it.isSiteLocalAddress }
                            .mapNotNull { ip -> ip.hostAddress?.let { nif.name to it } }
                    }
                    .toList()
            }.getOrDefault(emptyList())
        )

        /**
         * The address a phone can reach, out of (interface name, address)
         * pairs in whatever order the system lists them. Some Fire OS builds
         * carry a second private interface in the emulator's 10.0.2.x range
         * that nothing on the LAN can reach; taking the first private address
         * put that in the QR and the phone could never connect. Wi-Fi and
         * Ethernet first, 10.0.2.x only when there is nothing else.
         */
        internal fun pickLanIp(candidates: List<Pair<String, String>>): String? =
            candidates.minByOrNull { (name, ip) ->
                val lan = name.startsWith("wlan") || name.startsWith("eth")
                (if (lan) 0 else 1) + (if (ip.startsWith("10.0.2.")) 2 else 0)
            }?.second
    }
}
