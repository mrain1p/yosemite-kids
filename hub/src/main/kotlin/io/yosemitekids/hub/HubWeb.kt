package io.yosemitekids.hub

import io.yosemitekids.app.data.MasterToken

import io.yosemitekids.app.data.ChannelIndex

import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.BuildSkew
import io.yosemitekids.app.data.CatalogueQueue
import io.yosemitekids.app.data.CatalogueWords
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ControlKind
import io.yosemitekids.app.data.CrawlWords
import io.yosemitekids.app.data.EnrolmentToken
import io.yosemitekids.app.data.Grant
import io.yosemitekids.app.data.FamilyDay
import io.yosemitekids.app.data.FirstKid
import io.yosemitekids.app.data.Page
import io.yosemitekids.app.data.PAUSE_UNTIL_RESUMED
import io.yosemitekids.app.data.Pin
import io.yosemitekids.app.data.Pins
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.Rulings
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.PROFILE_AVATARS
import io.yosemitekids.app.data.PROFILE_COLORS
import io.yosemitekids.app.data.SettingsLines
import io.yosemitekids.app.data.SettingsSurface
import io.yosemitekids.app.data.TIME_MULTIPLIERS
import io.yosemitekids.app.data.timeMultiplierLabel
import io.yosemitekids.app.data.SourceDoor
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.VideoRulings
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistParser
import io.yosemitekids.app.data.withoutMisfiled
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The admin GUI's data layer: which pages exist, what they render, and what an
 * edit from a browser does.
 *
 * Kept apart from [HubServer] because the server is about HTTP — bounds,
 * sessions, status codes — and this is about the family's settings. The one
 * rule crossing the boundary is that every edit goes through [HubStore.edit],
 * which stamps it. An unstamped edit carries no causality and loses to the
 * first peer that syncs, so a parent changing something on the NAS would watch
 * it silently revert.
 *
 * Edits are applied as a JSON patch over the stored document rather than
 * through a bespoke route per control. Two reasons, and the second is the one
 * that matters: a route per control is a route per control to forget, and the
 * merge is itself defined at the JSON level precisely so a field this build
 * does not model survives a round trip. Patching keys rather than rebuilding a
 * Whitelist keeps that property for everything the hub does not touch.
 */
object HubWeb {

    data class HubPage(val id: String, val title: String)

    /**
     * The pages this GUI serves, in the phone's own navigation order.
     *
     * Spelled out rather than derived from `SettingsSurface.Page`, and the
     * KDoc here claimed the opposite until 1.0.7. The list is held equal to
     * the manifest by guard 3, in both directions and both scripts: a page id
     * is the enum constant lowercased, so one invented on either side fails
     * the build. Deriving it would be strictly better — a list that cannot
     * drift beats a list watched by a guard — but guard 3 finds its page ids
     * by grepping the string literals below, so the two have to change
     * together, in both scripts, with the negative test.
     *
     * The titles are the manifest's, though: the ids are what guard 3 reads,
     * and the words are what drifted. "How videos are listed" was spelled
     * here, twice in index.html and four times on the phone, and outlived the
     * page it described.
     */
    val pages: List<HubPage> = listOf(
        HubPage("kids", Page.KIDS.title),
        HubPage("channels", Page.CHANNELS.title),
        HubPage("screening", Page.SCREENING.title),
        HubPage("playback", Page.PLAYBACK.title),
        HubPage("listing", Page.LISTING.title),
        HubPage("devices", Page.DEVICES.title),
        HubPage("backup", Page.BACKUP.title)
    )

    /**
     * Root keys a browser may set.
     *
     * An allowlist rather than a denylist: a new field added to the config by a
     * future build must be opted in deliberately, not exposed by accident. The
     * three deliberate omissions are `sync` (the merge's own bookkeeping, which
     * only the stamper may write), `master` (elected between devices, not
     * chosen), and `updatedAt` (stamped at serialization).
     *
     * `grants` is a fourth, and for a harder reason than the other three: a
     * patch **replaces** the key it names, so a browser that could set the
     * array could also leave an entry out of it — and a grant missing from a
     * save is expiry to the stamper, which tombstones that `grant|<id>` unit
     * for the whole fleet. It could equally send an id already live somewhere
     * as a merge key. Extra minutes therefore have a route of their own,
     * [grant], which only ever appends and mints the id here.
     *
     * `ai` is here but its key never is — see [scrubPatch].
     *
     * `aiAllowed`, `blockedFor` and `allowedFor` are the review queue's three
     * rulings, and they stay patchable for one reason: a console shell the
     * service worker cached before [rule] existed still patches them, and a
     * key taken away would turn its buttons into 400s until it refreshed. The
     * console's own page no longer sends them. It rules through
     * `POST /api/rule`, which decides the answer here by `VideoRulings` under
     * the store lock (guard 87), because a whole-map patch from a page a
     * moment behind is exactly how a co-parent's per-kid block was lifted:
     * dropping an `aiAllowed` or `allowedFor` entry hides a video again,
     * which is the safe way to fail, while dropping a `blockedFor` entry
     * lifts a block for one kid, which is not. They differ from `grants`,
     * which is not patchable at all, in what a *missing* entry means: a grant
     * left out of a save is expiry, tombstoned for the whole fleet, and
     * grants come and go every day.
     *
     * `home` is the pinned hero's container, and the editor that writes it
     * lives on the Listing page (`listing-pins`). Safe as a whole-object
     * patch because the stamper diffs it per card, so it is the same shape as
     * the phone's whole-form save — and a card left out of it is an unpin,
     * which is what leaving a card out means. Two things follow from that and
     * both are handled rather than hoped about: the browser re-reads `home`
     * immediately before every pin edit, because a card missing from a copy
     * fetched two minutes ago is an unpin nobody asked for; and the ranks in
     * an incoming `home` are ignored entirely — see [normalisedPins].
     *
     * `homeZone` is the family's clock (the home-zone control), and only a
     * zone this box can read is taken: see [zoneRefused].
     */
    private val PATCHABLE = setOf(
        "entries", "blocked", "profiles", "limits", "ai", "deviceProfiles",
        "sponsorSkip", "autoplay", "suggest", "listen",
        "qualityTv", "qualityPhone",
        "showVideoAge", "pageSize", "channelLayout", "channelOrder",
        "aiAllowed", "blockedFor", "allowedFor", "home", HOME_ZONE
    )

    private const val HOME_ZONE = "homeZone"

    /** The zone a patch names, or null when it names none this box can read. */
    private fun namedZone(patch: JSONObject): String? =
        if (patch.isNull(HOME_ZONE)) null
        else patch.optString(HOME_ZONE).takeIf { FamilyDay.zoneOrNull(it) != null }

    /**
     * Whether [patch] names a home zone this hub will not store: one
     * FamilyDay.zoneOrNull cannot read, or none at all. The key is dropped
     * from the patch and the rest of it lands ([applyPatch]); the route says
     * why (UNKNOWN_ZONE), so the page can ask for the nearest city when this
     * box's zone database is older than the browser's.
     *
     * A name nobody can read is no zone, because every reader resolves it
     * that way, and clearing it from a page would only put every browser back
     * behind "Something is not set up". Neither face offers a clear. The page
     * proposes the browser's own zone and never this container's, which is
     * not the family's (guard 27).
     */
    fun zoneRefused(patch: JSONObject): Boolean = patch.has(HOME_ZONE) && namedZone(patch) == null

    /** Everything the page renders, in one round trip. */
    fun state(
        store: HubStore,
        tokens: HubTokens,
        dataDir: String,
        now: Long,
        index: ChannelIndex? = null,
        /** The verdicts this hub holds, for the review queue. Null in tests that have none. */
        screening: ScreeningStore? = null,
        master: HubMaster? = null,
        crawl: HubCrawl? = null,
        /** When this process started, for the health block. 0 when nobody said. */
        startedAt: Long = 0L,
        /**
         * The browsers claimed for the kid app, for the card that revokes
         * one. Null in tests that have none, which the page renders as an
         * empty list rather than as an error.
         */
        browsers: HubBrowsers? = null,
        /** What the clients have reported going wrong, for the Devices page. Null in tests that have none. */
        reports: HubReports? = null,
        /**
         * Today's screen time per kid, from the hub's own clock and the
         * family's own zone. Null on a hub built without a policy, which the
         * page renders as no bar rather than as an empty one.
         *
         * It is here because the console had started answering the question
         * itself: `bonusToday()` in index.html re-implemented `Grants.forKid`
         * plus `Budget.bonusMs` in JavaScript, bucketed by `new Date()` — the
         * PARENT's clock, in whatever zone that phone is in, where every
         * other face buckets by `homeZone`, which index.html did not then
         * read at all. A parent travelling, or opening the console either
         * side of local midnight, was reading a bonus for a different day than
         * the one the hub was enforcing.
         */
        policy: HubPolicy? = null,
        /**
         * The catalogue a parent's phone screens for the browser, for the
         * card that says how much of it is still hidden and who is screening
         * it. Null in tests that have none, which the page renders as no card.
         */
        catalogue: HubCatalogue? = null,
        /**
         * `YOSEMITE_KIDS_ADMIN_TOKEN` is set, so the recovery token is the
         * pinned one and the console must not offer to mint another: the
         * pinned value overrides any stored token, so a minted one could
         * never sign in.
         */
        recoveryPinned: Boolean = false
    ): String {
        val config = runCatching { store.load() }.getOrElse { Whitelist(emptyList(), emptySet()) }
        // Keyless, and explicitly so. `config` comes off the hub's own disk,
        // which has had the key stripped from it, so `toJson` would write
        // `apiKey: ""` — an empty field, but a field, and one that would
        // start carrying a value the first time anything overlays the key
        // before getting here. The page has no use for it: it renders the
        // key's last four characters from `hub.keyTail` and never its value.
        val raw = runCatching { JSONObject(ConfigJson.toJson(config, includeSecrets = false)) }
            .getOrElse { JSONObject() }

        // The search index as the console's Search index card (App, hub &
        // backup) tells it: who builds it, how far it is, whether anyone is
        // pulling it, and how long the crawl has stood aside for a watching
        // child. Counted against the
        // config's channels, not the index's files, so a channel added an
        // hour ago reads as "not yet indexed" rather than not at all.
        val indexJson = index?.let { ix ->
            val states = ix.allStates()
            val holder = config.masterDeviceToken
            val lastRun = ix.lastRunInfo()
            JSONObject()
                .put("sources", config.sources.size)
                .put("complete", config.sources.count { states[it.id]?.complete == true })
                .put("videos", config.sources.sumOf { states[it.id]?.count ?: 0 })
                // Channels YouTube refused outright, in YouTube's words, so the
                // Channels page can say so beside the row and the Search index
                // card can list them. The videos already indexed stay until the parent
                // removes the channel; that is their call, not the crawl's.
                .put(
                    "gone",
                    JSONArray().also { arr ->
                        config.sources.forEach { e ->
                            val s = states[e.id] ?: return@forEach
                            val why = s.gone ?: return@forEach
                            arr.put(
                                JSONObject().put("id", e.id).put("name", e.label ?: e.id)
                                    .put("reason", why).put("at", s.goneAt)
                            )
                        }
                    }
                )
                .put(
                    "lastRun",
                    lastRun?.let { r -> JSONObject().put("at", r.atMillis).put("pages", r.pages).put("failed", r.failed) }
                        ?: JSONObject.NULL
                )
                // The REF, not the token. A parent needs to know whether
                // anyone is building the index and whether it is this box;
                // the page tests this for truthiness and reads the two
                // booleans below for the rest. Eight characters also match
                // the Devices rows, which have always been refs.
                .put("master", holder?.let { deviceRef(it) } ?: "")
                .put("masterIsMe", MasterToken.heldBy(config, tokens.selfToken()))
                .put("masterIsHub", MasterToken.isHub(holder))
                .put("armed", tokens.armed(now))
                .put("lastPullAt", tokens.devices().maxOfOrNull { it.pulledAt } ?: 0L)
                .put("election", master?.last ?: "")
                .put("crawl", crawl?.last ?: "")
                .put("paused", crawl?.paused ?: false)
                // The count and its bound both from the crawl, so the card
                // never carries a copy of the number it explains.
                .put("standingAside", crawl?.stoodAside ?: 0)
                // The card's sentence, in the words the phone's hub row uses
                // too (CrawlWords), so the page builds none of its own.
                .put("standingAsideLine", (crawl?.stoodAside ?: 0).let { n ->
                    if (n > 0) CrawlWords.standingAside(n).replaceFirstChar { it.uppercase() } else JSONObject.NULL
                })
                .put("standAsideLimit", HubCrawl.STAND_ASIDE_TICKS)
        }

        val devices = JSONArray()
        // Read once: the rows below and the hub's own "behind" are the same
        // list, and devices.json is a file read each time it is asked.
        val enrolled = tokens.devices()
        enrolled.forEach {
            devices.put(
                JSONObject()
                    // Never the token itself. It is a bearer credential, and a
                    // page has no use for one it can only hand back.
                    .put("ref", deviceRef(it.token))
                    .put("name", it.name)
                    .put("enrolledAt", it.enrolledAt)
                    // Where it called from and when — the two facts the hub
                    // actually knows about a device, and the two a parent asks
                    // for when one has gone quiet. Learned on authenticated
                    // calls only (HubServer.authorised); the hub never goes
                    // looking, which is what guard 7 is about.
                    .put("address", it.address ?: "")
                    .put("lastSeenAt", it.lastSeenAt)
                    // By the device's own identity, which is the key every
                    // device reads this map by — see [assignDevice].
                    .put("kid", it.deviceId?.let { id -> config.deviceProfiles[id] } ?: "")
                    // Zero means "watching is on here", which is how the page
                    // reads an absent entry too - see `Whitelist.devicePaused`.
                    .put("pausedUntil", it.deviceId?.let { id -> config.devicePaused[id] } ?: 0L)
                    // Whether it has ever said who it is. Until it has, the
                    // page offers no kid chips rather than offering an
                    // assignment that would be filed nowhere.
                    .put("known", it.deviceId != null)
                    .put("idConflict", it.idConflict)
                    // "parent" or "device": what the approver filed it as, which
                    // decides whether it is handed the AI key. A parent's phone
                    // enrolled before Kind existed reads "device" here, and the
                    // page says how to fix it.
                    .put("kind", it.kind.name.lowercase())
                    // The build it last said it runs (X-Device-Build), for the
                    // device page; "" from a build that does not say.
                    .put("build", it.build ?: "")
            )
        }

        val pending = JSONArray()
        // Who is knocking, and since when; never the code. The page lists them
        // read-only - a code is approved by the joining phone, where the admin
        // secret is typed - and has no use for half an enrolment credential.
        tokens.pending(now).forEach {
            pending.put(JSONObject().put("name", it.name).put("createdAt", it.createdAt))
        }

        // Claimed browsers, by the short reference the page revokes with —
        // never the cookie value. A page that could read one back would be a
        // page that could hand a child's credential to anyone looking over a
        // parent's shoulder, and the page has no use for it: it administers,
        // it does not watch.
        val watchers = JSONArray()
        browsers?.browsers()?.forEach {
            watchers.put(
                JSONObject()
                    .put("ref", it.ref)
                    .put("kid", it.kid)
                    .put("claimedAt", it.claimedAt)
                    .put("lastSeenAt", it.lastSeenAt)
                    // Coarse words HubBrowsers chose at claim time, blank for
                    // a row from before it did, so two of a kid's screens read
                    // as two things and not as "browser" twice.
                    .put("device", it.device)
                    .put("browser", it.app)
            )
        }

        // Read once: the review card shows it, and the screening row counts it.
        val reviewView = reviewJson(screening, config)

        val outstanding = JSONArray()
        SettingsSurface.outstandingOnHub().forEach {
            outstanding.put(JSONObject().put("title", it.title).put("page", it.page.title))
        }

        return JSONObject()
            .put("pages", JSONArray().also { arr -> pages.forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title)) } })
            // Every control this face is expected to render, with the words to
            // render it with. The page builds the plain ones from this alone —
            // which is the whole point: a new toggle on an existing page is one
            // declaration in :core and nothing at all in index.html.
            .put("controls", controlsJson())
            // The pinned hero's one number the page needs, from :core rather
            // than typed into index.html. The page decides nothing else about
            // the row — the ranks it would otherwise have to space are minted
            // by normalisedPins — but it does have to know when to stop
            // offering "Pin a channel", and a 3 typed here would be a second
            // cap to drift from the renderer's.
            .put("pins", JSONObject().put("max", Pins.MAX))
            // The home's catalogue for the row editor: every shelf this build
            // draws, in default order, with the one spelling of its name.
            // From :core, so the editor cannot offer a shelf the home cannot
            // draw or call one something the kid page does not.
            .put(
                "shelves",
                JSONArray().also { arr ->
                    io.yosemitekids.app.ui.HOME_SHELVES.forEach { id ->
                        arr.put(JSONObject().put("id", id).put("label", io.yosemitekids.app.ui.homeShelfLabel(id)))
                    }
                }
            )
            // The rows a parent may ADD to a home beside the catalogue: every channel
            // of the family, and every playlist the crawl has indexed for one
            // (HomeRowKind). Labels resolved here, once, so the page names none;
            // `src` is the channel each belongs to, so the page offers a kid only
            // the rows whose channel that kid can see, as it does the pins.
            .put(
                "rowOptions",
                JSONArray().also { arr ->
                    config.sources.forEach { e ->
                        val name = e.label ?: e.id
                        arr.put(
                            JSONObject().put("id", io.yosemitekids.app.ui.HomeRowKind.channelRow(e.id))
                                .put("label", name).put("src", e.id)
                        )
                        index?.loadPlaylists(e.id)?.playlists?.forEach { p ->
                            if (p.videoIds?.isNotEmpty() == true) {
                                arr.put(
                                    JSONObject().put("id", io.yosemitekids.app.ui.HomeRowKind.playlistRow(p.id))
                                        .put("label", "${p.name} · $name").put("src", e.id)
                                )
                            }
                        }
                    }
                }
            )
            // The document itself, minus its bookkeeping. The page renders from
            // this, so a control is only ever as stale as the last fetch.
            .put("config", pauseByName(withoutCredentials(raw.apply { remove("sync") })))
            // Which is why the feed is lifted out first: it lives inside that
            // bookkeeping, and until now nothing rendered it anywhere but the
            // phone. See [changesJson].
            .put("changes", changesJson(config))
            // The channels no kid of this family can see, and the words to mark
            // them with. Decided here by KidRefs, worded by SettingsSurface,
            // so the console neither re-derives which rows are reserved nor
            // spells them differently from the phone.
            .put(
                "reserved",
                JSONObject()
                    .put("ids", JSONArray(config.reservedSources().map { it.id }))
                    .put("these", SettingsSurface.RESERVED_THESE)
                    .put("one", SettingsSurface.RESERVED_THIS)
                    .put("removal", SettingsSurface.KID_REMOVAL_NOTE)
            )
            // Today, per kid, decided where every other face's day is decided.
            .put("today", todayJson(config, policy))
            // The parent's sentences about these settings, built where the
            // phone builds them, so the console draws them and spells none of
            // its own (guard 99): the root rows, the screening tile, and every
            // pause, with the hub's clock and its own review queue.
            .put("lines", linesJson(config, reviewView, now))
            .put("words", JSONObject(SettingsLines.words()))
            // A channel's rates, slowest-counting first, with the tag a kid
            // sees on the tile. One list: the console offered a 2x no other
            // face has, and editChannel now refuses anything off it.
            .put(
                "rates",
                JSONArray().also { arr ->
                    SettingsLines.rates.forEach { arr.put(JSONObject().put("value", it).put("label", timeMultiplierLabel(it))) }
                }
            )
            // What a kid can look like and how old they can be, from :core,
            // so the console's pickers offer the phone's set and nothing else.
            .put(
                "kidLook",
                JSONObject()
                    .put("avatars", JSONArray(PROFILE_AVATARS))
                    .put("colors", JSONArray(PROFILE_COLORS))
                    .put("ages", JSONObject().put("min", SettingsLines.KID_AGES.first).put("max", SettingsLines.KID_AGES.last))
            )
            // What the AI is holding back, and what it blocked. Null on a hub
            // built without a verdict store at all, which the page renders as
            // "nothing here yet" rather than as an error.
            .put("review", reviewView)
            // How many indexed videos the browser cannot show for want of a
            // verdict, and who is screening them, in sentences the phone's AI
            // page says too (CatalogueWords): the page draws them and decides
            // nothing.
            .put("catalogue", catalogueJson(config, index, catalogue, now))
            .put("devices", devices)
            .put("browsers", watchers)
            // What the clients reported going wrong, newest first. An empty
            // list on a hub built without the store, never an absent key.
            .put("reports", reports?.recent() ?: org.json.JSONArray())
            .put("pending", pending)
            .put("versions", HubVersions.list(store))
            .put("index", indexJson ?: JSONObject.NULL)
            .put(
                "hub",
                JSONObject()
                    .put("hash", store.fingerprint())
                    .put("updatedAt", store.updatedAt())
                    // Which build a parent is looking at, on the page they
                    // would look at. `docker pull` is silent about whether it
                    // moved, and an image left behind does not merely lack a
                    // control — it drops the config key behind it on the next
                    // save here (hub/build.gradle.kts says why). This is the
                    // number to read back when a setting will not stick.
                    .put("version", HubBuild.VERSION)
                    // A device newer than this hub has called it: the one state
                    // in which a save here can drop a setting. Same rule and
                    // words as the phone's (BuildSkew).
                    .put("behind", behindJson(HubBuild.VERSION, enrolled))
                    // The kids a browser cannot play for until the family
                    // names its clock, as the parent's sentence (empty when
                    // none): the banner on every console page. Asked of the
                    // predicate ScreenTime's refusal asks, kid by kid, so the
                    // banner names exactly the children who are refused.
                    .put("homeZoneNeeded", homeZoneNeeded(config))
                    .put("dataDir", dataDir)
                    // The one state in which the console must not be believed:
                    // a config.json that is there and will not parse reads as
                    // a family with no children and no channels, and a parent
                    // adding them back would write that emptiness over it.
                    // Every save is refused with this reason until it is
                    // restored (HubServer.mutate). Lock-free: the poll must
                    // not queue behind the write it is reporting on.
                    .put("configOk", store.configOk())
                    // Whether this box holds the AI key, and the most the page
                    // may ever be shown of it. Never the value: a field that
                    // rendered it back would put a credential into a browser,
                    // its autofill and every screenshot of this page.
                    .put("holdsKey", store.holdsKey())
                    .put("keyTail", store.keyTail())
                    .put("deviceCount", tokens.devices().size)
                    .put("recoveryPinned", recoveryPinned)
                    // Where the kid app is on this origin, for the card that
                    // tells a parent what to open on the tablet. A path, not
                    // a port: one address for the whole hub.
                    .put("kidPath", HubKidServer.KID_PATH)
                    .put("startedAt", startedAt)
                    // The one health number a NAS actually needs. A volume
                    // that fills up takes the atomic write with it — the
                    // temp file is written, the rename never happens — and
                    // the symptom is settings that stop sticking with
                    // nothing on screen to explain it. Best effort: a bind
                    // mount whose backing store cannot be queried answers 0,
                    // which the page renders as nothing rather than as "no
                    // space left".
                    .put("freeBytes", runCatching { File(dataDir).usableSpace }.getOrDefault(0L))
                    // Named, not counted. "Six groups still to come" tells a
                    // parent nothing; the list tells them whether the one they
                    // want is among them.
                    .put("outstanding", outstanding)
            )
            .toString()
    }

    /**
     * How many held-back videos the page is handed at once.
     *
     * The store holds thousands of verdicts, and a browser asked to draw five
     * thousand cards with a thumbnail each — over a home LAN, from a NAS — is a
     * page nobody opens twice. A parent rules from the top; the count beside
     * the list says how much is behind it.
     */
    internal const val MAX_REVIEW_SHOWN = 60

    /**
     * The AI's two piles, as the review queue draws them.
     *
     * Nothing is looked up to build this. A `ScreeningStore.Entry` already
     * carries the title, channel, thumbnail and the AI's own reason, because a
     * device stored them for exactly this purpose — which is why the hub needs
     * no video cache, no feed and no crawl to put a queue on the page. The
     * thumbnails are URLs the **browser** fetches; this box asks YouTube for
     * nothing, so guard 7 is untouched. That it is the browser and not the hub
     * is a real statement about a page a parent opens, and `docs/HUB.md` makes
     * it.
     *
     * The queue drops whatever the family has already ruled on — the same set
     * the phone calls `resolved` — because a card answered on one face must not
     * come back on the other. The blocked pile is deliberately *not* filtered:
     * it exists so a wrong call can be overruled, and a video allowed for one
     * kid is still blocked for the rest.
     */
    private fun reviewJson(screening: ScreeningStore?, config: Whitelist): Any {
        screening ?: return JSONObject.NULL
        val rules = config.ai.rulesVersion
        val ruled = config.blockedVideoIds + config.aiAllowedVideoIds +
            config.blockedFor.keys + config.allowedFor.keys
        val flagged = runCatching { screening.flagged(rules) }.getOrDefault(emptyList())
        val queue = flagged.filter {
            it.second.verdict == AiScreener.Verdict.REVIEW && it.first !in ruled
        }
        val blocked = flagged.filter { it.second.verdict == AiScreener.Verdict.BLOCK }
        return JSONObject()
            .put("rulesVersion", rules)
            .put("screened", runCatching { screening.screenedCount(rules) }.getOrDefault(0))
            .put("queue", flaggedJson(queue.take(MAX_REVIEW_SHOWN), config))
            .put("queueTotal", queue.size)
            .put("blocked", flaggedJson(blocked.take(MAX_REVIEW_SHOWN), config))
            .put("blockedTotal", blocked.size)
            // What allowing some kids over a family block costs, in the words
            // the phone's dialog uses; the page shows it beside the chips of
            // an item marked `familyBlocked`.
            .put("splitNote", SettingsSurface.RULING_SPLIT_NOTE)
    }

    /**
     * The catalogue card: how many indexed videos the browser cannot show for
     * want of a verdict, whether the hub has stopped offering them, and which
     * phone is screening them.
     *
     * Rendered here, every sentence, from CatalogueWords - the words the
     * phone's AI page says about the same state - so the console builds none
     * and the two faces cannot say one count two ways. A volunteer that has
     * not asked for over an hour is not "screening": a phone turned off or a
     * switch turned off looks exactly like that, so the card says nobody is
     * and when that phone last asked.
     */
    private fun catalogueJson(
        config: Whitelist,
        index: ChannelIndex?,
        catalogue: HubCatalogue?,
        now: Long
    ): Any {
        catalogue ?: return JSONObject.NULL
        val states = index?.allStates().orEmpty()
        val indexed = config.sources.sumOf { states[it.id]?.count ?: 0 }
        val on = config.ai.enabled
        val s = if (on) runCatching { catalogue.summary(config) }.getOrNull() else null
        val volunteer = catalogue.volunteer
        val lines = ArrayList<String>()
        when {
            !on -> lines += CatalogueWords.OFF
            indexed == 0 -> lines += CatalogueWords.NO_INDEX
            s == null || s.waiting == 0 -> lines += CatalogueWords.ALL_SCREENED
            else -> {
                lines += CatalogueWords.hidden(s.waiting)
                when {
                    s.full -> lines += CatalogueWords.full(catalogue.ceiling)
                    volunteer != null && now - volunteer.second < VOLUNTEER_FRESH_MS ->
                        lines += CatalogueWords.volunteer(volunteer.first, now - volunteer.second)
                    else -> {
                        lines += CatalogueWords.NOBODY
                        volunteer?.let { lines += CatalogueWords.lastAsked(it.first, now - it.second) }
                    }
                }
            }
        }
        if (s != null && s.setAside > 0) lines += CatalogueWords.setAside(s.setAside)
        return JSONObject()
            .put("on", on)
            .put("indexed", indexed)
            .put("waiting", s?.waiting ?: 0)
            .put("full", s?.full ?: false)
            .put("setAside", s?.setAside ?: 0)
            .put("ceiling", catalogue.ceiling)
            .put("batch", CatalogueQueue.BATCH)
            .put("gapMinutes", CatalogueQueue.MIN_GAP_MS / 60_000L)
            .put(
                "volunteer",
                volunteer?.let { JSONObject().put("name", it.first).put("at", it.second) } ?: JSONObject.NULL
            )
            .put("title", CatalogueWords.TITLE)
            .put("hint", CatalogueWords.HINT)
            .put("lines", JSONArray(lines))
            // The Screening row's summary on the console's home, when nothing
            // waits for a parent's OK but videos wait for a verdict.
            .put("line", if (s != null && s.waiting > 0) CatalogueWords.short(s.waiting) else JSONObject.NULL)
    }

    /** Four of a phone's quarter hours: a volunteer quieter than this is not screening. */
    private const val VOLUNTEER_FRESH_MS = 60 * 60_000L

    /**
     * Each channel's listed videos and why some are hidden, for the console's
     * channel list (`GET /api/channel-screening`): `{"<entry id>": {shown,
     * waiting, held, blocked, line}}`, or `{}` while screening is off or on
     * a hub built without a catalogue. On demand and never in /api/state: it
     * reads every channel's index rows, which a twenty-second poll must not.
     * Counted by [HubCatalogue.bySource] and worded by
     * SettingsSurface.screeningLine, the sentence the phone's source page
     * says, so the page builds none.
     */
    fun channelScreening(store: HubStore, catalogue: HubCatalogue?): String {
        catalogue ?: return "{}"
        val config = runCatching { store.load() }.getOrNull() ?: return "{}"
        if (!config.ai.enabled) return "{}"
        val out = JSONObject()
        catalogue.bySource(config).forEach { (id, t) ->
            out.put(
                id,
                JSONObject()
                    .put("shown", t.shown)
                    .put("waiting", t.waiting)
                    .put("held", t.held)
                    .put("blocked", t.blocked)
                    .put("line", SettingsSurface.screeningLine(t.shown, t.waiting, t.held, t.blocked))
            )
        }
        return out.toString()
    }

    private fun flaggedJson(entries: List<Pair<String, ScreeningStore.Entry>>, config: Whitelist): JSONArray =
        JSONArray().also { arr ->
            val r = Rulings.of(config)
            val kids = config.profiles.map { it.id }.toCollection(LinkedHashSet())
            entries.forEach { (id, e) ->
                arr.put(
                    JSONObject()
                        .put("id", id)
                        .put("title", e.title)
                        .put("channel", e.channel)
                        .put("thumb", e.thumb ?: "")
                        .put("why", e.reason)
                        .put("at", e.at)
                        // What is in force per kid, read through a family
                        // block, which the raw maps cannot say: the chips draw
                        // these rather than deciding them (guard 87).
                        .put("allowFor", JSONArray(VideoRulings.allowedKids(r, id, kids).toList()))
                        .put("blockFor", JSONArray(VideoRulings.blockedKids(r, id, kids).toList()))
                        .put("familyBlocked", id in r.blocked)
                        // Per-kid verdicts, so a card can say "held for Dave ·
                        // fine for Katy" in the phone's own words instead of
                        // asking for one answer on behalf of every child.
                        .put(
                            "forKids",
                            JSONObject().also { o ->
                                e.perProfile.forEach { (pid, v) -> o.put(pid, v.name) }
                            }
                        )
                )
            }
        }

    /**
     * The change feed, newest first.
     *
     * Nothing here is computed: every stamped edit and every merge already
     * appends a line through `ConfigMerge.describe`'s own vocabulary, and the
     * config this hub is holding carries the last `SyncMeta.MAX_LOG` of them.
     * They had simply never been rendered anywhere but the phone — so "why
     * did the TV change?" was unanswerable on the one box in the house that
     * had the answer sitting on its disk.
     *
     * Both stamps travel. `at` is forced monotonic (see `ConfigStamp.stamped`)
     * so a device whose clock came back wrong can still win its own edit, and
     * showing that value would hand a parent a time that never happened; the
     * page prefers `shownAt` for exactly the reason the phone's `ChangeRow`
     * does, and falls back when an older build minted no `shownAt`.
     */
    private fun changesJson(config: Whitelist): JSONArray =
        JSONArray().also { arr ->
            config.sync.log.asReversed().forEach { c ->
                arr.put(
                    JSONObject()
                        .put("code", c.code)
                        .put("text", c.text)
                        .put("who", c.who)
                        .put("at", c.at)
                        .put("shownAt", c.shownAt)
                )
            }
        }

    /**
     * The manifest's controls, as the browser needs them.
     *
     * Exactly [SettingsSurface.hubControls] — no more, because a control from a
     * group the manifest says is not ready here would render an edit that is
     * not meant to exist yet, and no less, because guard 26(b) checks the same
     * list from the other end.
     *
     * `null` is a real option value (Off, Auto, All) and travels as JSON null,
     * which the patch path reads as "unset this key" — see [applyPatch].
     */
    private fun controlsJson(): JSONArray {
        val groupOf = SettingsSurface.sections.flatMap { s -> s.controls.map { it.id to s } }.toMap()
        return JSONArray().also { arr ->
            SettingsSurface.hubControls().forEach { c ->
                val section = groupOf.getValue(c.id)
                arr.put(
                    JSONObject()
                        .put("id", c.id)
                        .put("group", section.id)
                        // The group's name, so a card the page builds for a
                        // group is titled in the phone's words, not its own.
                        .put("groupTitle", section.title)
                        .put("page", pageIdOf(section.page))
                        .put("label", c.label)
                        .put("sub", c.sub)
                        .put("kind", c.kind.name)
                        .put("json", c.json)
                        .put("unit", c.unit)
                        .put("min", c.min ?: JSONObject.NULL)
                        .put("max", c.max ?: JSONObject.NULL)
                        // What an absent key reads as, so an unset chip row
                        // lights the chip the phone lights.
                        .put("unset", c.unset ?: JSONObject.NULL)
                        .put(
                            "options",
                            JSONArray().also { opts ->
                                c.options.forEach { o ->
                                    opts.put(
                                        JSONObject()
                                            .put("value", o.value ?: JSONObject.NULL)
                                            .put("label", o.label)
                                    )
                                }
                            }
                        )
                )
            }
        }
    }

    /**
     * A device's stable short reference. Enough to tell two devices apart and
     * to name one, without handing the browser a credential.
     */
    fun deviceRef(token: String): String = token.take(8)

    /** An enrolled device's ref. The String form stays for the master holder, which may be any kind of token. */
    fun deviceRef(token: EnrolmentToken): String = deviceRef(token.value)

    /**
     * Each kid's day, as the console may draw it.
     *
     * **The figure is the whole family's, not one screen's.** `timeFor` with
     * no viewer counts every device under the default per-device budget,
     * which is the strictest reading and the right one for a parent: the
     * question a console answers is "how much has Ada watched today", not
     * "what is left on the iPad in her hands". A child's own bar, on their
     * own tablet, is the per-browser figure and will legitimately differ —
     * so `shared` rides along, because a page that drew the two as the same
     * number would be lying to whichever parent compared them.
     *
     * Absent for a kid with no budget: null is not zero, and a family with no
     * rule gets no bar rather than an empty one.
     */
    private fun todayJson(config: Whitelist, policy: HubPolicy?): JSONObject {
        val out = JSONObject()
        policy ?: return out
        config.profiles.forEach { p ->
            // Said, not skipped. The skip below drew a child who cannot watch
            // at all as a child with no rules; asked of the predicate rather
            // than read off the verdict's reason, because a paused kid's
            // verdict says PAUSED while the zone is still missing.
            if (config.needsHomeZoneFor(p.id)) {
                out.put(p.id, JSONObject().put("needsHomeZone", true))
                return@forEach
            }
            val verdict = runCatching { policy.timeFor(p.id, viewer = null) }.getOrNull() ?: return@forEach
            val today = verdict.today ?: return@forEach
            out.put(
                p.id,
                JSONObject()
                    .put("baseMinutes", (today.baseMs / 60_000L).toInt())
                    .put("bonusMinutes", (today.bonusMs / 60_000L).toInt())
                    .put("budgetMinutes", (today.budgetMs / 60_000L).toInt())
                    .put("spentMinutes", (today.spentMs / 60_000L).toInt())
                    .put("leftMinutes", (today.leftMs / 60_000L).toInt())
                    .put("spentFraction", today.spentFraction)
                    .put("bonusFraction", today.bonusFraction)
                    .put("shared", config.limitsFor(p.id).sharesBudget)
                    // The legend's words for that, the phone's own.
                    .put("scope", SettingsLines.usageScope(config.limitsFor(p.id).sharesBudget))
                    .put("day", verdict.day ?: "")
            )
        }
        return out
    }

    /**
     * `lines` in `/api/state`: every sentence about the settings that both
     * parent faces draw, from [SettingsLines] as the phone draws it. Playback
     * once said "quality auto" on the phone and "TVs auto" here, the screening
     * tile and the row under it said "Off" twice, and a pause with no end read
     * "Paused until midnight" on every console page, because each face built
     * its own. Here they are built once and the page only draws.
     *
     * A kid's `state` is the later of their own pause and the family's, as the
     * phone's kid card reads it; `own` is theirs alone, for their own page.
     * The channels row has no "with new videos" clause here: that is the
     * phone's own reading of its own tile cache, which this box does not keep.
     */
    private fun linesJson(config: Whitelist, review: Any, now: Long): JSONObject {
        val held = (review as? JSONObject)?.optInt("queueTotal", 0) ?: 0
        val family = config.limits.pausedUntilMillis
        val kids = JSONObject()
        config.profiles.forEach { p ->
            val own = p.limits.pausedUntilMillis
            val either = maxOf(own ?: 0L, family ?: 0L).takeIf { it > 0L }
            kids.put(
                p.id,
                JSONObject()
                    .put("heading", SettingsLines.pauseHeading(SettingsLines.PauseFor.Kid(p.name)))
                    .putOpt("state", SettingsLines.pauseState(either, now))
                    .putOpt("own", SettingsLines.pauseState(own, now))
            )
        }
        return JSONObject()
            .put("channels", SettingsLines.channels(config.sources.size, 0))
            .put("screening", SettingsLines.screening(config.ai.enabled, held, config.blockedVideoIds.size))
            .put(
                "screeningTile",
                JSONObject().put("text", SettingsLines.screeningTile(config.ai.enabled)).put("on", config.ai.enabled)
            )
            .put("playback", SettingsLines.playback(config.autoplayNext, config.qualityTv, config.qualityPhone))
            .put(
                "listing",
                SettingsLines.listing(config.pins.size, config.showVideoAge, config.channelLayout, config.channelOrder)
            )
            .put(
                "pause",
                JSONObject()
                    .put(
                        "family",
                        JSONObject()
                            .put("heading", SettingsLines.pauseHeading(SettingsLines.PauseFor.Everyone))
                            .putOpt("state", SettingsLines.pauseState(family, now))
                    )
                    .put("kids", kids)
            )
    }

    /**
     * The console's sentence for the kids refused for want of a home zone,
     * or "" when none is. Only kids: with none added, no browser can be
     * claimed, and the zone card on the Kids page says what a zone is for.
     */
    private fun homeZoneNeeded(config: Whitelist): String {
        val names = config.profiles.filter { config.needsHomeZoneFor(it.id) }.map { it.name }
        return if (names.isEmpty()) "" else SettingsSurface.homeZoneNeeded(names)
    }

    /**
     * The family document with every credential taken out of it.
     *
     * The console renders from the document, and the easiest way to render a
     * page from a document is to ship the document. So this route did, and
     * four credentials went out on every poll - to every signed-in tab, into
     * every network log, and into every screenshot a parent pastes into a
     * thread asking why their hub is slow:
     *
     *  - `profiles[].pin`, the four directions a child presses to reach
     *    their own row on the television. The console has no control for it
     *    - it is set on the phone - and never read it.
     *  - `profiles[].web`, the PBKDF2 record behind a kid's browser
     *    password. Not the password, but salt, iterations and hash for a
     *    credential that may be four characters long, which makes it an
     *    afternoon's offline guessing rather than a secret.
     *  - `master`, the pairing token of the phone that builds the index: a
     *    bearer credential for every device route on the LAN.
     *  - `deviceProfiles`, which is keyed BY device token.
     *  - `devicePaused`, keyed by device token like the one above (withheld
     *    since ROADMAP 10.3; the page reads each screen's freeze from its
     *    `devices` row, never from here).
     *
     * What the page actually asks of the first two is "is there one": it
     * draws "Set" or "Change" from `!!k.hasWeb` and nothing else. So that is
     * what it gets, and the record stays on the box. Nothing reads the last
     * three at all, and `devicePage`'s own KDoc says this hub "holds no
     * credential" on a device - which was true of what it stores and false
     * of what it served.
     *
     * [scrubPatch] is the other half: the page edits a kid by copying the
     * profile it was given, so what is withheld here must not read as a
     * removal on the way back.
     */
    private fun withoutCredentials(raw: JSONObject): JSONObject {
        raw.remove("master")
        raw.remove("deviceProfiles")
        raw.remove("devicePaused")
        val profiles = raw.optJSONArray("profiles") ?: return raw
        for (i in 0 until profiles.length()) {
            val p = profiles.optJSONObject(i) ?: continue
            p.remove("pin")
            if (p.remove("web") != null) p.put("hasWeb", true)
        }
        return raw
    }

    /**
     * Apply a patch of root keys to the stored config.
     *
     * Returns false when the patch names nothing settable, so the caller can
     * answer 400 rather than reporting a successful no-op.
     *
     * A key sent as JSON `null` is **removed**, not set to null. That is what
     * "no rule", "Auto" and "All" are on this wire: `ConfigJson` asks `has()`
     * before `getInt` in half a dozen places, so a literal null would throw
     * where absence means the default. Turning a rule off from the browser is
     * therefore a delete, and it has to be — the alternative is a control that
     * can be set and never cleared.
     *
     * A patch that sends `profiles` without a kid needs no scrub here:
     * `HubStore.edit` stamps through `ConfigStamp.stamped`, which resolves
     * that kid's channels to the Reserved sentinel, and drops their rulings
     * and device assignments, in the same write (KidRefs, guard 85).
     */
    fun applyPatch(
        store: HubStore,
        who: String,
        now: Long,
        patch: JSONObject,
        /**
         * The claim store, so a child who is deleted takes their browsers with
         * them. Null in tests that hold none.
         *
         * A browser's credential names a profile, and a profile that stops
         * existing does not stop the browser: `limitsFor` an unknown kid is
         * the **family default**, so a deleted child's tablet would quietly
         * carry on watching under the loosest rules in the house. Nothing
         * would throw and nothing on any screen would say so.
         */
        browsers: HubBrowsers? = null
    ): Boolean {
        // A zone this box cannot read is dropped here, before anything is
        // written, so the stored zone stays and the rest of the patch lands.
        val keys = patch.keys().asSequence().filter { it in PATCHABLE }
            .filterNot { it == HOME_ZONE && namedZone(patch) == null }.toList()
        if (keys.isEmpty()) return false

        // Read before the edit, so the comparison below is against what this
        // patch actually removed rather than against what it sent.
        val hadKids = if (browsers != null && "profiles" in keys) {
            runCatching { store.load().profiles.map { it.id } }.getOrDefault(emptyList())
        } else emptyList()

        store.edit(who, now) { current ->
            val doc = JSONObject(ConfigJson.toJson(current))
            // Held to the manifest's ranges HERE, on the patch alone, before
            // it is merged in.
            //
            // It ran over the merged document for one release, which is the
            // whole family config: so any console action at all - lifting a
            // pause, adding a channel, renaming a kid - silently rewrote every
            // out-of-range number anywhere in it. And `edit` stamps what it
            // changed, so a number the parent never touched was pushed to
            // every device as a rule they had just set. `refuseDistantPauses`
            // below states the same principle for its own field, and the
            // `home` clause states it again: "running it on every patch would
            // re-derive a row nobody touched".
            withDeclaredRanges(patch)
            keys.forEach { if (patch.isNull(it)) doc.remove(it) else doc.put(it, patch.get(it)) }
            mintKidIds(doc)
            keepAgesInRange(doc, current)
            refuseDistantPauses(doc, current, now)
            val patched = ConfigJson.fromJson(scrubPatch(doc, current).toString())
            // A kid this patch adds starts the way one added on the phone
            // does (FirstKid, in :core): the console sends a new kid with no
            // limits, so the first kid of a kid-less family takes the house
            // rules - which limitsFor would otherwise stop reading the moment
            // the kid exists - and a later kid takes the first kid's.
            val next = if ("profiles" in keys) FirstKid.seated(current, patched) else patched
            // Only when the patch actually named `home`. Running it on every
            // patch would re-derive a row nobody touched, and a row four cards
            // long from a build that allows four would be trimmed by an edit
            // to the AI model.
            if ("home" in keys) {
                next.copy(pins = normalisedPins(current, next), homeRows = normalisedRows(current, next))
            } else next
        }

        if (hadKids.isNotEmpty()) {
            val kept = runCatching { store.load().profiles.map { it.id } }
                .getOrDefault(hadKids).toSet()
            (hadKids - kept).forEach { browsers?.revokeFor(it) }
        }
        return true
    }

    /**
     * The home's rows, the way [normalisedPins] does the hero: the browser
     * sends one home's shelves in the parent's order with their flags, and
     * every rank is minted here by `HomeRows.withOrder` against what is
     * stored (guard 70). A home the patch does not list is reset to the
     * default, which is what leaving it out of a whole-object patch means.
     */
    private fun normalisedRows(current: Whitelist, next: Whitelist): List<io.yosemitekids.app.data.HomeRow> {
        val homes = (current.homeRows.map { it.kidId } + next.homeRows.map { it.kidId }).distinct()
        var rows = current.homeRows
        homes.forEach { kid ->
            rows = io.yosemitekids.app.data.HomeRows.withOrder(
                rows, kid,
                io.yosemitekids.app.data.HomeRows.rowsOf(next.homeRows, kid)
                    .map { io.yosemitekids.app.ui.HomeSection(it.id, it.enabled) },
                // The channels as this same patch leaves them, as for the
                // pins: one request may restrict a channel to one kid and add
                // its row for another, and the row has to lose.
                next.sources
            )
        }
        return rows
    }

    /**
     * The pinned hero as this hub will store it, given what a browser sent.
     *
     * **The browser's ranks are not read at all.** A page cannot mint one:
     * `Pins.RANK_STEP` spacing, the cap and the fail-closed filter are one set
     * of rules in `:core`, and a second copy of them in JavaScript would not
     * fail loudly — it would drift, and the symptom would be a home screen
     * whose order differs between the television and this box. So the array's
     * own **position** is the parent's order on the way in (it is
     * `Pins.ordered` on the way out, as everywhere else), and every rank is
     * minted here by [Pins.withRow] against the ranks already stored. An
     * unmoved card therefore keeps its rank and stamps nothing, exactly as it
     * does on the phone.
     *
     * Every row on either side is re-derived, and a row the patch does not
     * list is **emptied** — that is what leaving a card out of a whole-object
     * patch means, and it is why the page copies every other kid's cards
     * across from a copy it fetched moments before. A row that arrives in the
     * order it is already stored in mints nothing: `Pins.withRow` finds every
     * rank in place and touches none of them.
     *
     * What this cannot fix, and nothing here should pretend to: two parents
     * moving the same card resolve by the later stamp, silently, per card.
     */
    private fun normalisedPins(current: Whitelist, next: Whitelist): List<Pin> {
        // Both sides, so a row the patch emptied is emptied rather than kept.
        val rows = (current.pins.map { it.kidId } + next.pins.map { it.kidId }).distinct()
        var pins = current.pins
        rows.forEach { kid ->
            pins = Pins.withRow(
                pins, kid,
                next.pins.filter { it.kidId == kid }.map { it.sourceId },
                // The channels as this same patch leaves them: one request may
                // restrict a channel to one kid and pin it for another, and the
                // pin has to lose.
                next.sources
            )
        }
        return pins
    }

    /**
     * How far ahead of the hub's own clock a browser may put a pause.
     *
     * The hub reads no calendar: a container runs UTC and the family does not,
     * so "until midnight" is computed in the parent's browser and arrives as an
     * instant. Generous enough for any timezone plus a day, tight enough that a
     * mistyped or hostile value cannot pause a household for a month.
     */
    internal const val PAUSE_MAX_AHEAD_MS = 36L * 60 * 60 * 1000

    /**
     * A kid's age is one of [SettingsLines.KID_AGES], the range both faces
     * offer and the AI screener judges against. A patch naming any other age,
     * or one that is not a whole number, keeps the age stored - or none, for a
     * kid this patch adds. The console's free number field took a 40, and the
     * screener would have judged videos for a forty-year-old. Null is "not
     * set" and stays allowed.
     */
    private fun keepAgesInRange(doc: JSONObject, current: Whitelist) {
        val kids = doc.optJSONArray("profiles") ?: return
        val ages = SettingsLines.KID_AGES.first.toLong()..SettingsLines.KID_AGES.last.toLong()
        for (i in 0 until kids.length()) {
            val kid = kids.optJSONObject(i) ?: continue
            if (!kid.has("age")) continue
            // ConfigJson reads an age with getInt, so a null would fail the
            // whole document: "not set" is no key at all.
            if (kid.isNull("age")) { kid.remove("age"); continue }
            val sent = kid.opt("age")
            if ((sent is Int || sent is Long) && (sent as Number).toLong() in ages) continue
            val was = current.profile(kid.optString("id"))?.age
            if (was == null) kid.remove("age") else kid.put("age", was)
        }
    }

    /**
     * The open-ended pause as the console is handed it: `pausedOpen: true` in
     * place of `pausedUntil`, on the family's limits and on every kid's.
     *
     * [PAUSE_UNTIL_RESUMED] is Long.MAX_VALUE, which a browser cannot hold:
     * it reads 9223372036854776000 and sends that back with every edit that
     * copies a kid's limits, which [refuseDistantPauses] has to catch. So the
     * state travels by name, as it already did on `/api/devices`, and the
     * patch path turns the name back into the sentinel (guard 100). A timed
     * pause keeps its number: an instant a browser holds exactly.
     */
    private fun pauseByName(view: JSONObject): JSONObject {
        fun named(limits: JSONObject?) {
            if (limits?.opt("pausedUntil") == PAUSE_UNTIL_RESUMED) {
                limits.remove("pausedUntil")
                limits.put("pausedOpen", true)
            }
        }
        named(view.optJSONObject("limits"))
        val kids = view.optJSONArray("profiles") ?: return view
        for (i in 0 until kids.length()) named(kids.optJSONObject(i)?.optJSONObject("limits"))
        return view
    }

    /**
     * Refuse a pause the browser has just pushed further out than
     * [PAUSE_MAX_AHEAD_MS], and leave every other pause exactly as it was.
     *
     * A frozen SCREEN is bounded by the same horizon somewhere else: it is not
     * patchable at all, because a page holds an enrolment ref and the map is
     * keyed by the device's own token, so it arrives through
     * [pauseDevice] — which applies the bound where it resolves the key.
     *
     * Comparing against what is already stored is the whole subtlety. A blanket
     * clamp over the document would also judge pauses a *phone* set against a
     * clock this container may not agree with — so an unrelated edit made on
     * the NAS would quietly un-pause a family. Only a value this patch changed
     * is bounded.
     */
    private fun refuseDistantPauses(doc: JSONObject, current: Whitelist, now: Long) {
        fun keep(limits: JSONObject?, was: Long?) {
            limits ?: return
            // The name the view hands out (pauseByName) comes back as the
            // sentinel, and never reaches the document as a key of its own.
            if (limits.optBoolean("pausedOpen", false)) limits.put("pausedUntil", PAUSE_UNTIL_RESUMED)
            limits.remove("pausedOpen")
            if (!limits.has("pausedUntil")) return
            val sent = limits.opt("pausedUntil")
            // A number no Long holds is the sentinel as a browser spells it:
            // JavaScript prints Long.MAX_VALUE as 9223372036854776000, and
            // org.json hands that back as a BigInteger whose longValue() is
            // -9223372036854775616 (probed: optLong reads the wrapped value).
            // Read as an instant it was a pause that had lapsed, so a console
            // cached before pausedOpen lifted every open-ended pause with a
            // rename. It keeps what is stored instead, and a null removes.
            if (sent == JSONObject.NULL) { limits.remove("pausedUntil"); return }
            if (sent !is Int && sent !is Long) {
                if (was == null) limits.remove("pausedUntil") else limits.put("pausedUntil", was)
                return
            }
            val until = (sent as Number).toLong()
            // The open-ended pause is a NAMED state, not a mistyped instant:
            // it is the one value past the horizon this is allowed to carry,
            // and refusing it would make the console the one face that cannot
            // say "until I turn it back on".
            if (until == PAUSE_UNTIL_RESUMED) return
            if (until <= now + PAUSE_MAX_AHEAD_MS || until == was) return
            if (was == null) limits.remove("pausedUntil") else limits.put("pausedUntil", was)
        }
        keep(doc.optJSONObject("limits"), current.limits.pausedUntilMillis)
        val kids = doc.optJSONArray("profiles") ?: return
        for (i in 0 until kids.length()) {
            val kid = kids.optJSONObject(i) ?: continue
            keep(
                kid.optJSONObject("limits"),
                current.profile(kid.optString("id"))?.limits?.pausedUntilMillis
            )
        }
    }

    // --- extra minutes ----------------------------------------------------

    /** What a grant did, so the page can say something true when it did nothing. */
    enum class Granted { OK, BAD_KID, BAD_MINUTES, BAD_DATE }

    /**
     * How far from this container's own day a granted date may sit.
     *
     * One day either side, because the hub reads no calendar of its own: the
     * day comes from the parent's browser, and a family in Auckland is a day
     * ahead of a container in UTC while a family in Honolulu is a day behind.
     * Wider than that and a mistyped year would sit in the config for ever —
     * a grant is expired by the *text* of its date, so one dated far ahead
     * never expires and quietly pays out again every day until someone finds
     * it.
     */
    internal const val GRANT_MAX_DAYS_AWAY = 1L

    /**
     * The same bound `LanServer`'s own `POST /grant` enforces. Two faces that
     * disagreed about it would mean a parent granting on the NAS what their
     * phone refuses, or the reverse.
     */
    internal val GRANT_MINUTES = 1..240

    /** [Profile.newId]'s shape, which is what every kid id in this config is. */
    private val KID_ID = Regex("[0-9a-f]{8}")

    private const val DAY_MS = 24L * 60 * 60 * 1000

    /**
     * Extra minutes for today, for one kid or (blank [kidId]) for everyone.
     *
     * Deliberately not a config patch. `grants` is not in [PATCHABLE] and must
     * not be: a patch replaces the array, so a browser holding a stale copy
     * would silently expire a co-parent's tap, and one holding a chosen copy
     * could mint a colliding merge key. Here the hub appends a single entry
     * and mints its own id, so the only thing a browser decides is who, how
     * many minutes, and which day.
     *
     * [date] is the browser's own local day and is checked against this
     * container's UTC day only for distance — never rewritten to it. The
     * container's day is arithmetic on [now] rather than a calendar lookup:
     * Unix time carries no leap seconds, so the division *is* the day, and it
     * is used for this bound and nothing else.
     *
     * The hub cannot deliver these minutes itself. It holds no credential on
     * any device, so unlike the phone there is no `POST /grant` it may fire:
     * it writes the tap into the config and nudges, and the minutes arrive by
     * the same path every rule does.
     */
    fun grant(
        store: HubStore,
        who: String,
        now: Long,
        kidId: String,
        minutes: Int,
        date: String
    ): Granted {
        // A kid id lands in the fingerprint between commas (ConfigJson's `;G:`
        // tail), so a stray delimiter there would let two different documents
        // hash alike and read as in sync for ever. Existence is deliberately
        // not checked: the browser only offers kids it just read, and the LAN
        // route accepts an unknown kid for the same reason — a grant may
        // precede the push that introduces the child.
        if (kidId.isNotEmpty() && !KID_ID.matches(kidId)) return Granted.BAD_KID
        if (minutes !in GRANT_MINUTES) return Granted.BAD_MINUTES
        val day = FamilyDay.dayNumber(date) ?: return Granted.BAD_DATE
        if (Math.abs(day - Math.floorDiv(now, DAY_MS)) > GRANT_MAX_DAYS_AWAY) return Granted.BAD_DATE

        store.edit(who, now) { current ->
            // Minted against what this hub is holding rather than blind. Four
            // CSPRNG bytes collide with a handful of live grants about never,
            // but a collision is not a failure — it is two taps merged into
            // one, silently, and the retry costs nothing.
            val taken = current.grants.map { it.id }.toSet()
            var id = Profile.newId()
            while (id in taken) id = Profile.newId()
            current.copy(
                grants = current.grants + Grant(
                    id = id,
                    kidId = kidId.ifEmpty { null },
                    date = date,
                    minutes = minutes,
                    at = now
                )
            )
        }
        return Granted.OK
    }

    // --- rulings on one video ---------------------------------------------

    /** What a ruling did, so the page can say why it did nothing. */
    enum class Ruled { OK, BAD_ID, BAD_KID }

    /**
     * A YouTube video id's characters, bounded. An id lands in the
     * fingerprint and is a merge key (`blk|<id>`, `for|<id>|<kid>`), so a
     * stray delimiter there is two documents hashing alike.
     */
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{1,64}")

    /**
     * The console's ruling on one video: the family buttons ([everyone]) or
     * one kid's chip ([kid]), with [on] the state the chip will show - so a
     * page a moment behind, or a double tap, asks for what the parent meant
     * instead of flipping what a co-parent has since put in force. Null flips,
     * for a console shell a browser cached before the chip sent it.
     *
     * Decided here, by `VideoRulings`, against the rulings as the lock holds
     * them - the phone's review queue calls the same functions (guard 87). It
     * used to be the page's own arithmetic over a copy of the maps, posted
     * back whole: it left a family block standing under a per-kid allow, so
     * the allow never took effect, and a copy a moment old lifted whatever a
     * co-parent had blocked since.
     *
     * A kid who is not in the family is refused rather than ruled for: a
     * ruling filed under a gone id would be dropped by the stamper's scrub
     * anyway, and the page should hear that nothing happened.
     */
    fun rule(
        store: HubStore,
        who: String,
        now: Long,
        videoId: String,
        allow: Boolean,
        everyone: Boolean,
        kid: String?,
        on: Boolean? = null
    ): Ruled {
        if (!VIDEO_ID.matches(videoId)) return Ruled.BAD_ID
        if (!everyone && kid.isNullOrEmpty()) return Ruled.BAD_KID
        var outcome = Ruled.OK
        store.edit(who, now) { current ->
            val kids = current.profiles.map { it.id }.toCollection(LinkedHashSet())
            val r = Rulings.of(current)
            val next = when {
                everyone -> if (allow) VideoRulings.allow(r, videoId, null, kids)
                    else VideoRulings.block(r, videoId, null, kids)
                kid == null || kid !in kids -> {
                    outcome = Ruled.BAD_KID
                    r
                }
                else -> VideoRulings.toggle(r, videoId, kid, allow, kids, on)
            }
            next.applyTo(current)
        }
        return outcome
    }

    /**
     * Give every kid the browser sent without an id a real one.
     *
     * A kid id is merge-key material — `kid|<id>`, and the key of every
     * per-kid overlay, device assignment, grant and verdict filed under that
     * child. The GUI minted them in the browser from the clock, as the low
     * eight hex of `Date.now()`: sequential, guessable, and identical for two
     * kids added in the same millisecond on two faces of the same household.
     * A collision there does not fail; it merges two children into one
     * profile with one set of rules. [Profile.newId] is four CSPRNG bytes,
     * which is what the phone has always used.
     *
     * An id that arrived is kept exactly as it is, whatever its shape: moving
     * one would orphan every stamp and overlay under it, so the clock-minted
     * ids families already have stay. Only a blank one, or a duplicate of an
     * id already used earlier in the same array, is replaced.
     */
    private fun mintKidIds(doc: JSONObject) {
        val arr = doc.optJSONArray("profiles") ?: return
        val seen = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val kid = arr.optJSONObject(i) ?: continue
            val given = kid.optString("id")
            val id = if (given.isNotBlank() && seen.add(given)) given else Profile.newId()
            seen += id
            kid.put("id", id)
        }
    }

    /**
     * Every NUMBER control's declared range, by the JSON path it writes.
     *
     * `SettingsControl.min`/`max` carry the words "the range the phone
     * enforces, mirrored by the hub". The phone does enforce them. The hub
     * did not: the console put them on the `<input>` as min/max attributes,
     * which stop a spinner and nothing else. A typed number, a paste, an
     * older build, a co-parent's tab, a script - anything that was not this
     * page being used the way it was drawn went onto the disk unchecked, and
     * from there to every device in the house.
     *
     * A session of 100000 minutes is not a session, a break of 0 is a break
     * that never ends, and a child aged 0 is a screening prompt with a
     * nonsense in it.
     */
    private val DECLARED_RANGES: List<Pair<String, IntRange>> =
        SettingsSurface.controls
            .filter { it.kind == ControlKind.NUMBER && it.min != null && it.max != null }
            .map { it.json to (it.min!!..it.max!!) }

    /**
     * Hold a patch to those ranges, at the family level and for every kid.
     *
     * **The patch, and never the stored document.** Applied to the merged
     * result instead, this rewrites numbers the edit never named - and
     * [HubStore.edit] stamps what it changes, so the rewritten value is pushed
     * to every device in the house as a rule the parent set, during an edit
     * about something else. It went out that way once.
     *
     * Clamped rather than refused: the rest of the patch is usually fine, the
     * console redraws from what was stored, and a parent who typed 500 then
     * sees 240 - which is the number that is actually in force. Refusing the
     * whole edit would lose the four fields beside it and say so in a banner.
     *
     * Only an actual number is touched. A missing field, a null and a string
     * are left exactly as they arrived, for ConfigJson's own lenient parse to
     * decide about: guessing here would turn "this build does not know that
     * field" into a value the family never chose.
     */
    private fun withDeclaredRanges(doc: JSONObject): JSONObject {
        fun clampIn(root: JSONObject?) {
            root ?: return
            DECLARED_RANGES.forEach { (path, range) ->
                val parts = path.split('.')
                val holder = if (parts.size == 1) root else root.optJSONObject(parts.first()) ?: return@forEach
                val leaf = parts.last()
                val n = (holder.opt(leaf) as? Number)?.toInt() ?: return@forEach
                if (n !in range) holder.put(leaf, n.coerceIn(range))
            }
        }
        clampIn(doc)
        val profiles = doc.optJSONArray("profiles") ?: return doc
        for (i in 0 until profiles.length()) clampIn(profiles.optJSONObject(i))
        return doc
    }

    /**
     * Strip anything a browser must not be able to set, whatever it sent.
     *
     * The API key always goes: the hub removes it on the way to disk anyway,
     * so a key set here would appear to work, ride out to every device in the
     * next push, then vanish — a credential travelling for no reason.
     * Everything [withoutCredentials] withheld (a kid's pin and web record,
     * `master`) comes back from what is stored, never from what was sent —
     * see the comment inside.
     */
    private fun scrubPatch(doc: JSONObject, current: Whitelist): JSONObject {
        doc.optJSONObject("ai")?.remove("apiKey")
        // Everything [withoutCredentials] withheld, taken from what is stored
        // and never from what was sent.
        //
        // The page edits a kid by copying the profile object it was given and
        // changing one field, and a patch is a replacement: the instant
        // `/api/state` stops sending `pin`, a rename sends a profile that has
        // none. Read as written that is a parent clearing their child's code,
        // and the stamper would push the removal to every device in the house
        // before anyone noticed the television had stopped asking.
        //
        // So a kid's code and their browser password are not patchable, by
        // construction rather than by a list: the code comes from the phone
        // and the password has a route of its own (/api/kid-password).
        // `master` is held the same way because it is a bearer credential for
        // the whole LAN API and nothing should ever set it through here.
        //
        // `deviceProfiles` is NOT held that way, though `/api/state` withholds
        // it for the same reason (it is keyed by device token). It does not
        // need to be: `doc` starts as the stored document, so a patch that
        // omits the key keeps it by construction. Overwriting it here as well
        // made the one case where a patch DOES name it - the `devices-kid`
        // control the manifest declares - answer {"saved":true} for a write it
        // had already thrown away.
        current.masterDeviceToken?.let { doc.put("master", it) } ?: doc.remove("master")
        val stored = current.profiles.associateBy { it.id }
        val profiles = doc.optJSONArray("profiles") ?: return doc
        for (i in 0 until profiles.length()) {
            val p = profiles.optJSONObject(i) ?: continue
            p.remove("hasWeb")
            val was = stored[p.optString("id")]
            was?.pin?.let { p.put("pin", it) } ?: p.remove("pin")
            was?.webPassword?.toJson()?.let { p.put("web", it) } ?: p.remove("web")
        }
        return doc
    }

    /**
     * What a paste did: how many lines were [understood], and whether it was
     * refused because every kid it was for has gone ([noSuchKid]).
     */
    data class Added(val understood: Int, val noSuchKid: Boolean = false)

    /**
     * Add whatever the parent pasted, for [kids]: the console's answer to
     * "Who is this for?", or null from a page cached before it asked, which
     * means everyone, as a paste always did.
     *
     * Through the door the phone's adder uses (guard 86): what the answer
     * becomes is SourceDoor's rule - every kid is everyone, a kid deleted
     * since is dropped - and the append keeps an entry the family already
     * has where it is, label and audience included. Decided inside the edit,
     * against the kids as the lock holds them, so a kid removed while the
     * form was open is seen. An answer naming only gone kids adds nothing,
     * not even the paste's blocked videos, and says so rather than widening
     * the channels to everyone.
     */
    fun addChannels(store: HubStore, who: String, now: Long, text: String, kids: Set<String>?): Added {
        val parsed = WhitelistParser.parse(text)
        if (parsed.sources.isEmpty() && parsed.blockedVideoIds.isEmpty()) return Added(0)

        var noSuchKid = false
        store.edit(who, now) { current ->
            val audience = SourceDoor.audience(kids, current.profiles.map { it.id })
            if (audience == null) {
                noSuchKid = true
                current
            } else current.copy(
                sources = SourceDoor.withAdded(current.sources, parsed.sources, audience),
                blockedVideoIds = current.blockedVideoIds + parsed.blockedVideoIds
            )
        }
        return if (noSuchKid) Added(0, noSuchKid = true)
        else Added(parsed.sources.size + parsed.blockedVideoIds.size)
    }

    fun removeChannel(store: HubStore, who: String, now: Long, id: String): Boolean {
        var found = false
        store.edit(who, now) { current ->
            found = current.sources.any { it.id == id }
            current.copy(sources = current.sources.filterNot { it.id == id })
        }
        return found
    }

    /**
     * Change one channel's per-channel settings.
     *
     * The three a parent actually reaches for on the phone: how fast this
     * channel spends screen time, the note the AI screens it against, and which
     * kids can see it at all.
     */
    fun editChannel(
        store: HubStore,
        who: String,
        now: Long,
        id: String,
        multiplier: Int?,
        note: String?,
        profileIds: Set<String>?
    ): Boolean {
        var found = false
        // A rate off core's list keeps the stored one; the route says why.
        val rate = multiplier?.takeUnless { rateRefused(it) }
        store.edit(who, now) { current ->
            found = current.sources.any { it.id == id }
            current.copy(
                sources = current.sources.map { e ->
                    if (e.id != id) e else e.copy(
                        timeMultiplierPercent = rate ?: e.timeMultiplierPercent,
                        aiNote = note ?: e.aiNote,
                        profileIds = profileIds ?: e.profileIds
                    )
                }
            )
        }
        return found
    }

    /**
     * A rate no face offers: [TIME_MULTIPLIERS] is the one list, and the
     * console's chips once sent a 2x that the phone has never had. Refused
     * rather than clamped, so the stored rate stays and the reply says
     * BAD_RATE instead of saving a number nobody chose.
     */
    fun rateRefused(multiplier: Int): Boolean = multiplier !in TIME_MULTIPLIERS

    fun unblock(store: HubStore, who: String, now: Long, videoId: String): Boolean {
        var found = false
        store.edit(who, now) { current ->
            // A set difference rather than a membership test: this is an
            // edit, and the one row rule (KidFilter, guard 46) is the only
            // reader that asks "is it blocked".
            val left = current.blockedVideoIds - videoId
            found = left.size != current.blockedVideoIds.size
            current.copy(blockedVideoIds = left)
        }
        return found
    }

    /**
     * What an assignment or a freeze did, so the page can say something true
     * when it did nothing.
     *
     * [BAD_UNTIL] is the freeze's only: an instant further out than
     * [PAUSE_MAX_AHEAD_MS]. It is its own value rather than folded into
     * [NO_SUCH_DEVICE] because the two send whoever is reading them to opposite
     * ends of the problem — one is a device that is not there, the other is a
     * device that is.
     */
    enum class Assigned { OK, NO_SUCH_DEVICE, NEVER_CALLED, BAD_UNTIL }

    /**
     * Dedicate a device to one kid, or hand it back to the picker with "".
     *
     * Filed under [HubTokens.Device.deviceId], the [io.yosemitekids.app.data.PairingToken]
     * the device announced on `X-Device-Id` — the key every device reads this
     * map by (`ConfigSync.kidHere`, `Stats`, `SettingsDevices`).
     * [HubTokens.Device.token] is an [EnrolmentToken] and the map does not
     * take one, so the mix-up a hub before 1.0.7 shipped ("this device is for
     * Emma", filed where nothing would ever look) is a compile error
     * (ROADMAP §10.3, guard 88). `withoutMisfiled` removes what that build
     * filed under the enrolment token: inert, but a `dev|` unit in the sync
     * blob for ever otherwise.
     *
     * A device that has never announced itself has no key to file under.
     * That is [Assigned.NEVER_CALLED] and the page says so: unavailable is
     * recoverable, silently wrong is not.
     */
    fun assignDevice(
        store: HubStore,
        tokens: HubTokens,
        who: String,
        now: Long,
        ref: String,
        kidId: String
    ): Assigned {
        val device = tokens.devices().singleOrNull { deviceRef(it.token) == ref }
            ?: return Assigned.NO_SUCH_DEVICE
        val id = device.deviceId ?: return Assigned.NEVER_CALLED
        store.edit(who, now) { current ->
            // What an older hub filed under the enrolment token comes off with
            // it; the only thing that may meet this map by that token.
            val cleared = current.deviceProfiles.withoutMisfiled(device.token) - id
            current.copy(
                deviceProfiles = if (kidId.isBlank()) cleared else cleared + (id to kidId)
            )
        }
        return Assigned.OK
    }

    /**
     * Turn watching off on one device, or back on with a null [until].
     *
     * Filed under [HubTokens.Device.deviceId] for exactly the reason
     * [assignDevice] is: every device resolves this map by the token it
     * announces on `X-Device-Id`, and a freeze filed under the enrolment token
     * would stop nothing. The map takes only a pairing token, so that no
     * longer compiles (guard 88).
     *
     * So this is not a config patch, and `devicePaused` is deliberately not in
     * [PATCHABLE]: a browser holds a *ref*, the resolution from ref to identity
     * lives here, and there is no route that lets a page choose the key.
     *
     * Bounded like every pause a browser can set — see
     * [PAUSE_MAX_AHEAD_MS]. The container reads no calendar, so "until
     * midnight" is computed in the parent's browser and arrives as an instant;
     * [PAUSE_UNTIL_RESUMED] is the one value past the horizon, because it is a
     * named state and not a mistyped number.
     */
    fun pauseDevice(
        store: HubStore,
        tokens: HubTokens,
        who: String,
        now: Long,
        ref: String,
        until: Long?
    ): Assigned {
        val device = tokens.devices().singleOrNull { deviceRef(it.token) == ref }
            ?: return Assigned.NO_SUCH_DEVICE
        val id = device.deviceId ?: return Assigned.NEVER_CALLED
        if (!pauseInBounds(until, now)) return Assigned.BAD_UNTIL
        store.edit(who, now) { current ->
            // As the assignment does: what an older hub filed under the
            // enrolment token comes off with it.
            val cleared = current.devicePaused.withoutMisfiled(device.token) - id
            current.copy(
                devicePaused = if (until == null) cleared else cleared + (id to until)
            )
        }
        return Assigned.OK
    }

    /**
     * Every pause a browser can set, bounded one way: off (null), the named
     * open-ended state, or an instant no further ahead than
     * [PAUSE_MAX_AHEAD_MS]. A non-positive instant is out of bounds, never a
     * resume: a page that meant "on" and sent garbage must not lift a pause.
     */
    private fun pauseInBounds(until: Long?, now: Long): Boolean =
        until == null || until == PAUSE_UNTIL_RESUMED || until in 1..(now + PAUSE_MAX_AHEAD_MS)

    /** What a kid's or the family's pause did, named like a device's. */
    enum class Paused { OK, NO_SUCH_KID, BAD_UNTIL }

    /**
     * Turn a kid's watching off, or everyone's when [kidId] is null, until
     * [until]: an instant (the parent's browser works out midnight, since this
     * container reads no calendar), [PAUSE_UNTIL_RESUMED], or null to turn it
     * back on.
     *
     * A route of its own rather than a patch of the limits, for the reason
     * [pauseDevice] is one: the open-ended pause is Long.MAX_VALUE, which a
     * browser cannot hold, so `POST /api/pause` takes it by name
     * (`open: true`) and only this edits the one field. Nothing else in the
     * limits travels, so a page a moment behind cannot put back a rule it
     * drew before another parent changed it.
     */
    fun pauseKid(store: HubStore, who: String, now: Long, kidId: String?, until: Long?): Paused {
        if (!pauseInBounds(until, now)) return Paused.BAD_UNTIL
        var found = kidId == null
        store.edit(who, now) { current ->
            if (kidId == null) {
                current.copy(limits = current.limits.copy(pausedUntilMillis = until))
            } else {
                found = current.profiles.any { it.id == kidId }
                current.copy(
                    profiles = current.profiles.map { p ->
                        if (p.id != kidId) p else p.copy(limits = p.limits.copy(pausedUntilMillis = until))
                    }
                )
            }
        }
        return if (found) Paused.OK else Paused.NO_SUCH_KID
    }

    /** What a mint did, so the page can say something true when it did nothing. */
    enum class Minted { OK, BAD_KID, TOO_MANY_CODES }

    /** The code a parent reads onto the tablet, and why there is not one. */
    data class Mint(val why: Minted, val code: String? = null)

    /**
     * Mint a claim code for one child, for a browser to redeem on the kid
     * origin.
     *
     * The kid **must exist**, which is the one place this differs from
     * [grant]: a grant may legitimately precede the push that introduces a
     * child, but a credential bound to a profile nobody has ever heard of is a
     * browser that would play under `limitsFor(null)` — the family default —
     * for as long as it lives. Failing closed here costs a parent one re-tap
     * after the kid syncs; failing open hands a child the loosest rules in the
     * house.
     *
     * The config is read, never written. Claimed browsers live in
     * `browsers.json` and deliberately not in the family document: they are
     * local to this box, they are not curation, and putting them in the config
     * would push a bearer credential to every television in the house.
     */
    fun mintClaim(store: HubStore, browsers: HubBrowsers, kidId: String, now: Long): Mint {
        val config = runCatching { store.load() }.getOrNull() ?: return Mint(Minted.BAD_KID)
        if (config.profile(kidId) == null) return Mint(Minted.BAD_KID)
        val code = browsers.mint(kidId, now) ?: return Mint(Minted.TOO_MANY_CODES)
        return Mint(Minted.OK, code)
    }

    /** Revoke by the short reference the page was given, never by a raw token. */
    fun revokeDevice(tokens: HubTokens, ref: String): Boolean {
        val match = tokens.devices().filter { deviceRef(it.token) == ref }
        // Exactly one, or nothing. Two devices sharing a prefix is astronomically
        // unlikely and revoking the wrong one is not recoverable from here.
        if (match.size != 1) return false
        return tokens.revoke(match.single().token)
    }



    /**
     * The newest build among the devices that have called this hub, when it
     * is newer than this hub's own, or null. The one state in which a save on
     * the console can cost the family a setting: HubStore.edit writes the
     * document back through this build's model, and so do a restore, the AI
     * key and the master heartbeat. The phone judges the same skew from its
     * side through the same BuildSkew, so the two faces cannot disagree about
     * whether the hub is behind, or word it differently.
     *
     * It is the last build each device announced, so a device that was wiped
     * and never removed keeps naming the one it had. The banner names that
     * device, and removing it here clears it.
     */
    internal fun behindJson(hubVersion: String, devices: List<HubTokens.Device>): Any {
        val newest = devices
            .filter { BuildSkew.older(hubVersion, it.build) }
            .maxWithOrNull { a, b -> BuildSkew.compare(a.build, b.build) ?: 0 }
            ?: return JSONObject.NULL
        val build = newest.build ?: return JSONObject.NULL
        return JSONObject()
            .put("peer", newest.name)
            .put("peerVersion", build)
            .put("say", BuildSkew.hubBehind("This hub", hubVersion, newest.name, build))
            .put("update", BuildSkew.UPDATE_HUB)
    }

    internal fun pageIdOf(page: Page): String = when (page) {
        Page.KIDS -> "kids"
        Page.CHANNELS -> "channels"
        Page.SCREENING -> "screening"
        Page.PLAYBACK -> "playback"
        Page.LISTING -> "listing"
        Page.DEVICES -> "devices"
        Page.BACKUP -> "backup"
    }
}
