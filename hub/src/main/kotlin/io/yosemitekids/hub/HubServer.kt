package io.yosemitekids.hub

import java.io.File

import io.yosemitekids.app.data.PAUSE_UNTIL_RESUMED
import io.yosemitekids.app.data.ChannelIndex

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.yosemitekids.app.data.BackupFile
import io.yosemitekids.app.data.CatalogueQueue
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.EnrolmentToken
import io.yosemitekids.app.data.PairingToken
import io.yosemitekids.app.data.RateWindow
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.SyncMeta
import io.yosemitekids.app.data.WatchStateWire
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * The hub's HTTP face.
 *
 * Speaks the routes a kid device already speaks — `/status`, `GET /config`,
 * `POST /config` — so from the app's side the hub is just another paired
 * device that happens never to sleep. Nothing in the app had to learn a new
 * protocol for this, which is the whole point of the design.
 *
 * The JDK's own HTTP server, with no framework: a handful of routes on a home
 * network does not justify a dependency, and every megabyte here is a
 * megabyte in an image someone pulls onto a NAS.
 */
class HubServer(
    private val store: HubStore,
    private val tokens: HubTokens,
    private val port: Int,
    /**
     * YOSEMITE_KIDS_ADMIN_TOKEN, or null when the compose file does not set
     * one. Deliberately the ENVIRONMENT value and not the resolved token: the
     * stored one is read through [tokens] on every call, so a password change
     * or a rotated recovery token takes effect without restarting the
     * container. Passing the resolved value here would freeze the credential
     * at boot and keep a rotated token alive for ever.
     */
    private val envAdminToken: String?,
    /** Shown on the status page so a parent can see which volume is live. */
    private val dataDir: String = System.getenv("YOSEMITE_KIDS_DATA") ?: "/data",
    /**
     * The search index this hub serves — and crawls, once it holds the
     * master slot. Beside config.json under the data dir, so the volume a
     * parent already backs up carries it.
     */
    private val index: ChannelIndex = ChannelIndex(File(dataDir, "search-index")),
    /**
     * The AI verdicts this hub holds. Never minted on this box — the hub
     * reaches YouTube and nothing else (guard 7). They are written by two
     * things: every phone's push on every sweep, which is what the review
     * queue on the admin page is built from, and the answers a parent's
     * phone sends for the catalogue rows this hub handed it to screen
     * ([HubCatalogue]). So the store keeps [ScreeningStore.HUB_KEEP] where a
     * device keeps four thousand, and a device is handed only what devices
     * traded (`GET /verdicts`). Same file name a device uses, so a copy taken
     * off either box reads on the other.
     *
     * Taken from [store]'s own directory rather than from [dataDir], which is
     * a display string the caller may pass anything for: `Main` never passes
     * it at all and the two agreed only because both read the same environment
     * variable. Verdicts that landed somewhere other than beside `config.json`
     * would be silently absent from every backup of the volume, and the queue
     * would empty itself on the next container move with nothing to say why.
     */
    private val screening: ScreeningStore =
        ScreeningStore(File(store.dataDir, "screening.json"), keep = ScreeningStore.HUB_KEEP),
    /** The election and the crawl, for the Devices page to report on. Null in tests that have neither. */
    private val master: HubMaster? = null,
    private val crawl: HubCrawl? = null,
    /**
     * Passed in so tests need no clock and the merge stays clock-free.
     *
     * Last on purpose. Every existing call site passes it as a trailing
     * lambda, so a parameter added after it does not read as a compile error
     * — it silently rebinds those lambdas to the new parameter instead.
     * Anything new goes above this line.
     */
    private val now: () -> Long = { System.currentTimeMillis() }
) {

    /**
     * Built here rather than injected: it needs [now], and a constructor
     * parameter defaulting to another parameter would have to sit after it,
     * which is the trailing-lambda trap described above.
     */
    private val sessions = HubSessions(now)

    /**
     * The family's watch ledger. Built here, like [sessions], because it needs
     * [now] and [store] — and kept firmly apart from [store] itself: a counter
     * is not curation, and nothing about a minute of viewing may move the
     * config's fingerprint, its version ring or its change log. See [HubUsage].
     *
     * The zone is read fresh on every call rather than captured, so a parent
     * naming one takes effect without restarting the container; `runCatching`
     * because a config that will not parse must cost the family a windowed
     * ledger, never a 500 on a route that is only counting.
     */
    private val ledger = HubUsage(
        store.dataDir,
        homeZone = { runCatching { store.load().homeZone }.getOrNull() },
        now = now
    )

    /**
     * The one place this box decides whether a child may play something, and
     * the meter that counts a browser's minutes for it.
     *
     * Built here beside [ledger] because they need the same four things this
     * server already holds — and handed to [kid], which is where the caller
     * lives: `GET /kid/media` asks [policy] before it resolves
     * anything and again on every chunk. One object, shared, rather than a
     * second HubPolicy over there: two answers to "may this child watch this"
     * is the failure guard 46 exists for, and it would not throw — it would
     * let a browser play what a television hides.
     *
     * Each reads the other: the policy judges a browser on the sitting the
     * meter keeps, and the meter measures that sitting under the rules the
     * policy reads. So each refers to the other through a lambda, which runs
     * only when a request arrives — never during construction, when the
     * second of the two does not exist yet — and the types are written out,
     * because inferring either would need the other first.
     */
    private val policy: HubPolicy = HubPolicy(
        store, ledger, screening, index,
        sittingOf = { kid, grantIds -> meter.sitting(kid, grantIds) },
        now = now
    )
    private val meter: HubWatchMeter = HubWatchMeter(ledger, rulesFor = { kid -> policy.sittingRules(kid) }, now = now)

    /**
     * The catalogue a parent's phone screens for the browser: what waits, who
     * holds which rows, and the console's count. Its notes are [policy]'s,
     * so the rows it hands out are judged under the notes the browser's
     * shelves test them against.
     */
    private val catalogue = HubCatalogue(index, screening, notes = policy::notes, now = now)

    /** Is a child watching in a browser right now? The crawl asks before it takes YouTube's attention. */
    fun anyoneWatching(): Boolean = meter.anyoneWatching()

    /**
     * Which browsers may watch, and the codes a parent mints to let one in.
     *
     * Beside `config.json` on the same volume, because a claimed browser is
     * family setup: a hub that forgot them on restart would send every child
     * back for a fresh code after a `docker pull`.
     */
    private val browsers = HubBrowsers(store.dataDir)

    /**
     * How far a browser got through each video — the browser's device store,
     * on the same volume for the same reason [browsers] is: a Keep watching
     * row that emptied on every `docker pull` is a resume position a family
     * would stop trusting.
     */
    private val kidHistory = HubKidHistory(store.dataDir, now)

    /** A browser's Favorites, Watch later and Up next. See [HubSavedLists]. */
    private val kidLists = HubSavedLists(store.dataDir, now)

    /** The browser's lists and history, traded with devices at `/watchstate`. See [HubWatchState]. */
    private val watchStates = HubWatchState(store, kidLists, kidHistory)
    private val kidSearches = HubKidSearches(store.dataDir)

    /**
     * What the clients have said went wrong. In memory and printed to
     * stdout as it arrives — see [HubReports] for why not the volume.
     * Shared with the kid routes, which take a browser's page errors.
     */
    private val reports = HubReports(now)

    /**
     * The kid's half: the page at `/kid` and every route under it.
     *
     * Built here because everything it needs is something this server already
     * holds — the config, the verdict engine, the meter, the claim store and
     * the browsers' watch history — and registered on this one listener in
     * [start]. It shares **objects**, not credentials: the kid routes answer
     * only to the kid cookie, which this class never reads, and the parent
     * session is a header no kid route ever looks at (guards 57, 59).
     */
    private val kid = HubKidServer(browsers, store, policy, meter, kidHistory, kidLists, reports, kidSearches, now)

    /** The verdict engine and the browser meter, for tests and a future route. */
    fun policy(): HubPolicy = policy
    fun watchMeter(): HubWatchMeter = meter

    /** The kid routes' stream counter, so a test can fill it over a socket. */
    internal fun mediaSlots(): HubMedia.Slots = kid.mediaSlots()

    /**
     * The claim store, so a test can mint a code without a config to hold a
     * kid in. Internal: the route a parent uses is `POST /api/browsers`, which
     * refuses a kid this hub has never heard of.
     */
    internal fun browsers(): HubBrowsers = browsers

    /**
     * How fast an unauthenticated caller may ask to join. See [enrol].
     *
     * Separate from [sessions]' counter deliberately: sharing it would let
     * anyone on the LAN lock a parent out of their own hub by hammering a
     * route that needs no credential.
     */
    private val enrolments = RateWindow(MAX_ENROLMENTS_PER_WINDOW, ENROLMENT_WINDOW_MS)

    /**
     * When this process came up, for the health block on "This hub".
     *
     * Taken here rather than passed in for the same reason [sessions] is
     * built here: it needs [now], and a constructor parameter defaulting to
     * another parameter would have to sit after it, which is the
     * trailing-lambda trap described above.
     */
    private val startedAt = now()

    private var server: HttpServer? = null

    /** Bodies are bounded: this faces the LAN, and a config is small. */
    private val maxBody = 1024 * 1024

    /**
     * A backup file: the settings ([maxBody]) and every kid's lists and
     * history, which on their own wire may honestly reach
     * [WatchStateWire.MAX_BODY_BYTES]. Session-gated, like every console route.
     */
    private val restoreMaxBody = maxBody + WatchStateWire.MAX_BODY_BYTES

    /** Bounded and anchored: the id names a file under the data dir. Same alphabet and length as a device's /index. */
    private val sourceId = Regex("(?:^|&)source=([A-Za-z0-9_-]{1,64})(?:&|$)")

    /** `/index-unscreened`'s batch size: three digits at most, clamped to a batch after. */
    private val limitParam = Regex("(?:^|&)limit=([0-9]{1,3})(?:&|$)")

    /**
     * The static half of the admin GUI: what makes it installable.
     *
     * Named here as literals and never built from a request, so no path a
     * caller sends can reach anything else under resources. Unauthenticated
     * for the same reason the page shell is — none of it carries family
     * data, and a browser fetches the manifest and the icons before any
     * session exists.
     */
    private val assets = mapOf(
        "/manifest.webmanifest" to "application/manifest+json",
        "/sw.js" to "text/javascript; charset=utf-8",
        "/icon-192.png" to "image/png",
        "/icon-512.png" to "image/png",
        "/icon-maskable-512.png" to "image/png",
        "/apple-touch-icon.png" to "image/png",
        // The kid palette and type scale, written into this jar at build time
        // by :hub:generateKidTokensCss from the same :core table the Android
        // app themes itself from. Carries no family data, so it sits with the
        // rest of the shell rather than behind the session.
        "/kid-tokens.css" to "text/css; charset=utf-8"
    )

    fun start(): Int {
        applyRequestTimeout()
        val s = HttpServer.create(InetSocketAddress(port), 0)
        // A small fixed pool, like the app's LAN server. Unbounded threads on a
        // NAS is how a device that reconnects in a loop takes the box down.
        s.executor = Executors.newFixedThreadPool(4)

        s.createContext("/status") { ex -> guarded(ex) { status(ex) } }
        s.createContext("/config") { ex -> guarded(ex) { config(ex) } }
        s.createContext("/enrol") { ex -> guarded(ex) { enrol(ex) } }
        s.createContext("/approve") { ex -> guarded(ex) { approve(ex) } }
        s.createContext("/pending") { ex -> guarded(ex) { pending(ex) } }
        s.createContext("/health") { ex -> guarded(ex) { health(ex) } }
        // Unauthenticated, and one key. A parent staring at a password box
        // for a password nobody ever set is the failure this prevents; it
        // tells a LAN peer only that this hub is unclaimed, which they still
        // cannot act on without the container log.
        s.createContext("/setup") { ex -> guarded(ex) { setup(ex) } }
        s.createContext("/password") { ex -> guarded(ex) { password(ex) } }
        s.createContext("/recovery") { ex -> guarded(ex) { recovery(ex) } }
        // The search index, for devices to pull. GET only: the hub builds
        // the index itself and takes nobody's copy — a device that could
        // POST here could truncate a source the hub had crawled further.
        // Same wire format as a device's /index-status and /index, so the
        // app's one importer reads both.
        s.createContext("/index-status") { ex -> guarded(ex) { indexStatus(ex) } }
        s.createContext("/index") { ex -> guarded(ex) { indexSource(ex) } }
        // The index rows no current verdict covers, leased to a parent's
        // phone that turned on "Also screen the hub's catalogue". Hub-only:
        // no device answers it, so guards 22 and 29 never see it, and guard
        // 91 holds the handler to authorised(ex) and the parents-only check.
        // Longer than "/index", so the JDK's longest-prefix match sends it
        // here; a hub older than this answers it from "/index" with a 400.
        s.createContext("/index-unscreened") { ex -> guarded(ex) { indexUnscreened(ex) } }
        // Verdict sharing, both ways, exactly as a device speaks it. A video
        // is billed to the AI once per rules version by whichever device sees
        // it first, and until now the hub was the one peer that answered the
        // sweep with a page of HTML. Answering it properly is also what puts
        // a review queue on the admin page: the entry carries its own title,
        // channel, thumbnail and reason, so nothing else has to be held here.
        s.createContext("/verdicts") { ex -> guarded(ex) { verdicts(ex) } }
        // A kid's hearts and history, both ways, exactly as a device speaks
        // it: the hub is a peer on WatchSync's wire, so a browser's favourites
        // reach a television on the television's own sweep and come back the
        // same way. Device-initiated in both directions (guard 7).
        s.createContext("/watchstate") { ex -> guarded(ex) { watchState(ex) } }
        // Watch minutes, both ways, and device-initiated in both directions:
        // a device pushes what only it knows and pulls what it needs, so this
        // box never holds a credential on anything and guard 7 is untouched.
        // A relay and a scoreboard; it stops nobody watching anything.
        s.createContext("/usage") { ex -> guarded(ex) { usage(ex) } }
        // What went wrong on a device, drained by its sweep the next time it
        // reaches this box. Printed to the container log and kept for the
        // console; it stops nothing and changes nothing. See [HubReports].
        s.createContext("/report") { ex -> guarded(ex) { report(ex) } }
        // A device taking itself off this hub, with the token it gives up.
        // Not "/leave": the JDK matches contexts by string prefix, so that
        // would also answer "/leave-hub", which must stay a DEVICE_ONLY 404.
        // Hub-only, so guard 22 and guard 29 (which walk LanServer's routes)
        // never see it; guard 90(a) reads this one-line shape and the
        // handler it names.
        s.createContext("/unenrol") { ex -> guarded(ex) { unenrol(ex) } }
        // Video bytes are NOT here. `/kid/media` is a kid route
        // ([HubKidServer]), answering only to the kid cookie, because the
        // thing that plays video is a child's browser and nothing a parent's
        // session holds may fetch it. Guard 57 fails the build if a kid path
        // is registered from this file.
        //
        // Registered individually rather than under one prefix: a prefix
        // context would swallow every path beneath it, and "/" already
        // answers everything else with the page.
        assets.forEach { (path, type) ->
            s.createContext(path) { ex -> guarded(ex) { asset(ex, path, type) } }
        }

        // The kid app, at /kid and beneath it, on this same listener. Before
        // "/" so the JDK's longest-prefix match sends a child's calls to the
        // kid routes and never to the console's catch-all - and handed the
        // catch-all for the typos the prefix match brings it ("/kids").
        kid.register(s) { ex -> web(ex) }

        // The admin GUI. "/" is registered last and matches everything not
        // claimed above, so an unknown path lands on the page rather than on
        // a 404 a parent has to interpret.
        s.createContext("/login") { ex -> guarded(ex) { login(ex) } }
        s.createContext("/logout") { ex -> guarded(ex) { logout(ex) } }
        s.createContext("/api/") { ex -> guarded(ex) { api(ex) } }
        s.createContext("/") { ex -> guarded(ex) { web(ex) } }

        s.start()
        server = s
        return s.address.port
    }

    fun stop() {
        server?.stop(0)
        server = null
        kid.stop()
    }

    /** The bound port — for tests, which ask for 0 and let the OS choose. */
    fun boundPort(): Int = server?.address?.port ?: port

    // --- routes ---------------------------------------------------------

    /**
     * What this hub holds, in the shape the app's reconcile expects.
     *
     * `syncV` and `syncHash` are what mark a peer as merge-capable. Without
     * them the app treats a peer as pre-merge and push-only, so getting these
     * right is what makes the hub a participant rather than a destination.
     */
    private fun status(ex: HttpExchange) {
        if (!authorised(ex)) return
        // Whether this caller and this hub are going to be comparing a key.
        // Deliberately per-caller and not "does this box hold one": a peer
        // that will never be served the key must never be judged on a
        // fingerprint that includes it, or it reads as out of sync for ever
        // and takes the merge arm on every sweep — the exact bug the phone's
        // keyless-peer flag was introduced to fix. The predicate is the same
        // one [config] uses, so the two answers cannot drift apart.
        val shared = sharesKeyWith(ex)
        respond(
            ex, 200,
            JSONObject()
                // The keyless fingerprint, for ever. A phone from before this
                // feature has the hub recorded as keyless and compares its own
                // keyless form against this one; moving it would put every
                // such phone permanently out of sync with a hub it agrees with
                // completely.
                .put("hash", store.fingerprint())
                .put("updatedAt", store.updatedAt())
                .put("syncV", SyncMeta.VERSION)
                .put("syncHash", store.syncHash())
                .put("name", "Yosemite Kids hub")
                // Identity, so a phone backfills PairedDevice.id with it and
                // can recognise the hub in config.masterDeviceToken; never a
                // credential. `kind` is what the settings screens badge by.
                .put("token", tokens.selfToken().value)
                .put("kind", "hub")
                // Which build a paired device is talking to. `/health` says
                // the same thing to anything that can reach the port; this
                // says it inside the sweep a device already makes. The phone
                // reads it as this hub's build (LanClient.fullStatus) and says
                // when the hub is behind it (BuildSkew). It does not refuse to
                // push: a push is merged as JSON here and drops nothing this
                // hub holds; the drop is HubStore.edit's. Additive: a peer
                // that does not read it is unaffected.
                .put("hubVersion", HubBuild.VERSION)
                // The crawl's ticks in a row stood aside for a child watching
                // in a browser, while it stands aside: the phone's hub row
                // says it, as the console's Search index card does. Absent at
                // zero, so the common case and an older phone carry nothing.
                .apply { (crawl?.stoodAside ?: 0).takeIf { it > 0 }?.let { put("crawlWaits", it) } }
                .put("holdsKey", shared)
                .apply { if (shared) put("hashWithKey", store.fingerprintWithKey()) }
                // What this caller's own enrolment was filed as: "parent" or
                // "device". A parent's phone enrolled before Kind existed reads
                // as a device and is never handed the key, and until now no
                // face could say so. Absent rather than JSONObject.NULL, which
                // optString would read back as the word "null".
                .apply { tokens.kindOf(enrolmentOf(ex))?.let { put("enrolledAs", it.name.lowercase()) } }
                .toString()
        )
    }

    /**
     * Whether the caller is a parent's phone **and** this hub has a key to
     * give it. Both halves, in one place, because `/status` and `GET /config`
     * have to agree: a peer told `holdsKey` and then served a keyless document
     * would compare a hash it can never reproduce.
     *
     * Parents only, and the row says which. A kid device is handed its key by
     * a parent's phone (`ConfigSync` pushes `rawJson()`, secrets included) and
     * has no reason to be handed one by a box on the network as well — this is
     * the machine most likely to face the internet one day, and a television
     * is the peer least able to look after a credential.
     */
    private fun sharesKeyWith(ex: HttpExchange): Boolean =
        store.holdsKey() &&
            tokens.kindOf(enrolmentOf(ex)) == HubTokens.Kind.PARENT

    private fun config(ex: HttpExchange) {
        if (!authorised(ex)) return
        when (ex.requestMethod) {
            "GET" -> {
                // The key goes back on only for a parent. See [sharesKeyWith].
                val raw = if (sharesKeyWith(ex)) store.forPeers() else store.raw()
                if (raw == null) respond(ex, 404, "no config yet")
                else respond(ex, 200, raw)
            }
            "POST" -> {
                val body = readBody(ex) ?: return respond(ex, 413, "too large")
                val who = tokens.nameOf(enrolmentOf(ex))
                val outcome = store.merge(body, who, now())
                if (outcome == null) respond(ex, 400, "bad config")
                else respond(
                    ex, 200,
                    JSONObject()
                        .put("changed", outcome.changed)
                        .put("peerBehind", outcome.peerBehind)
                        .put("hash", outcome.hash)
                        .put("syncHash", outcome.syncHash)
                        .toString()
                )
            }
            else -> respond(ex, 405, "no")
        }
    }

    /**
     * Every source's index state (`{sourceId:{count,complete,hash}}`), for a
     * device deciding what to pull. `X-Index-Pull: 1` says the caller takes
     * its index from here, which is what arms this hub to claim the master
     * slot ([HubTokens.armed]); a plain read arms nothing.
     */
    private fun indexStatus(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return respond(ex, 405, "no")
        if (!authorised(ex)) return
        // The pull marker is what arms this hub to claim the master slot
        // (HubTokens.armed): the caller says it takes its index from here.
        if (ex.requestHeaders.getFirst("X-Index-Pull") == "1") {
            tokens.notePull(enrolmentOf(ex), now())
        }
        respond(ex, 200, index.statusJson())
    }

    private fun indexSource(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return respond(ex, 405, "no")
        if (!authorised(ex)) return
        val id = sourceId.find(ex.requestURI.rawQuery.orEmpty())?.groupValues?.get(1)
            ?: return respond(ex, 400, "bad source")
        val json = index.exportSourceWithState(id) ?: return respond(ex, 404, "unknown source")
        respond(ex, 200, json)
    }

    /**
     * `GET /index-unscreened?limit=0..30` — up to a batch of the catalogue's
     * rows no current verdict covers, each leased to the caller for ten
     * minutes, and how many wait in all ([HubCatalogue.lease]).
     *
     * A parent's phone only. The rows are handed out to be screened with the
     * family's key, which only a PARENT enrolment is ever given (`GET
     * /config`); a television that leased rows would sit on them unscreened
     * for the length of the lease. `limit=0` counts and leases nothing,
     * which is how the phone's AI page says what waits before a parent opts
     * in. A GET that leases is a GET that changes state, and that is safe
     * here only because nothing reaches it without an enrolled parent's
     * `X-Token`, which no browser holds.
     *
     * The caller is named by its enrolment, so the console can say which
     * phone is screening.
     */
    private fun indexUnscreened(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return respond(ex, 405, "no")
        if (!authorised(ex)) return
        val token = enrolmentOf(ex)
        if (tokens.kindOf(token) != HubTokens.Kind.PARENT) return respond(ex, 403, JSONObject().put("error", "parents only").toString())
        // A config that will not parse reads as a family with no channels:
        // an empty queue, which a phone would take as "nothing to screen".
        if (store.degraded()) return respond(ex, 503, JSONObject().put("error", "config-unreadable").toString())
        val config = runCatching { store.load() }.getOrNull()
            ?: return respond(ex, 503, JSONObject().put("error", "no config").toString())
        val limit = limitParam.find(ex.requestURI.rawQuery.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            ?.coerceIn(0, CatalogueQueue.BATCH) ?: CatalogueQueue.BATCH
        val page = catalogue.lease(config, tokens.nameOf(token) ?: "a parent's phone", limit)
        respond(ex, 200, CatalogueQueue.toJson(page))
    }

    /**
     * This hub's verdicts for the rules the family is on now, and a peer's
     * merged in.
     *
     * The rules version comes from the config this hub already holds, so the
     * two faces cannot disagree about which verdicts are current: a device
     * pushing under an older version is ignored by [ScreeningStore.importJson]
     * rather than half-adopted.
     *
     * Import never overwrites a verdict already held, so a pull-then-push
     * exchange settles instead of ping-ponging — the one exception being a
     * peer's deep (pre-play) verdict over this box's title-only one, which is
     * one-way and therefore cannot loop either.
     *
     * And one narrower exception: the catalogue's answer to a row this hub
     * leased, under that lease's rules and note, over a held verdict a note
     * edit made stale ([HubCatalogue.answers]). Without it a note edit was a
     * paid loop — re-queued, re-screened, refused. The lease is this hub's
     * own record of the question, so it only ever moves toward the config
     * this hub holds.
     *
     * A GET hands a device only what devices traded, never the catalogue's
     * verdicts: a device cannot hold the catalogue, and importing it would
     * trim away its own feed verdicts, which it would then pay for again.
     */
    private fun verdicts(ex: HttpExchange) {
        if (!authorised(ex)) return
        // A hub with no config yet has screened nothing and can serve nothing;
        // rulesVersion 0 is what a family before any AI rules is on, which is
        // the honest answer rather than a 500.
        val rules = runCatching { store.load().ai.rulesVersion }.getOrDefault(0)
        when (ex.requestMethod) {
            "GET" -> respond(ex, 200, screening.exportJson(rules, forDevices = true))
            "POST" -> {
                val body = readBody(ex) ?: return respond(ex, 413, "too large")
                val fresh = screening.importJson(body, rules, supersedes = catalogue::answers)
                // The console's count walks the index; a verdict that landed
                // changed it, so the next poll walks again.
                if (fresh > 0) catalogue.invalidate()
                if (fresh < 0) respond(ex, 400, JSONObject().put("error", "bad verdicts").toString())
                else respond(ex, 200, JSONObject().put("merged", fresh).toString())
            }
            else -> respond(ex, 405, "no")
        }
    }

    /**
     * `GET` hands a device every kid's lists and history; `POST` merges a
     * device's into the browser's copies. See [HubWatchState].
     *
     * PARENT and DEVICE enrolments both trade, because a kid's television is
     * the point: it is the device a browser's hearts most need to reach. The
     * body cap is the wire's own ([WatchStateWire.MAX_BODY_BYTES]), larger
     * than [maxBody], because a family's whole watch state is the one body a
     * device sends that can honestly pass a megabyte.
     */
    private fun watchState(ex: HttpExchange) {
        if (!authorised(ex)) return
        when (ex.requestMethod) {
            "GET" -> respond(ex, 200, watchStates.exportJson())
            "POST" -> {
                val body = readBody(ex, WatchStateWire.MAX_BODY_BYTES) ?: return respond(ex, 413, "too large")
                if (watchStates.mergeJson(body)) respond(ex, 200, JSONObject().put("merged", true).toString())
                else respond(ex, 400, JSONObject().put("error", "bad watch state").toString())
            }
            else -> respond(ex, 405, "no")
        }
    }

    /**
     * The family's watch ledger: serve the join, or take a device's own cells
     * into it.
     *
     * `POST` keeps only the cells the caller authored, identified by the
     * `X-Device-Id` it presented alongside the token [authorised] just
     * checked — the same id `Whitelist.deviceProfiles` is keyed by, and the
     * only identity this box can tie to a caller. A body with no author is
     * refused rather than half-trusted, and so is one whose author is not a
     * well-formed identity ([announcedId]).
     *
     * There is no hub-side enforcement anywhere near this. The number is
     * carried so the device about to *start* can add it to its own live
     * counter; the decision stays where the child and the screen are.
     */
    private fun usage(ex: HttpExchange) {
        if (!authorised(ex)) return
        when (ex.requestMethod) {
            "GET" -> respond(ex, 200, ledger.exportJson())
            "POST" -> {
                val body = readBody(ex) ?: return respond(ex, 413, "too large")
                val stored = ledger.merge(body, announcedId(ex)?.value)
                if (stored < 0) respond(ex, 400, JSONObject().put("error", "bad usage").toString())
                else respond(ex, 200, JSONObject().put("cells", stored).toString())
            }
            else -> respond(ex, 405, "no")
        }
    }

    /**
     * `POST /report {version, kind, entries:[{at, level, msg}]}` — a device
     * draining its diagnostic ring.
     *
     * Authenticated like every device route, and named by the enrolment the
     * token belongs to — never by anything in the body, so a device cannot
     * file a line under a sibling's name. Bounded by [HubReports] on every
     * dimension, because all of it is text off the wire. Always 200 with a
     * count: a device that could be told "your report was refused" would
     * only keep it and try again, and there is nothing to refuse — a
     * malformed row is skipped, and the rest of the trail is kept.
     */
    private fun report(ex: HttpExchange) {
        if (!authorised(ex)) return
        if (ex.requestMethod != "POST") return respond(ex, 405, "no")
        val body = readBody(ex) ?: return respond(ex, 413, "too large")
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return respond(ex, 400, JSONObject().put("error", "bad report").toString())
        val who = tokens.nameOf(enrolmentOf(ex)) ?: "a device"
        val kept = reports.record(
            from = "device",
            who = who,
            kind = json.optString("kind").ifEmpty { null },
            version = json.optString("version").ifEmpty { null },
            entries = json.optJSONArray("entries")
        )
        respond(ex, 200, JSONObject().put("kept", kept).toString())
    }

    /**
     * `POST /unenrol {}` — a device taking itself off this hub: a phone's
     * Disconnect, or a television told `/leave-hub`.
     *
     * The only enrolment it can remove is the one whose token it presents
     * ([HubTokens.revokeSelf]), never one named in the body. No admin
     * secret, because presenting the token proves exactly the right to give
     * it up; removing anyone else is the console's Remove, behind a session.
     * JSON-only and Origin-free like a device's `/sync-now`, so a page in a
     * browser cannot end a device's access with a no-preflight POST. A
     * replay is [authorised]'s 401: the token is gone.
     *
     * Named in the Device log, because a parent who finds a phone missing
     * from the console should be able to read that it left by itself.
     */
    private fun unenrol(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return respond(ex, 405, "no")
        if (ex.requestHeaders.getFirst("Origin") != null ||
            ex.requestHeaders.getFirst("Content-Type")?.lowercase()?.startsWith("application/json") != true
        ) return respond(ex, 403, JSONObject().put("error", "forbidden").toString())
        if (!authorised(ex)) return
        val name = tokens.nameOf(enrolmentOf(ex)) ?: "a device"
        tokens.revokeSelf(enrolmentOf(ex))
        reports.record(
            from = "device",
            who = name,
            kind = null,
            version = null,
            entries = org.json.JSONArray().put(
                JSONObject().put("at", now()).put("level", "left").put("msg", "took itself off this hub")
            )
        )
        respond(ex, 200, JSONObject().put("left", true).toString())
    }

    /**
     * A device asking to join: the one route gated by neither a token nor a
     * session, because a device that has never been here holds nothing to
     * present.
     *
     * It grants nothing on its own — [approve] is where a human holding the
     * admin secret turns a code into a token — but it does *write*, and until
     * this throttle and [HubTokens.MAX_PENDING] existed that was the whole
     * problem: anything on the LAN could append rows to `devices.json` for as
     * long as it liked, rewriting the file on every call, and the only bound
     * was the ten-minute expiry sweep.
     *
     * Both numbers sit far above any real household on purpose, and the join
     * window has a second constraint on top of that: the phone renders **any**
     * non-200 from this route as "that is not a Yosemite Kids hub"
     * (`HubEnrolment.mint`), so a limit a parent could plausibly reach would
     * send them to check an address that was right all along — the same
     * failure the 429 case on `/approve` was added to fix. See
     * [MAX_ENROLMENTS_PER_WINDOW] for the two limits it has to sit between.
     */
    private fun enrol(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return respond(ex, 405, "no")
        // A page on another site cannot be the thing joining: a device enrols
        // itself over HTTP with no browser in the loop, and the phone's
        // OkHttp calls carry no Origin at all. Same reasoning as
        // /pair-request in the app, which refuses any request carrying one.
        if (!sameOrigin(ex)) return respond(ex, 403, "cross-site")
        if (!enrolments.allow(now())) {
            val wait = enrolments.retryAfterSeconds(now())
            ex.responseHeaders.add("Retry-After", wait.toString())
            return respond(ex, 429, JSONObject().put("retryAfter", wait).toString())
        }
        val body = readBody(ex) ?: return respond(ex, 413, "too large")
        val name = runCatching { JSONObject(body).optString("name") }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: "A device"
        // Null means the queue is full. 429 rather than 500: it is a "come
        // back in a moment", not a fault, and it is the code the phone
        // already knows how to wait on where it reads one.
        val code = tokens.startEnrolment(name.take(40), now())
            ?: return respond(
                ex, 429,
                JSONObject()
                    .put("error", "too many waiting")
                    .put("retryAfter", HubTokens.CODE_TTL_MS / 1000)
                    .toString()
            )
        respond(ex, 200, JSONObject().put("code", code).toString())
    }

    /**
     * A human, holding the admin secret, approving a code a device is showing.
     *
     * This is the step that makes enrolment safe: the code proves someone is
     * standing at the device, and the admin token proves they are entitled to
     * add one. Neither alone is enough.
     */
    private fun approve(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return respond(ex, 405, "no")
        // Same refusal /login, /password and /recovery already make, and for
        // the same reason: a page on another site must not be able to spend
        // an admin secret a browser happens to be holding. Safe for the one
        // real caller, the joining phone (HubEnrolment.mint), whose OkHttp
        // requests carry no Origin header at all, which sameOrigin() reads as
        // "not a browser" and allows. The console approves nothing (guard 90(e)).
        if (!sameOrigin(ex)) return respond(ex, 403, "cross-site")
        val kind = adminGate(ex) ?: return
        // Once a password exists the recovery token signs in and changes the
        // password, but it does not enrol devices. So a leaked log line can
        // no longer quietly add a device to the family; it can only take the
        // hub over visibly, by changing the password, which the parent meets
        // at their next sign-in. That is what makes "recovery credential"
        // mean something other than "a second admin token".
        if (kind == HubTokens.Secret.RECOVERY && tokens.hasPassword()) {
            return respond(ex, 401, JSONObject().put("error", "password").toString())
        }
        val body = readBody(ex) ?: return respond(ex, 413, "too large")
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return respond(ex, 400, "no code")
        val code = json.optString("code")
        // What is being enrolled, said by the party holding the admin secret —
        // never by the thing joining. /enrol is unauthenticated by necessity,
        // so nothing it claims about itself is worth anything, and the only
        // door this opens is the API key. Absent means DEVICE, which is what
        // every older phone sends and what a code typed into the hub's own
        // page means.
        val enrolling = if (json.optString("kind") == "parent") HubTokens.Kind.PARENT
        else HubTokens.Kind.DEVICE

        tokens.approve(code, now(), enrolling).fold(
            onSuccess = { respond(ex, 200, JSONObject().put("token", it.value).toString()) },
            onFailure = {
                val reason = (it as? EnrolmentRefused)?.reason
                // Named, because "that code is wrong" and "that code expired"
                // send a parent to different places.
                respond(ex, 409, JSONObject().put("refused", reason?.name ?: "UNKNOWN_CODE").toString())
            }
        )
    }

    /** What is waiting to be approved — the list a console would render. */
    private fun pending(ex: HttpExchange) {
        if (!sameOrigin(ex)) return respond(ex, 403, "cross-site")
        adminGate(ex) ?: return
        val arr = org.json.JSONArray()
        tokens.pending(now()).forEach {
            arr.put(JSONObject().put("code", it.code).put("name", it.name).put("createdAt", it.createdAt))
        }
        respond(ex, 200, JSONObject().put("pending", arr).toString())
    }

    // --- the admin GUI --------------------------------------------------

    /**
     * The page itself. Served to anyone who asks, because it contains nothing:
     * every byte of family data arrives later, over /api, behind a session.
     */
    private fun web(ex: HttpExchange) {
        // Before anything else: a device route this hub does not implement is
        // a 404, never the page. See [DEVICE_ONLY].
        if (ex.requestURI.path in DEVICE_ONLY) {
            return respond(ex, 404, JSONObject().put("error", "the hub does not answer this").toString())
        }
        if (ex.requestMethod != "GET") return respond(ex, 405, "no")
        val html = javaClass.getResourceAsStream("/web/index.html")?.readBytes()
            ?: return respond(ex, 500, "the GUI is missing from this build")
        ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
        // The cost of these is nothing and the alternative is arguing about
        // it later. A LAN page is still a page in a browser — and now so is
        // every other reply this server makes. See [securityHeaders].
        securityHeaders(ex)
        ex.sendResponseHeaders(200, html.size.toLong())
        ex.responseBody.use { it.write(html) }
    }

    /** One of [assets], straight from the jar. */
    private fun asset(ex: HttpExchange, path: String, type: String) {
        if (ex.requestMethod != "GET") return respond(ex, 405, "no")
        val bytes = javaClass.getResourceAsStream("/web${path}")?.readBytes()
            ?: return respond(ex, 404, "missing from this build")
        ex.responseHeaders.add("Content-Type", type)
        securityHeaders(ex)
        // The worker is never cached: a browser holding yesterday's copy
        // would keep serving yesterday's shell after the container is
        // rebuilt, and the usual cure for that is uninstalling the app.
        // The icons and the manifest change about once a year.
        ex.responseHeaders.add(
            "Cache-Control",
            if (path == "/sw.js") "no-cache" else "max-age=86400"
        )
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    /**
     * Trade the admin token or the password for a session.
     *
     * This route is what makes the admin token guessable: before the GUI it
     * could only be presented programmatically, one call at a time. Hence the
     * throttle, which refuses rather than slows — a parent mistyping it twice
     * is unaffected, and anything trying thousands is stopped rather than
     * merely inconvenienced.
     *
     * The session comes back **in the body, never as a cookie.** The console
     * keeps it in the tab that signed in and sends it as [SESSION_HEADER] on
     * every call. That is the whole of what lets the kid app share this
     * origin: a cookie is attached by the browser to any request for this
     * host, so a page a child opened could spend a parent's session against
     * `/api/config` without ever reading it; a header is attached only by
     * script that holds the value, and the kid page holds nothing. Guard 59
     * fails the build if this file ever sets a cookie or reads one.
     */
    private fun login(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return respond(ex, 405, "no")
        if (!sameOrigin(ex)) return respond(ex, 403, "cross-site")
        val body = readBody(ex) ?: return respond(ex, 413, "too large")
        // "secret" is what a current page sends; "token" is what a page
        // cached by the service worker still sends. sw.js caches "/", so a
        // browser can be posting a stale shell's body shape at a rebuilt
        // container, and accepting both is cheaper than telling a parent to
        // reinstall the app.
        val json = runCatching { JSONObject(body) }.getOrNull()
        val given = json?.optString("secret")?.ifEmpty { null }
            ?: json?.optString("token")?.ifEmpty { null }
        adminGate(ex, given) ?: return
        val id = sessions.open()
        respond(
            ex, 200,
            JSONObject().put("ok", true).put("session", id)
                .put("ttlSeconds", HubSessions.SESSION_TTL_MS / 1000).toString()
        )
    }

    private fun logout(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return respond(ex, 405, "no")
        sessions.close(sessionOf(ex))
        respond(ex, 200, JSONObject().put("ok", true).toString())
    }

    private fun api(ex: HttpExchange) {
        // The family's document, their kids' names, their channels and the
        // device list: none of it may sit in a shared browser's disk cache
        // after the parent signs out. The kid routes have said this on every
        // reply since they were written; the console's never did, and `/api/backup`
        // is the whole config with no directive at all.
        ex.responseHeaders.add("Cache-Control", "no-store")
        if (!sameOrigin(ex)) return respond(ex, 403, "cross-site")
        if (!sessions.valid(sessionOf(ex))) {
            return respond(ex, 401, JSONObject().put("error", "sign in").toString())
        }

        when (ex.requestURI.path) {
            "/api/state" -> respond(
                ex, 200,
                HubWeb.state(
                    store, tokens, dataDir, now(), index, screening, master, crawl, startedAt,
                    browsers = browsers, reports = reports, policy = policy,
                    catalogue = catalogue,
                    recoveryPinned = !envAdminToken.isNullOrBlank()
                )
            )

            // Each channel's hidden videos and why, for the console's channel
            // list. A GET of its own rather than a field of /api/state: it
            // reads every channel's index rows, and the poll is every twenty
            // seconds. The page asks at most once a minute, and only while
            // the Channels page is open.
            "/api/channel-screening" -> {
                if (ex.requestMethod != "GET") return respond(ex, 405, "no")
                respond(ex, 200, HubWeb.channelScreening(store, catalogue))
            }

            /**
             * A backup a parent can take off the box.
             *
             * The stored document verbatim, in the same envelope the phone's
             * own export writes, because the day this file is wanted is the
             * day the NAS is gone and a phone is what is left. Verbatim and
             * not rebuilt: a field a newer build added and this one does not
             * model rides through, which is the same property the merge is
             * defined at the JSON level for.
             *
             * Keyless by construction rather than by a strip here —
             * `HubStore.commit` takes the API key out on every write, so
             * these are the bytes on disk. `HubBackupTest` asserts that from
             * the outside, at every depth, because "the hub's disk holds no
             * credential" is a claim a route like this can quietly break.
             *
             * The file is named by the browser: a filename with a date in it
             * would need a calendar, which the container deliberately does
             * not read (guard 27).
             *
             * **On a hub that cannot read its own file** this used to parse
             * the damaged bytes, throw, and answer 500, handing a parent
             * nothing on the day they most need a file. Now it hands out the
             * newest version in the ring that still reads, marked
             * `versionAt` so the console can say how old it is
             * (`HubVersions.backupSource`). With nothing readable at all it
             * answers 503 with a reason the console turns into a sentence:
             * the way out is a restore from a phone's file.
             */
            "/api/backup" -> {
                if (ex.requestMethod != "GET") return respond(ex, 405, "no")
                val raw = store.raw()
                    ?: return respond(ex, 404, JSONObject().put("error", "no config yet").toString())
                val source = HubVersions.backupSource(store, raw) ?: return respond(
                    ex, 503,
                    JSONObject().put("error", "config-unreadable").put("why", "NO_READABLE_VERSION")
                        .put(
                            "detail",
                            "This hub's config.json will not parse and no earlier version can be read, " +
                                "so there is nothing to hand out. Restoring a backup from a phone repairs it."
                        ).toString()
                )
                // The kids of the document handed out, so a stand-in carries
                // the state of the family it describes. Every kid's lists and
                // history ride on the devices' own wire; searches are the
                // hub's one extra (BackupFile.SEARCHES). Up next, enrolments,
                // browsers.json and AI verdicts never do (HUB.md, Backups).
                val kids = runCatching { ConfigJson.fromJson(source.text).profiles.map { it.id } }
                    .getOrDefault(emptyList())
                respond(
                    ex, 200,
                    BackupFile.wrap(
                        source.text, now(), "hub", source.versionAt,
                        watchState = kids.takeIf { it.isNotEmpty() }?.let { watchStates.exportJson(it) },
                        searches = kidSearches.export(kids)
                    )
                )
            }

            /**
             * And back again — as a stamped edit, never a byte copy. See
             * `HubVersions`' own KDoc for the four separate arguments with the
             * merge a byte restore loses, silently, on the next sync.
             */
            "/api/restore" -> mutate(ex, allowDegraded = true, cap = restoreMaxBody) { body ->
                val text = body.toString()
                val outcome = HubVersions.restoreFile(store, WHO, now(), text)
                restored(outcome).also { reply -> if (outcome != null) restoreKidState(text, reply) }
            }

            "/api/channels" -> mutate(ex) { body ->
                when {
                    body.has("add") -> {
                        // `kids` is who the paste is for; a page cached before
                        // the card asked leaves it out, which is everyone.
                        val kids = if (body.has("kids")) {
                            body.getJSONArray("kids").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                        } else null
                        val added = HubWeb.addChannels(store, WHO, now(), body.getString("add"), kids)
                        JSONObject().put("added", added.understood).also {
                            if (added.noSuchKid) it.put("why", "NO_SUCH_KID")
                        }
                    }
                    body.has("remove") -> JSONObject()
                        .put("removed", HubWeb.removeChannel(store, WHO, now(), body.getString("remove")))
                    body.has("unblock") -> JSONObject()
                        .put("unblocked", HubWeb.unblock(store, WHO, now(), body.getString("unblock")))
                    body.has("edit") -> {
                        val e = body.getJSONObject("edit")
                        // A rate off core's list is not saved (the rest of the
                        // edit is), and the reply names it as /api/grant would.
                        val badRate = e.has("multiplier") && HubWeb.rateRefused(e.getInt("multiplier"))
                        JSONObject().apply { if (badRate) put("why", "BAD_RATE") }.put(
                            "edited",
                            HubWeb.editChannel(
                                store, WHO, now(), e.getString("id"),
                                if (e.has("multiplier")) e.getInt("multiplier") else null,
                                if (e.has("note")) e.getString("note") else null,
                                if (e.has("kids")) {
                                    e.getJSONArray("kids").let { a ->
                                        (0 until a.length()).map { a.getString(it) }.toSet()
                                    }
                                } else null
                            )
                        )
                    }
                    else -> null
                }
            }

            // One patch route for every plain config field, rather than a
            // route per control. A route per control is a route per control
            // to forget when the phone grows one.
            "/api/config" -> mutate(ex) { body ->
                // [browsers] goes in so a deleted child takes their claimed
                // browsers with them: a credential naming a profile that no
                // longer exists would otherwise keep playing under the family
                // default, which is the loosest rule set in the house.
                //
                // A home zone this box cannot read is named rather than
                // dropped in silence, even when it was the only key: 200 with
                // the reason, like /api/grant, so the page can ask for the
                // nearest city instead of saying nothing happened.
                val refused = HubWeb.zoneRefused(body)
                val saved = HubWeb.applyPatch(store, WHO, now(), body, browsers)
                if (!saved && !refused) null
                else JSONObject().put("saved", saved).apply { if (refused) put("why", "UNKNOWN_ZONE") }
            }

            // The one config field with a route of its own, because it is the
            // one a patch would get wrong: a patch replaces the array it
            // names, and an entry left out of `grants` is expiry to the
            // stamper. So the browser says who, how long and which day, and
            // the hub appends one entry with an id it minted itself.
            "/api/grant" -> mutate(ex) { body ->
                val outcome = HubWeb.grant(
                    store, WHO, now(),
                    body.optString("kid"),
                    body.optInt("minutes", 0),
                    body.optString("date")
                )
                // Named rather than merely refused, like an assignment: "that
                // date is nowhere near this box's" and "that is not a number
                // of minutes" send a parent to different places.
                JSONObject()
                    .put("granted", outcome == HubWeb.Granted.OK)
                    .put("why", outcome.name)
            }

            // A kid's pause, or the family's with no kid named, as the device
            // arm of /api/devices takes one: the open-ended pause by NAME
            // (open: true), because PAUSE_UNTIL_RESUMED is Long.MAX_VALUE and
            // a browser sends it back as a number that wraps negative; an
            // instant for "until midnight", computed in the parent's browser;
            // or resume. A body naming none of the three is a 400, and a
            // non-positive until is BAD_UNTIL, never a resume.
            "/api/pause" -> mutate(ex) { body ->
                val until = when {
                    body.optBoolean("open", false) -> PAUSE_UNTIL_RESUMED
                    body.has("until") -> body.optLong("until", 0L).takeIf { it > 0L } ?: -1L
                    body.optBoolean("resume", false) -> null
                    else -> return@mutate null
                }
                val outcome = HubWeb.pauseKid(
                    store, WHO, now(), body.optString("kid").take(64).ifEmpty { null }, until
                )
                JSONObject()
                    .put("paused", outcome == HubWeb.Paused.OK)
                    .put("why", outcome.name)
            }

            // A ruling on one video, decided here by VideoRulings rather than
            // patched in as whole maps by a page that may be a moment behind
            // (guard 87). Always 200 with a reason, like /api/grant.
            "/api/rule" -> mutate(ex) { body ->
                val outcome = HubWeb.rule(
                    store, WHO, now(),
                    body.optString("id"),
                    body.optBoolean("allow", false),
                    body.optBoolean("everyone", false),
                    body.optString("kid").ifEmpty { null },
                    // The chip's intended state; absent from a cached page,
                    // which then flips as it always did.
                    if (body.has("on")) body.optBoolean("on") else null
                )
                JSONObject()
                    .put("ruled", outcome == HubWeb.Ruled.OK)
                    .put("why", outcome.name)
            }

            /**
             * The AI key: set it, replace it, or clear it with a blank.
             *
             * A route of its own rather than a field of `/api/config`, for the
             * reason `ai.apiKey` is scrubbed out of every patch: the key is
             * not in the config document on this box and must not be put
             * there. It lands in `HubSecrets`, and `HubStore.setApiKey` moves
             * the `ai` unit's stamp so the merge can tell this rotation from
             * the copy a sleeping television still holds.
             *
             * The reply carries the last four characters and nothing else. The
             * value never comes back out of this hub except to a parent's
             * phone through `GET /config`.
             */
            "/api/ai-key" -> mutate(ex) { body ->
                if (!body.has("key")) null
                else {
                    // Bounded like anything else off the wire. A provider key
                    // is a couple of hundred characters at most, and the file
                    // this lands in is read on every merge.
                    val key = body.getString("key").trim().take(512)
                    store.setApiKey(key, WHO, now())
                    JSONObject().put("saved", true).put("tail", store.keyTail())
                }
            }

            // The crawl switch: a parent who suspects trouble stops the cause
            // without touching a compose file. Sticks across restarts (HubCrawl.pause).
            "/api/crawl" -> mutate(ex, allowDegraded = true) { body ->
                val c = crawl
                if (c == null || !body.has("paused")) null
                else {
                    c.pause(body.optBoolean("paused"))
                    JSONObject().put("paused", c.paused)
                }
            }

            /**
             * `POST /api/kid-password {kid, password}` — set, or with a blank
             * password clear, a child's own password for the kid app.
             *
             * A route of its own rather than a `profiles` patch for the same
             * reason `/api/ai-key` is: what lands in the config is the
             * derived record, and deriving it is the hub's job — a browser
             * that could patch a record in could patch any record in, and a
             * password the page hashed would be a second KDF to keep equal to
             * the first. The record is one field of the profile and syncs
             * like the rest, so the phone verifies what the hub set and the
             * hub verifies what the phone set. Bounded off the wire.
             */
            "/api/kid-password" -> mutate(ex) { body ->
                val kid = body.optString("kid").take(64)
                if (!body.has("kid") || !body.has("password")) null
                else {
                    val password = body.optString("password").take(io.yosemitekids.app.data.KidPassword.MAX_LENGTH)
                    if (password.isNotEmpty() &&
                        io.yosemitekids.app.data.Pbkdf2.normalize(password).length < io.yosemitekids.app.data.KidPassword.MIN_LENGTH
                    ) {
                        JSONObject().put("saved", false).put("why", "TOO_SHORT")
                    } else if (store.load().profile(kid) == null) {
                        JSONObject().put("saved", false).put("why", "BAD_KID")
                    } else {
                        val record = password.takeIf { it.isNotEmpty() }
                            ?.let { io.yosemitekids.app.data.KidPassword.record(it, now()) }
                        store.edit(WHO, now()) { w ->
                            w.copy(profiles = w.profiles.map { if (it.id == kid) it.copy(webPassword = record) else it })
                        }
                        JSONObject().put("saved", true).put("set", record != null)
                    }
                }
            }

            "/api/versions" -> mutate(ex, allowDegraded = true) { body ->
                if (!body.has("restore")) null
                else restored(HubVersions.restore(store, WHO, now(), body.getString("restore")))
            }

            "/api/devices" -> mutate(ex) { body ->
                // No approve arm, on purpose. A code is approved where the
                // admin secret is typed, by the phone that is joining
                // (HubEnrolment.mint runs /enrol and then /approve itself), and
                // no device ever polls for a code someone else approved, so a
                // token minted here was handed to nobody and its row read "has
                // not synced yet" for ever. Guard 90(e) keeps it out, so an
                // older cached console posting one gets a 400, not an orphan.
                when {
                    body.has("revoke") -> JSONObject()
                        .put("revoked", HubWeb.revokeDevice(tokens, body.getString("revoke")))
                    body.has("pause") -> {
                        val p = body.getJSONObject("pause")
                        // Three answers, and the open-ended one arrives as a
                        // NAME rather than as a number. PAUSE_UNTIL_RESUMED is
                        // Long.MAX_VALUE, which JavaScript cannot represent: it
                        // round-trips through JSON as 9223372036854776000, so a
                        // browser that sent the sentinel would send a DIFFERENT
                        // number past the horizon and have it refused. It is a
                        // named state anyway — that is what the field's own
                        // comment says — so it travels as one.
                        //
                        // Nothing at all means resume. The instant for "until
                        // midnight" comes from the parent's browser because this
                        // container reads no calendar; pauseDevice bounds it.
                        val until = when {
                            p.optBoolean("open", false) -> PAUSE_UNTIL_RESUMED
                            p.has("until") -> p.optLong("until", 0L).takeIf { it > 0L }
                            else -> null
                        }
                        val outcome = HubWeb.pauseDevice(
                            store, tokens, WHO, now(), p.getString("ref"), until
                        )
                        // Named like the assignment below it, and for the same
                        // reason: "never called here" and "no such device" send
                        // a parent to different places.
                        JSONObject()
                            .put("paused", outcome == HubWeb.Assigned.OK)
                            .put("why", outcome.name)
                    }
                    body.has("assign") -> {
                        val a = body.getJSONObject("assign")
                        val outcome = HubWeb.assignDevice(
                            store, tokens, WHO, now(),
                            a.getString("ref"), a.optString("kid")
                        )
                        // Named, not just refused: "that device has never
                        // called here" and "there is no such device" send a
                        // parent to different places, and the failure this
                        // replaces was one that said nothing at all.
                        JSONObject()
                            .put("assigned", outcome == HubWeb.Assigned.OK)
                            .put("why", outcome.name)
                    }
                    else -> null
                }
            }

            /**
             * Browsers that watch the kid app: mint a code for one, or cut one
             * off.
             *
             * The mint is here, behind the parent's session, because **only a
             * parent may say a browser is allowed and which child it is
             * for**. That is the same split `/enrol` and `/approve` already
             * make: the kid routes can redeem a code and can mint nothing at
             * all, so a tablet on the LAN cannot introduce itself to the
             * family.
             *
             * The kid id is bound at this moment and never re-read from a
             * request afterwards — see `HubKidServer.media`, where the child
             * whose rules apply comes from the credential and the `kid=`
             * parameter no longer exists.
             *
             * The code comes back once, in this reply, for a parent to read
             * onto the tablet. It is not stored anywhere the page can fetch
             * again: a code sitting on `/api/state` for ten minutes is a code
             * every browser signed in as the parent keeps re-fetching.
             */
            "/api/browsers" -> mutate(ex) { body ->
                when {
                    body.has("claim") -> {
                        val outcome = HubWeb.mintClaim(store, browsers, body.getString("claim"), now())
                        // Always 200 with a reason, like /api/grant: "there is
                        // no such child" and "five codes are already out" send
                        // a parent to different places, and a bare 400 says
                        // neither.
                        // The QR, built here rather than in the page. The
                        // television has drawn one for pairing since the
                        // beginning (SettingsDevices.QrImage) and a code read
                        // off one screen and typed on another is a code that
                        // gets mistyped — by a parent holding an iPad, which
                        // is the whole audience for this route.
                        //
                        // The HOST comes from the parent's own request, not
                        // from anything this box thinks it is called. A hub
                        // does not reliably know its LAN address — it may have
                        // several — but the browser that just asked reached it
                        // somehow, and that route is the one the tablet on the
                        // same network can use too.
                        //
                        // Host and port both, exactly as the parent reached
                        // this box: the kid app is a path on this same
                        // origin, so the address the tablet opens is the
                        // address the console is open on.
                        val host = ex.requestHeaders.getFirst("Host")?.takeIf { it.isNotBlank() }
                        val kidUrl = outcome.code
                            ?.let { code -> host?.let { "http://$it${HubKidServer.KID_PATH}?c=$code" } }
                        JSONObject()
                            .put("minted", outcome.why == HubWeb.Minted.OK)
                            .put("code", outcome.code.orEmpty())
                            .put("why", outcome.why.name)
                            .put("ttlSeconds", HubBrowsers.CODE_TTL_MS / 1000)
                            .put("url", kidUrl.orEmpty())
                            .put("qr", kidUrl?.let { HubQr.svg(it) }.orEmpty())
                    }
                    body.has("revoke") -> JSONObject()
                        .put("revoked", browsers.revoke(body.getString("revoke")))
                    else -> null
                }
            }

            else -> respond(ex, 404, JSONObject().put("error", "no such route").toString())
        }
    }

    /**
     * The reply to both restore routes: `restored`, and `repaired` only when
     * the restore wrote over a config.json this hub could not read.
     *
     * Said because such a restore is stamped against the newest version the
     * ring can still read (see `HubVersions`), which can be up to one burst of
     * edits older than what the hub last held — so the console has something a
     * parent must be told: what came after that version comes back from the
     * devices, and anything they did not want has to be removed again.
     * Absent rather than false otherwise, so an older console reads nothing new.
     */
    private fun restored(outcome: HubStore.Outcome?): JSONObject =
        JSONObject().put("restored", outcome != null).also { if (outcome?.repaired == true) it.put("repaired", true) }

    /**
     * The kids' half of a restored file, after its settings landed (so the
     * kids it names are the family's): lists and history merged through
     * [HubWatchState.merge], the merge a device's sync runs, so a phone's file
     * and the hub's own both restore and nothing removed since comes back;
     * searches filled only for a kid with none ([HubKidSearches.fill]). Only
     * the family's kids, as on `/watchstate`: a file names folders under
     * `kid-lists/`. The reply names who got something back, under
     * `watchState`, absent when nobody did. A phone's `verdicts` are read by
     * nothing here; the console drops them before posting.
     */
    private fun restoreKidState(text: String, reply: JSONObject) {
        val merged = BackupFile.watchStateIn(text)?.let { watchStates.merge(it) }.orEmpty()
        val known = runCatching { store.load().profiles.map { it.id } }.getOrDefault(emptyList())
        val searches = BackupFile.searchesIn(text)
        val filled = if (searches == null) emptyList() else known.filter { kid ->
            val arr = searches.optJSONArray(kid) ?: return@filter false
            kidSearches.fill(kid, (0 until arr.length()).mapNotNull { arr.opt(it) as? String })
        }
        if (merged.isNotEmpty() || filled.isNotEmpty()) {
            reply.put(
                BackupFile.WATCH_STATE,
                JSONObject().put("kids", JSONArray(merged)).put("searches", JSONArray(filled))
            )
        }
    }

    /** POST-only and body-bounded. A null result from [block] is a 400. */
    private fun mutate(
        ex: HttpExchange,
        /**
         * True for the two routes that REPAIR an unreadable config — restoring
         * a backup and restoring a version — and for the crawl switch, which
         * writes a file of its own and never touches the document. Blocking
         * those would be blocking the way out.
         */
        allowDegraded: Boolean = false,
        /** The body cap: [maxBody], bar `/api/restore` ([restoreMaxBody]). */
        cap: Int = maxBody,
        block: (JSONObject) -> JSONObject?
    ) {
        if (ex.requestMethod != "POST") return respond(ex, 405, "no")
        // Nothing is written while the document on disk cannot be read. Every
        // edit is read-modify-write, so a save here would write whatever this
        // hub could make of an unreadable file — and that is what every device
        // merges next. The console draws the reason rather than a failed save.
        if (!allowDegraded && store.degraded()) {
            return respond(
                ex, 503,
                JSONObject()
                    .put("error", "config-unreadable")
                    .put(
                        "detail",
                        "This hub's config.json is there and will not parse, so nothing can be " +
                            "saved over it. Restore a version from the Backup page, or replace " +
                            "the file on the volume."
                    )
                    .toString()
            )
        }
        val body = readBody(ex, cap) ?: return respond(ex, 413, "too large")
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return respond(ex, 400, JSONObject().put("error", "bad request").toString())
        val result = block(json)
            ?: return respond(ex, 400, JSONObject().put("error", "nothing to do").toString())
        respond(ex, 200, result.toString())
    }

    /**
     * The session a call carries: the header, and only the header. Never a
     * cookie — see [login] for why that is the wall between the console and
     * the kid app on this one origin. Bounded, because it comes off the wire.
     */
    private fun sessionOf(ex: HttpExchange): String? =
        ex.requestHeaders.getFirst(SESSION_HEADER)?.trim()?.take(64)?.ifEmpty { null }

    // --- plumbing -------------------------------------------------------

    /**
     * The admin gate. **Every** presentation of the admin secret goes through
     * here, which is the point.
     *
     * Before this, /approve and /pending checked the header themselves with
     * no rate limit at all. Against 96 bits of hex that was harmless. Behind
     * a password it is an unmetered guessing oracle four threads wide, and
     * once a key derivation sits behind it, a processor exhaustion attack as
     * well. The throttle still runs before any derivation — that is what
     * bounds the cost of guessing to a handful of derivations per window —
     * but it suppresses the password rather than the whole gate, so the
     * recovery token stays usable. See the body.
     *
     * Returns what the secret turned out to be, or null after answering the
     * caller. The body of a request is read before this on the routes that
     * carry the secret in one; that read is already bounded to a megabyte and
     * the expensive half is the derivation, which is behind the gate.
     */
    private fun adminGate(ex: HttpExchange, given: String?): HubTokens.Secret? {
        val locked = !sessions.mayAttempt()
        // The lockout suppresses the PASSWORD, not the gate.
        //
        // This used to answer 429 before the secret was looked at, which made
        // the recovery token's documented exemption
        // ([HubTokens.verifyAdminSecret]'s `allowPassword`) unreachable: the
        // one credential that is supposed to stay usable while the password
        // path is locked was never compared, so anyone who wanted a family
        // locked out of their own hub only had to fail ten times a window,
        // for ever, and the only way back was the container log.
        //
        // Passing `allowPassword = !locked` is the whole fix and it weakens
        // nothing. A wrong password under lockout is still 429, and so is a
        // right one — the recovery token is 96 bits of hex, which a rate
        // limit does not protect, and it is compared with one constant-time
        // byte compare that derives no key. The cost of a refused attempt is
        // therefore back to what the throttle was written to bound: no KDF,
        // and one small file read that every allowed attempt already does.
        val kind = tokens.verifyAdminSecret(given, envAdminToken, allowPassword = !locked)
        if (locked && kind != HubTokens.Secret.RECOVERY) {
            val wait = sessions.retryAfterSeconds()
            ex.responseHeaders.add("Retry-After", wait.toString())
            respond(ex, 429, JSONObject().put("retryAfter", wait).toString())
            return null
        }
        if (kind == HubTokens.Secret.NO) {
            sessions.recordFailure()
            // Names the regime rather than the mistake, so a phone can say
            // "wrong password" or "wrong token" correctly, and so nothing
            // echoes back what was submitted.
            val regime = if (tokens.hasPassword()) "password" else "secret"
            respond(ex, 401, JSONObject().put("error", regime).toString())
            return null
        }
        return kind
    }

    /** The header form, for routes that carry no body of their own. */
    private fun adminGate(ex: HttpExchange): HubTokens.Secret? =
        adminGate(ex, ex.requestHeaders.getFirst("X-Admin-Token"))

    /**
     * Liveness, and which build is answering.
     *
     * Unauthenticated, like the probe it has always been, and it still says
     * nothing about the family — a hub that is up and holds no config answers
     * exactly this, which is what a restart policy wants to know.
     *
     * The version is here because this is the one route anything can reach
     * before it holds a credential: the phone's `HubEnrolment.probe` already
     * calls it to decide whether an address is a hub at all. See
     * `hub/build.gradle.kts` for why a hub advertising its version matters at
     * all — the short of it is that an old image silently drops config keys
     * it does not model, and the number is what turns that from a discovery
     * into a check.
     *
     * `ok` stays in the body for the container healthcheck's sake and because
     * the reply used to be that bare word; it is now a JSON object, which is
     * what the `Content-Type` this server has always sent already claimed.
     */
    private fun health(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return respond(ex, 405, "no")
        respond(
            ex, 200,
            JSONObject()
                .put("ok", true)
                .put("version", HubBuild.VERSION)
                // Says nothing about the family, and answers the one question
                // a parent on the LAN cannot otherwise ask without ssh. Read
                // without the store's lock (HubStore.configOk), so the probe
                // never waits behind a restore or a slow merge.
                .put("configOk", store.configOk())
                .toString()
        )
    }

    /** Is this hub claimed yet? One key, and a test pins that. */
    private fun setup(ex: HttpExchange) {
        if (ex.requestMethod != "GET") return respond(ex, 405, "no")
        respond(ex, 200, JSONObject().put("password", tokens.hasPassword()).toString())
    }

    /**
     * Set the first password, or change it later. One route for both, which
     * is why it sits outside /api/ — on first run there is no session to have.
     *
     * `current` is required even inside a live session. That session may be a
     * browser on a kitchen counter, and the failure it prevents (someone
     * picks it up and locks the parent out of their own hub) is a household
     * failure rather than a theoretical one.
     */
    private fun password(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return respond(ex, 405, "no")
        if (!sameOrigin(ex)) return respond(ex, 403, "cross-site")
        val body = readBody(ex) ?: return respond(ex, 413, "too large")
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return respond(ex, 400, JSONObject().put("error", "bad request").toString())
        val current = json.optString("current").ifEmpty { null }
        val next = json.optString("next")
        adminGate(ex, current) ?: return
        tokens.setPassword(current, next, now(), envAdminToken).fold(
            onSuccess = { rotated ->
                // You change a password because you think someone else has
                // it. Every other session ends; the caller's survives.
                sessions.closeAll(except = sessionOf(ex))
                respond(
                    ex, 200,
                    JSONObject().put("ok", true).put("recovery", rotated ?: JSONObject.NULL)
                        // Why there is no token to show: the pinned one is the
                        // recovery token, and it is in the compose file.
                        .apply { if (!envAdminToken.isNullOrBlank()) put("pinned", true) }
                        .toString()
                )
            },
            onFailure = {
                val why = if (it is HubPassword.TooShort) "short" else "wrong"
                respond(ex, 400, JSONObject().put("error", why).toString())
            }
        )
    }

    /**
     * A fresh recovery token on demand, behind the same gate and throttle.
     *
     * Refused with 409 `pinned` while `YOSEMITE_KIDS_ADMIN_TOKEN` is set: the
     * pinned value overrides any stored one, so a minted token could never
     * sign in. 409 rather than a 200 with no token, so an older cached
     * console says "the hub said no" instead of showing "undefined".
     */
    private fun recovery(ex: HttpExchange) {
        if (ex.requestMethod != "POST") return respond(ex, 405, "no")
        if (!sameOrigin(ex)) return respond(ex, 403, "cross-site")
        val body = readBody(ex) ?: return respond(ex, 413, "too large")
        val current = runCatching { JSONObject(body).optString("current") }.getOrNull()?.ifEmpty { null }
        adminGate(ex, current) ?: return
        if (!envAdminToken.isNullOrBlank()) {
            return respond(ex, 409, JSONObject().put("error", "pinned").toString())
        }
        respond(ex, 200, JSONObject().put("token", tokens.rotateRecoveryToken()).toString())
    }

    internal companion object {
        /**
         * The parents' session travels in this header and in nothing else.
         * Not a cookie, on purpose: the kid app shares this origin, and a
         * cookie is attached by the browser to any request for the host,
         * page or no page. Guard 59 holds this file to setting and reading
         * no cookie at all.
         */
        const val SESSION_HEADER = "X-Session"

        /** How a hub edit is attributed in the change feed a parent reads. */
        const val WHO = "The hub"

        /**
         * The device's own socket read timeout, in the unit the JDK's server
         * takes. Ten seconds, because that is what `LanServer` gives an
         * accepted socket and there is no reason for the two boxes to have
         * different patience. See [applyRequestTimeout].
         */
        internal const val REQUEST_TIMEOUT_SECONDS = 10
        internal const val REQUEST_TIMEOUT_PROPERTY = "sun.net.httpserver.maxReqTime"

        /**
         * How many unauthenticated join attempts this hub will take in a
         * window, and how long that window is. See [enrol].
         *
         * Fifteen is not a round number chosen for feel; it sits between two
         * limits it must not cross, and both directions have a real failure:
         *
         * - **Above [HubSessions.MAX_ATTEMPTS].** `HubEnrolment.mint` calls
         *   `/enrol` and *then* `/approve`, so a parent mistyping the admin
         *   secret spends one join slot per attempt. Ten here would close
         *   this window on exactly the attempt the sign-in lockout closes on
         *   — and the phone reads any non-200 from `/enrol` as "that is not a
         *   Yosemite Kids hub", so they would be sent to check an address
         *   that was right all along instead of being told to wait. That is
         *   the failure the 429 case on `/approve` was added to fix, arriving
         *   by a different door. `:app`'s HubIntegrationTest caught it.
         * - **Below [HubTokens.MAX_PENDING].** The cap is the long-run bound
         *   on `devices.json`; this is the bound on the rate of getting
         *   there. If the cap bit first this number would never be reached
         *   and the throttle would be decoration.
         *
         * `HubServerTest.theJoinWindowSitsBetweenTheLockoutAndTheCap` states
         * both, because neither is visible from either end.
         */
        internal const val MAX_ENROLMENTS_PER_WINDOW = 15
        internal const val ENROLMENT_WINDOW_MS = 60 * 1000L

        /**
         * Routes a device answers and this hub deliberately does not.
         *
         * `"/"` is registered last and hands the admin page to anything
         * unclaimed, which is right for a parent's typo and wrong for a
         * device. A phone sweeps `/watchstate`, `/verdicts` and `/stats`
         * across **every** paired peer, the hub included, and each came back
         * 200 with a page of HTML: the watch-state and verdict mergers parsed
         * it to nothing, and `StatsCache` wrote index.html into the phone's
         * `files/stats_cache/` on every sweep, for ever. A 404 is a shape the
         * app already handles — it is what a device on a build older than a
         * route replies.
         *
         * `/verdicts` has since left this list, which is the shape the list is
         * meant to have: a route belongs here until the hub actually answers
         * it, and then it belongs above. `/watchstate` left it in 10.11 and is
         * answered above, by [HubWatchState], because a kid's hearts were meant
         * to follow the kid. `/stats` is still a refusal: it is device state,
         * not family policy.
         *
         * This is `LanServer.Route`'s paths minus the ones this file
         * registers, and a guard in `scripts/check.*` holds it there: a route
         * added to a device and not thought about here would go quietly back
         * to being answered with the page.
         */
        val DEVICE_ONLY = setOf(
            "/admin-leave", "/admin-revoke", "/admins", "/check-updates",
            "/grant", "/join-hub", "/leave-hub", "/looks",
            "/pair-approve", "/pair-deny", "/pair-pending", "/pair-request",
            "/pair-status", "/play", "/player", "/stats",
            "/sync-now"
        )

        /**
         * Refuse anything a browser on another site initiated.
         *
         * The session is a header now and no cookie rides on a console route
         * (the kid's is scoped to /kid/), so this
         * is belt to those braces: a page on some other host on the LAN
         * cannot post here even with a credential it somehow holds. The same
         * reasoning as /pair-request in the app, which refuses any request
         * carrying an Origin at all.
         *
         * On the companion, and **shared with [HubKidServer]**: two copies
         * of a security check are two things to harden, and the second one
         * is the one somebody forgets — so there is one.
         */
        internal fun sameOrigin(ex: HttpExchange): Boolean {
            val origin = ex.requestHeaders.getFirst("Origin") ?: return true
            val host = ex.requestHeaders.getFirst("Host") ?: return false
            return origin.substringAfter("://") == host
        }

        /**
         * Drop a caller that opens a connection and then does not finish
         * asking.
         *
         * The device's `LanServer` gives every accepted socket `soTimeout =
         * 10_000`; this server had no equivalent, so a client that sent half a
         * request line held one of four worker threads until it felt like
         * leaving. Four of those is the hub, silently, with no log line — and
         * the route to it needs no token, because the request never gets far
         * enough to present one.
         *
         * The JDK's server exposes no socket to set a timeout on, so the
         * discipline goes on through the property its own `ServerConfig`
         * reads. That is read once per JVM, at the first `HttpServer.create`,
         * which is why this runs before it rather than in a constructor. It
         * sits on the companion from the days the kid app had a listener of
         * its own; with one listener [start] is the only caller, and the kid
         * routes get the same patience because they are registered on the
         * same server.
         *
         * Only the REQUEST side. `maxRspTime` is deliberately left alone: a
         * device pulling a whole crawled source out of `/index` over a tired
         * wifi link is legitimately slow, and a response timer would cut
         * exactly the transfer that most needs to finish — and under
         * /kid/media it would cut a video. An explicit `-D` on the JVM wins, so a
         * NAS running something unusual can still tune it.
         */
        internal fun applyRequestTimeout() {
            if (System.getProperty(REQUEST_TIMEOUT_PROPERTY) == null) {
                System.setProperty(REQUEST_TIMEOUT_PROPERTY, REQUEST_TIMEOUT_SECONDS.toString())
            }
        }
    }

    /**
     * Every route runs inside this. An exception escaping a handler leaves the
     * JDK server holding an open exchange with no response, so the caller waits
     * for its timeout and reads it as "the hub is down" rather than as a bug.
     */
    private fun guarded(ex: HttpExchange, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            System.err.println("route ${ex.requestURI} failed: ${e.message}")
            runCatching { respond(ex, 500, "error") }
        } finally {
            ex.close()
        }
    }

    private fun authorised(ex: HttpExchange): Boolean {
        val token = enrolmentOf(ex)
        if (token != null && tokens.isEnrolled(token)) {
            // Learn where to call this device back. Here because it is the one
            // gate every device call passes, and only for calls that proved a
            // token — an unauthenticated caller must not be able to move an
            // enrolled device's address and collect its nudges.
            tokens.noteSeen(
                token,
                ex.remoteAddress?.address?.hostAddress,
                ex.requestHeaders.getFirst("X-Device-Port")?.toIntOrNull() ?: 0,
                // And who it is. The token above is one this hub minted at
                // enrolment; this is the one the device itself resolves
                // config.deviceProfiles by, and the only way the hub can
                // learn it.
                announcedId(ex),
                now(),
                // And which build it runs, so the console can say when a
                // device is newer than this hub. A claim, shaped and bounded
                // in noteSeen; a build that does not send it records nothing.
                build = ex.requestHeaders.getFirst("X-Device-Build")
            )
            return true
        }
        respond(ex, 401, "not paired")
        return false
    }

    /**
     * The caller's credential at this hub: the one read of `X-Token` (guard
     * 88). Parsed, so a malformed one is no credential, and typed, so it
     * cannot be handed to anything that wants the device's own identity.
     */
    private fun enrolmentOf(ex: HttpExchange): EnrolmentToken? =
        EnrolmentToken.parse(ex.requestHeaders.getFirst("X-Token"))

    /**
     * Who the caller says it is: the one read of `X-Device-Id` (guards 24
     * and 88). Strict, because the first id an enrolment announces is kept for
     * good ([HubTokens.noteSeen]) and assignments are filed under it: every
     * build ever shipped sends 32 lowercase hex, so anything else is no
     * identity at all - not recorded, not a conflict, not a ledger writer.
     */
    private fun announcedId(ex: HttpExchange): PairingToken? =
        PairingToken.parse(ex.requestHeaders.getFirst("X-Device-Id"))

    /**
     * Null when the body is over [cap] — refused rather than read. [maxBody]
     * for every route but `/watchstate` and `/api/restore`, which name their own.
     */
    private fun readBody(ex: HttpExchange, cap: Int = maxBody): String? {
        val declared = ex.requestHeaders.getFirst("Content-Length")?.toIntOrNull()
        if (declared != null && declared > cap) return null
        val bytes = ex.requestBody.readNBytes(cap + 1)
        if (bytes.size > cap) return null
        return String(bytes, Charsets.UTF_8)
    }

    private fun respond(ex: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        securityHeaders(ex)
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    /**
     * The baseline headers every response carries, whatever it is.
     *
     * They used to be on the admin page alone, which is backwards: the page
     * is the one response that is plainly HTML and plainly ours, while a JSON
     * error a browser was steered into fetching is the one a sniffing content
     * type or a framing attack has something to work with. There are exactly
     * three response paths in this file — [respond], the page and the assets
     * — and guard 41 in scripts/check.* counts that each calls this; that
     * count is why this one-line wrapper over [HubHttp.securityHeaders]
     * exists.
     *
     * A hub also has no business being framed at all: the whole GUI is a
     * family's configuration behind a session header, on plain HTTP, on a
     * LAN. DENY rather than SAMEORIGIN because nothing on this origin frames
     * anything.
     */
    private fun securityHeaders(ex: HttpExchange) = HubHttp.securityHeaders(ex, kidOrigin = false)
}
