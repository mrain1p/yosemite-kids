package io.yosemitekids.app.data

/**
 * Every settings group, every control inside it, which page it sits on, and
 * which faces it belongs to.
 *
 * The hub's GUI mirrors the phone's Settings. Two UIs meant to mirror each
 * other drift the moment one gains a feature, silently: nothing about a Compose
 * screen tells you a browser page across the repo was supposed to grow the same
 * control, and the drift is found by a parent who cannot do on the NAS the
 * thing they just did on their phone.
 *
 * So this is not documentation. `scripts/check.ps1` and `scripts/check.sh` read
 * it and fail the build in both directions. Editing this file is therefore the
 * moment the "does this belong on the hub?" decision gets made, rather than
 * something that can be skipped.
 *
 * **Keyed on [SettingsSection.fields], not on composables.** The first version
 * listed `...Section(` functions, which misses two whole categories: the
 * Playback page has no section composable at all — it is inline cards — and the
 * "Kid's shelves" card on Channels is inline too. A guard that counts
 * composables cannot see either, so an entire page was invisible to it. Every
 * field `Settings.buildCurrentConfig` writes must appear here, which is a
 * property no amount of inlining can hide from.
 *
 * **And keyed on [SettingsControl], not only on groups.** A group is too coarse
 * to be a promise: `hubReady = true` is permanent, so a new toggle inside a
 * group the hub already renders slipped through unnoticed. That was not
 * hypothetical — it had happened twice and both were live. `screen-time-rules`
 * claimed the hub while the hub rendered four of a kid's seven rules, no
 * `minVideoMinutes` and no pause; `blocked-times` claimed the hub with no
 * windows editor at all. Guard 26 now reads the control list from both ends:
 * every leaf of [Whitelist], [Limits] and [AiConfig] is claimed by exactly one
 * control or listed in [NOT_A_CONTROL], and every control that says it is on
 * the hub is either rendered generically from this manifest or built by hand
 * with a `data-control` attribute the guard can find.
 *
 * **The manifest owns the parent-facing words.** Both faces read [label] and
 * [sub] from here, which is what makes the phone-side half of the guard real
 * rather than a rubber stamp: a control that is not declared has no label to
 * render. It also removes a class of drift nobody was watching — the two faces
 * describing the same switch differently, which they did: the phone's "Time per
 * session" was the hub's "Minutes a session", and the hub offered page sizes
 * (12/24/48) and quality steps the app has never had.
 *
 * It lives in :core because both consumers must read the same list; in :app it
 * would be invisible to the hub, and in :hub invisible to the app.
 */
enum class Page(val title: String) {
    KIDS("Kids"),
    CHANNELS("Channels & playlists"),
    SCREENING("Content screening"),
    PLAYBACK("Playback"),
    // Retitled rather than reordered: it opens on the pinned hero and the
    // rows because they are the per-kid controls a parent came for, and the
    // old title named only the four family rules under them. Both faces
    // spell a page's name from here alone; seven spellings were how this one
    // went stale.
    LISTING("Home screen & lists"),
    DEVICES("Devices & sync"),
    BACKUP("App, hub & backup")
}

enum class Where {
    /** Phone (or TV) only. Usually because it touches Android itself. */
    PHONE,

    /** Hub only. Administration of the box, with no phone equivalent. */
    HUB,

    /** Both faces. The default expectation for anything that is family policy. */
    BOTH
}

/**
 * How a control is drawn. Everything but [CUSTOM] the hub renders from this
 * manifest alone, which is the whole point: a new toggle on an existing page
 * is one declaration here and *nothing* in `index.html`.
 *
 * [CUSTOM] is for a control no generic renderer could do justice to — the
 * channel list with its per-kid chips, the device rows, the windows editor.
 * Those stay hand-written and carry `data-control="<id>"` so the guard can
 * still tell built from promised.
 */
enum class ControlKind { TOGGLE, NUMBER, TEXT, TEXTAREA, CHIPS, CUSTOM }

/** One choice of a [ControlKind.CHIPS] control. `null` is a real value: Off, Auto, All. */
data class ControlOption(val value: Any?, val label: String)

data class SettingsControl(
    /** Stable id. Both faces address the control by exactly this string. */
    val id: String,
    /** The words the parent reads, on both faces. */
    val label: String,
    /** The line under the label. Blank for a control that needs none. */
    val sub: String = "",
    val kind: ControlKind,
    /**
     * The Kotlin property path this control sets — `"sponsorSkip"`,
     * `"limits.minVideoMinutes"`, `"ai.model"`. Empty for a control that
     * writes no config at all. This is what guard 26(a) matches against the
     * declared properties of [Whitelist], [Limits] and [AiConfig], and what
     * `SettingsSurfaceTest` resolves by reflection — so a field renamed in
     * one place and not the other fails rather than drifting.
     */
    val writes: String = "",
    /**
     * The JSON leaf path a browser patches, when [ConfigJson] spells it
     * differently from the property (`autoplayNext` is `autoplay` on the
     * wire). Defaults to [writes] because they are usually the same word.
     */
    val json: String = writes,
    /** For [ControlKind.CHIPS]: the choices, in the order the phone offers them. */
    val options: List<ControlOption> = emptyList(),
    /**
     * For [ControlKind.CHIPS] with no null option: the value an absent key
     * reads as. [ConfigJson] omits a default from the wire, so the browser
     * read null there and lit no chip while the phone lit "Newest first".
     * SettingsSurfaceTest holds it to what the parse actually gives.
     */
    val unset: Any? = null,
    /** For [ControlKind.NUMBER]: the range the phone enforces, mirrored by the hub. */
    val min: Int? = null,
    val max: Int? = null,
    /** "min" — shown after a number, on both faces. */
    val unit: String = "",
    val where: Where = Where.BOTH,
    /**
     * Why this control is on one face only. Guard 26(d) requires it whenever
     * [where] is not [Where.BOTH]: "specific to each" is a decision, and a
     * decision with no recorded reason is re-litigated every round.
     */
    val why: String = "",
    /**
     * Which KID faces obey this control — any of [SettingsSurface.FACE_PHONE],
     * [SettingsSurface.FACE_TV] and [SettingsSurface.FACE_WEB], usually all
     * three as [SettingsSurface.KID_FACES] — or [SettingsSurface.PARENT_ONLY]
     * for the few no child's screen reads. [where] says who can *set* it; this
     * says who *honours* it.
     *
     * **Required, with no default.** It used to default to "parent-side", and
     * guard 69 read only the controls that said otherwise, so the browser
     * could ignore a switch with nothing noticing: "More like what you watch"
     * and "Autoplay the next video" were obeyed by the phone and the
     * television and ignored by the browser, and Skip sponsors, both quality
     * ceilings, the listening rate and every screen-time rule were never
     * classified at all. A control that does not say now does not compile.
     *
     * Guard 69 reads it: a control the browser honours is read on the hub's
     * kid path, directly or through [honouredVia]; one some kid face ignores,
     * and every PARENT_ONLY one, says why in [honourWhy]; and a PARENT_ONLY
     * control the hub's kid path reads fails, because a child's browser obeys
     * it. The gate prints what the browser does not honour, with the reasons.
     */
    val honouredBy: List<String>,
    /**
     * Why. Required when [honouredBy] names some kid faces but not all, and
     * for every PARENT_ONLY control (what it changes instead of a child's
     * screen). Lead with a clause that stands on its own and end the first
     * string literal there: the gate prints that literal beside the control's
     * id. Carry on with `+` for the rest.
     */
    val honourWhy: String = "",
    /**
     * The shared rules the browser obeys this control through, as
     * "Object.function" — "ScreenTime.decide", "KidFilter.of" — when the
     * hub's kid path does not read the field itself but calls a :core or
     * :crawl function that does, the same one the phone calls. Guard 69 holds
     * each to being declared in :core or :crawl and called on the hub's kid
     * path, spelled with its object when it is an object's or a companion's
     * (a bare `of(` is half the codebase). Empty when the hub reads the field
     * directly; meaningless without FACE_WEB in [honouredBy].
     */
    val honouredVia: List<String> = emptyList()
)

data class SettingsSection(
    /** Stable id. The hub's page registry uses exactly this string. */
    val id: String,
    val title: String,
    val page: Page,
    /**
     * The `...Section(` composable in :app, or "" when the phone renders these
     * controls inline with no composable of their own — which is most of the
     * Playback page.
     */
    val composable: String,
    /**
     * The `Whitelist` fields this group writes, exactly as
     * `Settings.buildCurrentConfig` names them. Empty for a group that writes
     * none: a screen-time grant is device-local session state and never enters
     * config.json at all.
     */
    val fields: List<String>,
    val where: Where,
    /**
     * False for a [Where.BOTH] group not yet built on the hub. The guard skips
     * it and the check prints what is outstanding, so the remaining work is
     * visible rather than quietly absent.
     */
    val hubReady: Boolean,
    /** Why it is placed this way. The part a future session cannot re-derive. */
    val why: String,
    /** Every control inside this group. See [SettingsControl]. */
    val controls: List<SettingsControl> = emptyList()
)

object SettingsSurface {

    /** The kid faces a setting can be honoured by. See [SettingsControl.honouredBy]. */
    const val FACE_PHONE = "phone"
    const val FACE_TV = "tv"
    const val FACE_WEB = "web"
    val KID_FACES: List<String> = listOf(FACE_PHONE, FACE_TV, FACE_WEB)

    /**
     * The honouredBy of a control no child's screen reads: it changes what a
     * parent sees or how a device reaches a service. Spelled out rather than
     * written emptyList(), because the spelling is the decision (guard 69
     * refuses the bare empty list), and kept short on purpose:
     * SettingsSurfaceTest pins exactly which controls carry it. Declared above
     * [sections] because an object's properties initialise in order, and the
     * list below reads it.
     */
    val PARENT_ONLY: List<String> = emptyList()

    /**
     * A channel reserved for a kid who is gone ([KidRefs.reserved]), in the
     * words both faces draw it with: the phone's tab, its row and its source
     * page, and the console's channel row. The hub sends them in `/api/state`
     * with the reserved ids, so the console never spells them, nor decides
     * which channels they belong to.
     */
    const val RESERVED_TAB = "Reserved"
    const val RESERVED_ROW = "Reserved — pick who gets it"
    const val RESERVED_THESE = "Reserved for a kid who is gone — pick who gets these"
    const val RESERVED_THIS = "Reserved for a kid who is gone — pick who gets it"

    /**
     * What both parent faces say while a kid cannot watch for want of the
     * family's home zone (ScreenTime's NEEDS_HOME_ZONE, asked through
     * Whitelist.needsHomeZoneFor): the console's banner and day bar, and the
     * phone's Kids page. [kidNames] are the kids it stops, in the family's
     * order; none is a family whose rules are still the house's own, which
     * the phone can hold before a kid is added. Parent words, not a child's:
     * a child reads KidWords' refusal.
     */
    fun homeZoneNeeded(kidNames: List<String>): String {
        val who = when (kidNames.size) {
            0 -> "Your kids"
            1 -> kidNames[0]
            else -> kidNames.dropLast(1).joinToString(", ") + " and " + kidNames.last()
        }
        return "$who can't watch in a browser until you set your home time zone. " +
            "The hub needs it to know when your day starts."
    }

    /**
     * One channel's listed videos as both channel pages say them: the
     * phone's source page and the console's channel row (`GET
     * /api/channel-screening`), from KidFilter.tally. Hidden is said three
     * ways because each asks something different of a parent: waiting for a
     * verdict clears itself as screening reaches it, held back by the AI is
     * theirs to review, and blocked is their own rule.
     */
    fun screeningLine(shown: Int, waiting: Int, held: Int, blocked: Int): String {
        val total = shown + waiting + held + blocked
        if (total == 0) return "Nothing listed from this channel yet."
        if (total == shown) {
            return if (total == 1) "The 1 listed video has cleared screening."
            else "All $total listed videos have cleared screening."
        }
        val hidden = listOfNotNull(
            "$waiting waiting for a verdict".takeIf { waiting > 0 },
            "$held held back by the AI".takeIf { held > 0 },
            "$blocked blocked by you".takeIf { blocked > 0 }
        )
        return "$shown of $total listed videos can be shown · " + hidden.joinToString(" · ") +
            if (waiting > 0) ". Waiting ones appear as a phone or television screens them." else "."
    }

    /** What removing a kid does to their channels, said in both faces' removal confirmations. */
    const val KID_REMOVAL_NOTE =
        "Channels only they could see stay hidden, under Reserved, until you pick who gets them."

    /**
     * What allowing some kids a video the family blocked does, said by the
     * phone's "Allow for which kids?" dialog and beside the console's chips
     * (sent in `/api/state`): `VideoRulings.allow` turns the block into one
     * per kid left out, and the document cannot name a kid not yet added.
     */
    const val RULING_SPLIT_NOTE =
        "Allow it for only some kids and it stays blocked for each of the others, " +
            "but not for a kid you add later. Screening still checks it for them."

    val sections: List<SettingsSection> = listOf(

        // --- Kids ---------------------------------------------------------
        SettingsSection("kids", "Kids", Page.KIDS, "KidsSection", listOf("profiles"),
            Where.BOTH, true,
            "Who the kids are: name, age, avatar, colour, profile lock. Pure config.",
            controls = listOf(
                SettingsControl(
                    "kids-list", "Kids",
                    sub = "Name, age, avatar and the profile lock.",
                    kind = ControlKind.CUSTOM, writes = "profiles",
                    // The profile lock included: the browser's door asks for a
                    // parent's code or the kid's own password, which is at
                    // least what a PIN on the picker asks.
                    honouredBy = KID_FACES
                ),
                // One field of the profile, so it rides the `profiles` leaf the
                // control above claims; declared on its own because both faces
                // draw it as its own card, and the words have to match. Neither
                // face ever holds the password: the phone derives the record
                // itself and the hub derives it on POST /api/kid-password.
                SettingsControl(
                    "kid-web-password", "Password for the kid app",
                    sub = "Lets this kid sign in to the browser app from \"Who's watching?\" " +
                        "without a grown-up's QR. At least four characters; it is theirs, " +
                        "not yours, and opens nothing but their own shelves.",
                    kind = ControlKind.CUSTOM,
                    // The picker on a phone or a television takes it in place
                    // of a PIN (ProfilePicker); the browser's /kid/claim takes
                    // it at the door.
                    honouredBy = KID_FACES,
                    honouredVia = listOf("KidPassword.verify")
                )
            )),
        SettingsSection("screen-time-rules", "Screen time", Page.KIDS, "RulesSection",
            listOf("limits", "profiles"), Where.BOTH, true,
            "Family policy, not device state. Per kid and for everyone.",
            controls = listOf(
                // The recurring rules. Per kid through Profile.limits and, for
                // a family with no kids added yet, through Whitelist.limits —
                // Whitelist.limitsFor picks between them, and neither face
                // gets to have its own opinion about which.
                //
                // The day's total comes first because it is the rule a parent
                // arrives with ("ninety minutes a day"), and until these two
                // existed the only way to say it was to find a pair of the
                // rules below that multiplies to it. Both kinds may be set and
                // Budget.dayMs takes the tighter — declared here so the hub's
                // number fields carry the same name and the same bounds, which
                // is the whole reason this manifest exists.
                //
                // Every clock rule here is obeyed on all three faces through
                // one engine (ScreenTime, ROADMAP 10.2): SessionGuard and
                // HubPolicy both call ScreenTime.decide over a sitting each
                // holds for itself. The minimum length is a row rule instead.
                SettingsControl(
                    "rules-weekday-minutes", "Daily limit on weekdays",
                    kind = ControlKind.NUMBER, writes = "limits.weekdayMinutes",
                    json = "limits.weekdayMinutes", min = 5, max = 720, unit = "min",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("ScreenTime.decide")
                ),
                SettingsControl(
                    "rules-weekend-minutes", "Daily limit at weekends",
                    kind = ControlKind.NUMBER, writes = "limits.weekendMinutes",
                    json = "limits.weekendMinutes", min = 5, max = 720, unit = "min",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("ScreenTime.decide")
                ),
                SettingsControl(
                    "rules-session", "Time per session",
                    kind = ControlKind.NUMBER, writes = "limits.sessionMinutes",
                    json = "limits.session", min = 5, max = 240, unit = "min",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("ScreenTime.decide")
                ),
                SettingsControl(
                    "rules-weekday-sessions", "Number of sessions on weekdays",
                    kind = ControlKind.NUMBER, writes = "limits.weekdaySessions",
                    min = 1, max = 12,
                    honouredBy = KID_FACES,
                    honouredVia = listOf("ScreenTime.decide")
                ),
                SettingsControl(
                    "rules-weekend-sessions", "Number of sessions on weekends",
                    kind = ControlKind.NUMBER, writes = "limits.weekendSessions",
                    min = 1, max = 12,
                    honouredBy = KID_FACES,
                    honouredVia = listOf("ScreenTime.decide")
                ),
                SettingsControl(
                    "rules-break", "Break between sessions",
                    kind = ControlKind.NUMBER, writes = "limits.breakMinutes",
                    min = 15, max = 240, unit = "min",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("ScreenTime.decide")
                ),
                SettingsControl(
                    "rules-min-video", "Hide videos shorter than",
                    kind = ControlKind.NUMBER, writes = "limits.minVideoMinutes",
                    min = 1, max = 60, unit = "min",
                    // A row rule, not a clock rule: every face hides a short
                    // video through the one row filter, the hub's shelves and
                    // its play answer included.
                    honouredBy = KID_FACES,
                    honouredVia = listOf("KidFilter.of")
                ),
                SettingsControl(
                    "rules-break-pass", "Skip the next break",
                    sub = "Waives one break, once.",
                    kind = ControlKind.CUSTOM, writes = "limits.breakPassUntilMillis",
                    json = "limits.breakPassUntil", where = Where.PHONE,
                    why = "A pass over the break happening now, taken on the device in " +
                        "the room in the minute it matters. The hub could write the same " +
                        "field, but it cannot call a device — it edits and nudges — so a " +
                        "pass set on the NAS would reach a sleeping television after the " +
                        "break it was meant to skip.",
                    honouredBy = KID_FACES,
                    honourWhy = "Honoured on every face, once per screen. " +
                        "Each device, and each browser the hub counts, may waive one break " +
                        "with it. A hub restart forgets which breaks a browser skipped — the " +
                        "lenient direction, bounded by the pass's own midnight.",
                    honouredVia = listOf("ScreenTime.decide")
                ),
                SettingsControl(
                    "rules-pause", "Turn off all watching",
                    sub = SettingsLines.PAUSE_IDLE,
                    kind = ControlKind.CUSTOM, writes = "limits.pausedUntilMillis",
                    json = "limits.pausedUntil",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("ScreenTime.decide")
                )
            )),
        SettingsSection("blocked-times", "Blocked times", Page.KIDS, "BlockedTimesSection",
            listOf("limits", "profiles"), Where.BOTH, true,
            "Merge-carried like the rest of limits.",
            controls = listOf(
                SettingsControl(
                    "blocked-times-windows", "Blocked times",
                    sub = "Bedtime, school hours — a stretch of the clock when watching is off.",
                    kind = ControlKind.CUSTOM, writes = "limits.windows",
                    honouredBy = KID_FACES,
                    honourWhy = "Honoured on every face. " +
                        "A skipped occurrence and a grant's minutes waive a window on all " +
                        "three; a window marked Allow listening lets sound-only playback " +
                        "through on a phone and blocks a television and a browser outright, " +
                        "because neither can play with the picture off (ScreenTime.decide " +
                        "with listening false, guard 84).",
                    honouredVia = listOf("ScreenTime.decide")
                )
            )),
        SettingsSection("grant-time", "Grant extra time", Page.KIDS, "GrantTimeSection",
            emptyList(), Where.BOTH, true,
            "Merged config since 1.0.5: each tap is a `grant|<id>` unit, which is " +
                "what lets a television that slept through it find the minutes " +
                "when it wakes. The faces differ in delivery, not in effect — the " +
                "phone also calls POST /grant on whatever is awake, and the hub, " +
                "holding no credential on any device, writes the tap and nudges.",
            controls = listOf(
                SettingsControl(
                    "grant-time-minutes", "Bonus watch time",
                    // Not "for one kid": a household with no profiles grants
                    // to everyone, which is the same control on both faces.
                    sub = "Extra minutes for today, on top of the usual limit.",
                    kind = ControlKind.CUSTOM, writes = "grants",
                    // The hub reads today's grants itself (grantsFor) and hands
                    // them to the engine as its bonus and its window pass.
                    honouredBy = KID_FACES
                )
            )),
        SettingsSection("home-zone", "Home time zone", Page.KIDS, "", listOf("homeZone"),
            Where.BOTH, true,
            "One clock for the family: the day every budget counts in and the clock " +
                "every blocked time reads, on the phones, the televisions and the hub's " +
                "browsers. The hub may not guess it (guard 27), so a parent names it: the " +
                "phone names its own the first time a save finds a rule that needs one, " +
                "and the console proposes the browser's with a banner while a kid is " +
                "waiting on it. Its own group because it is the family's, where the " +
                "screen-time groups are drawn per kid.",
            controls = listOf(
                SettingsControl(
                    "home-zone", "Home time zone",
                    sub = "Bedtimes and daily limits follow this clock on every screen.",
                    kind = ControlKind.CUSTOM, writes = "homeZone",
                    // The hub reads it on the kid path (HubPolicy's clock), a
                    // device through its mirror's zone (SessionGuard, 10.2).
                    honouredBy = KID_FACES
                )
            )),

        // --- Channels & playlists -----------------------------------------
        SettingsSection("channels", "Channels & playlists", Page.CHANNELS, "ChannelsSection",
            listOf("sources"), Where.BOTH, true,
            "The curation itself. Includes each channel's time multiplier, its " +
                "screening note, and which kids can see it.",
            controls = listOf(
                SettingsControl(
                    "channels-list", "Channels & playlists",
                    sub = "What the kids can watch, how fast it spends screen time, " +
                        "and which kids see it.",
                    kind = ControlKind.CUSTOM, writes = "sources", json = "entries",
                    honouredBy = KID_FACES
                )
            )),
        // The page opens on the two per-kid controls, then the four family
        // rules under their own title: one section per kind, so neither face
        // has to say which of the six are set per kid.
        SettingsSection("home-screen", "The home screen", Page.LISTING, "",
            listOf("pins", "homeRows"),
            Where.BOTH, true,
            "What each kid's home leads with, set per kid on both faces: the " +
                "pinned hero first, because it is the biggest thing on that " +
                "home, then which shelves follow and in what order. Inline on " +
                "the phone with no composable of its own.",
            controls = listOf(
                // The one control on this page that is per kid rather than
                // per family, and the only one either face writes through a
                // shared function instead of a value: every add, move and
                // remove goes through Pins.withRow, which mints the ranks.
                SettingsControl(
                    "listing-pins", "Pinned on the home screen",
                    sub = "Up to three channels or playlists, big, at the top of this kid’s home.",
                    kind = ControlKind.CUSTOM, writes = "pins", json = "home",
                    honouredBy = KID_FACES
                ),
                // The home's rows: which shelves, in what order, on or off,
                // per kid. Like the hero, every edit on either face goes
                // through one function in :core (HomeRows.withOrder), which
                // mints the ranks and turns "the default, everything on" back
                // into no rows at all.
                SettingsControl(
                    "listing-rows", "Rows on the home screen",
                    sub = "Which shelves this kid’s home shows, and in what order. Reset puts the default back.",
                    kind = ControlKind.CUSTOM, writes = "homeRows", json = "home",
                    honouredBy = KID_FACES
                )
            )),
        SettingsSection("kid-shelves", "How lists look", Page.LISTING, "",
            listOf("showVideoAge", "pageSize", "channelLayout", "channelOrder"),
            Where.BOTH, true,
            "How every list of videos is laid out, for the whole family. The " +
                "kid's own defaults: they can re-sort a channel with its chips, " +
                "and that choice sticks for them only. Inline on the phone with " +
                "no composable of its own, which is exactly why this manifest is " +
                "keyed on fields.",
            controls = listOf(
                SettingsControl(
                    "listing-video-age", "Show when a video came out",
                    sub = "“3 days ago” beside the channel name",
                    kind = ControlKind.TOGGLE, writes = "showVideoAge",
                    // Every face since 1.9.0: the index keeps publishedAt (roadmap 2M) and
                    // the hub composes the same metaLine the phone draws.
                    honouredBy = KID_FACES
                ),
                SettingsControl(
                    "listing-page-size", "Videos before “Show more”",
                    kind = ControlKind.CHIPS, writes = "pageSize",
                    options = PAGE_SIZES.map { ControlOption(it, it?.toString() ?: "All") },
                    honouredBy = KID_FACES
                ),
                SettingsControl(
                    "listing-channel-layout", "Channel page layout",
                    kind = ControlKind.CHIPS, writes = "channelLayout",
                    // Every face since 1.9.0: the index keeps the view count, so the hub's
                    // filterVideos puts "Popular first" in the order the television does.
                    honouredBy = KID_FACES,
                    // The two the phone offers. CHANNEL_LAYOUTS carries a third
                    // the settings screen has never shown; a face that offered
                    // it would be offering something the other cannot.
                    options = listOf(
                        ControlOption(CHANNEL_LAYOUT_NEWEST, "Newest first"),
                        ControlOption(CHANNEL_LAYOUT_POPULAR, "Popular first")
                    ),
                    unset = CHANNEL_LAYOUT_NEWEST
                ),
                SettingsControl(
                    "listing-channel-order", "Channel row order",
                    kind = ControlKind.CHIPS, writes = "channelOrder",
                    honouredBy = KID_FACES,
                    // Honoured where the order exists: the browser keeps no
                    // per-channel open counts, so "Most watched" falls back to
                    // A to Z there (HubKidHome.channels). "Latest video" reads
                    // the index's dates (since 1.9.0) and is honoured.
                    // That is the same honesty KidSurface records for the
                    // Channels chips, one setting along.
                    // Every value in CHANNEL_ORDERS, in its order. The kid's
                    // chip row offers one more ("Just added"), which is
                    // device-local by nature and so cannot be a family
                    // default — see CHANNEL_ORDER_ADDED.
                    options = listOf(
                        ControlOption(CHANNEL_ORDER_WATCHED, "Most watched"),
                        ControlOption(CHANNEL_ORDER_ALPHA, "A to Z"),
                        ControlOption(CHANNEL_ORDER_ALPHA_DESC, "Z to A"),
                        ControlOption(CHANNEL_ORDER_RANDOM, "Random"),
                        ControlOption(CHANNEL_ORDER_LATEST, "Latest video")
                    ),
                    unset = CHANNEL_ORDER_WATCHED
                )
            )),
        SettingsSection("directory", "Suggested channels", Page.CHANNELS, "DirectorySection",
            listOf("sources"), Where.PHONE, false,
            "Two reasons, and the one recorded here until 1.0.7 — that :hub has " +
                "no HTTP client — stopped being true when the crawl moved into " +
                ":crawl, which the hub depends on and which api-exposes OkHttp. " +
                "What actually holds: guard 7 lets the hub reach YouTube's hosts " +
                "and the devices' /sync-now and nothing else, so browsing a " +
                "directory means widening the allow-list on the box most likely " +
                "to face the internet one day. And the directory it browses is " +
                "upstream's (BuildConfig.DIRECTORY_URL), while this fork removed " +
                "its own publishing surface — so the question to ask the owner " +
                "first is whether to keep the group at all, not where to put it."),

        // --- Content screening --------------------------------------------
        SettingsSection("ai-connection", "AI connection", Page.SCREENING, "AiConnectionSection",
            listOf("ai"), Where.BOTH, true,
            "Provider, base URL, model and the key. Both faces store the key " +
                "outside config.json — the phone in its Keystore-backed " +
                "SecretStore, the hub in HubSecrets — and neither ever renders " +
                "it back; the most either shows is the last four characters.",
            controls = listOf(
                SettingsControl(
                    "ai-base-url", "API base URL",
                    sub = "Any OpenAI-compatible endpoint.",
                    kind = ControlKind.TEXT, writes = "ai.baseUrl",
                    honouredBy = PARENT_ONLY,
                    honourWhy = "Where the screener sends titles. " +
                        "A child meets screening only through the verdicts it mints, which " +
                        "ai-enabled declares; a change here re-screens through ai.rulesVersion, " +
                        "not through a kid face reading this field."
                ),
                SettingsControl(
                    "ai-model", "Model",
                    kind = ControlKind.TEXT, writes = "ai.model",
                    honouredBy = PARENT_ONLY,
                    honourWhy = "Which model the screener asks. " +
                        "A child meets screening only through the verdicts it mints, which " +
                        "ai-enabled declares; a change here re-screens through ai.rulesVersion, " +
                        "not through a kid face reading this field."
                ),
                // The only field in this manifest that is a credential, and the
                // only one neither face may render back: both store it outside
                // config.json (SecretStore on the phone, HubSecrets on the NAS)
                // and both show at most its last four characters. CUSTOM for
                // that reason alone — a generic TEXT control would put the
                // value into a page and into a patch.
                SettingsControl(
                    "ai-api-key", "API key",
                    sub = "Leave empty for a local server.",
                    kind = ControlKind.CUSTOM, writes = "ai.apiKey",
                    honouredBy = PARENT_ONLY,
                    honourWhy = "The screener's credential. " +
                        "Kept outside config.json on both faces, and no kid face ever reads it."
                )
            )),
        SettingsSection("ai-screening", "AI screening", Page.SCREENING, "AiScreeningSection",
            listOf("ai", "profiles"), Where.BOTH, true,
            "The rules text and the switch. Policy, carried by the merge.",
            controls = listOf(
                // Applied where a verdict is minted, on a device (DeepCheck,
                // AiScreener); every face obeys the verdicts through
                // Screening.isVisible inside the one row filter, and a change
                // bumps ai.rulesVersion, which hides what the old rules cleared
                // until a device re-screens. Late and closed in the browser,
                // never early and open.
                SettingsControl(
                    "ai-enabled", "Screen new videos with AI",
                    sub = "Titles and channel names only — never watch history",
                    kind = ControlKind.TOGGLE, writes = "ai.enabled",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("KidFilter.of")
                ),
                SettingsControl(
                    "ai-rules", "What to allow, in your words",
                    sub = "Rough notes are fine — the AI understands shorthand. " +
                        "One rule per line.",
                    kind = ControlKind.TEXTAREA, writes = "ai.rules",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("KidFilter.of")
                ),
                SettingsControl(
                    "ai-child-age", "Child age",
                    sub = "What the AI screens against when there are no kid profiles.",
                    kind = ControlKind.NUMBER, writes = "ai.childAge", min = 2, max = 16,
                    honouredBy = KID_FACES,
                    honouredVia = listOf("KidFilter.of")
                ),
                // A toggle rather than the pair of radio buttons upstream drew:
                // it is one question with two answers, the hub's generic
                // renderer already draws a TOGGLE, and a CHIPS pair would put
                // the same sentence on the page twice.
                SettingsControl(
                    "ai-review-incomplete", "Hold videos the check couldn't finish",
                    sub = "When the description or English subtitles are missing, or the " +
                        "check fails or times out: wait for your OK instead of playing.",
                    kind = ControlKind.TOGGLE, writes = "ai.reviewIncompleteChecks",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("KidFilter.of")
                ),
                // A phone volunteering, not a family policy: a pref on the
                // phone that turned it on (CatalogueSweep), never a field of
                // config.json, so it writes nothing.
                SettingsControl(
                    "ai-hub-catalogue", "Also screen the hub's catalogue",
                    sub = "This phone sends up to 30 titles every 15 minutes to your AI until every " +
                        "video the hub's browser page can show has a verdict. It spends your API balance.",
                    kind = ControlKind.TOGGLE, where = Where.PHONE,
                    why = "A phone volunteers its own key, battery and network after its sweep, and the " +
                        "console has no phone to run it on. The hub mints no verdict of its own (guard 7); " +
                        "its console shows how many videos wait and which phone last asked instead.",
                    honouredBy = PARENT_ONLY,
                    honourWhy = "Which phone spends calls screening the hub's catalogue. " +
                        "A child meets screening only through the verdicts it mints, which ai-enabled " +
                        "declares; this decides only who pays to mint them for the browser."
                )
            )),
        SettingsSection("ai-review", "Waiting for your OK", Page.SCREENING, "AiReviewSection",
            listOf("blockedFor", "allowedFor", "aiAllowedVideoIds"),
            Where.BOTH, true,
            "The rulings are config and the queue now reaches both faces. The " +
                "reason recorded here until this shipped — that the queue is " +
                "ScreeningStore's verdicts plus the video cache, neither of " +
                "which the hub holds — was half wrong and is worth correcting " +
                "rather than deleting. The hub holds verdicts now: it answers " +
                "GET|POST /verdicts, and a phone pushes its own to every peer " +
                "on every sweep. And the video cache was never needed: an entry " +
                "carries the title, channel, thumbnail and the AI's reason, " +
                "which is the whole card. The \"still screening\" counts differ " +
                "by what each face holds: a device's is measured against its " +
                "cached feed, and the hub's is its own catalogue's - the indexed " +
                "videos the browser cannot show for want of a verdict " +
                "(HubCatalogue), in the words the phone's AI page uses " +
                "(CatalogueWords).",
            controls = listOf(
                SettingsControl(
                    "review-allowed", "Allowed anyway",
                    sub = "Videos the AI blocked and a parent let through.",
                    kind = ControlKind.CUSTOM, writes = "aiAllowedVideoIds", json = "aiAllowed",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("KidFilter.of")
                ),
                SettingsControl(
                    "review-blocked-for", "Blocked for one kid",
                    sub = "A ruling that applies to one child, not the family.",
                    kind = ControlKind.CUSTOM, writes = "blockedFor",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("KidFilter.of")
                ),
                SettingsControl(
                    "review-allowed-for", "Allowed for one kid",
                    sub = "Fine for the older one, not the younger.",
                    kind = ControlKind.CUSTOM, writes = "allowedFor",
                    honouredBy = KID_FACES,
                    honouredVia = listOf("KidFilter.of")
                )
            )),
        SettingsSection("blocked-videos", "Blocked videos", Page.SCREENING, "",
            listOf("blockedVideoIds"), Where.BOTH, true,
            "Beside the review queue on both faces, because a parent who " +
                "blocks a video does it from the queue or a player and looks " +
                "for it here: the phone has always drawn it on Content " +
                "screening, and the console drew it on Channels until the " +
                "manifest said where it lives. Its own group, because it is a " +
                "parent's rule rather than the AI's.",
            controls = listOf(
                SettingsControl(
                    "channels-blocked", "Blocked videos",
                    sub = "Individual videos hidden even inside an allowed channel.",
                    kind = ControlKind.CUSTOM, writes = "blockedVideoIds", json = "blocked",
                    // Blocks, overrides and screening reach every row a child
                    // is shown through one filter (KidFilter), which the hub
                    // builds for its shelves and its play answer alike.
                    honouredBy = KID_FACES,
                    honouredVia = listOf("KidFilter.of")
                )
            )),
        SettingsSection("ai-discovery", "Discover with AI", Page.SCREENING, "AiDiscoverySection",
            listOf("sources"), Where.PHONE, false,
            "The reason recorded here until 1.0.7 — that verification needs " +
                "NewPipeExtractor and :hub does not depend on it — has been " +
                "false since the crawl moved to :crawl: the hub extracts from " +
                "YouTube all day, and AiScreener sits on its classpath too. The " +
                "real blocker is the other half. Asking a model for candidates " +
                "means the hub calling whatever host a parent typed into " +
                "ai.baseUrl, and guard 7 holds it to YouTube and the devices' " +
                "/sync-now in four negative-tested clauses. That is the one " +
                "genuine widening in the whole parity list, and holding a key " +
                "since 1.0.7 makes it more tempting, not less: it stays a " +
                "decision of its own with its own record (PLAN-hub-parity §8)."),

        // --- Devices --------------------------------------------------------
        SettingsSection("devices", "Devices", Page.DEVICES, "PhoneDevicesSection",
            listOf("deviceProfiles", "devicePaused", "masterDeviceToken"), Where.BOTH, true,
            "Both faces list devices, but they are not the same page: the phone " +
                "lists what it paired, the hub lists everything enrolled with it " +
                "and approves or revokes. Dedicating a device to one kid is " +
                "config, so it belongs on both.",
            controls = listOf(
                SettingsControl(
                    "devices-kid", "This device is for",
                    sub = "One kid, or anyone — which decides whether the picker shows.",
                    kind = ControlKind.CUSTOM, writes = "deviceProfiles",
                    honouredBy = listOf(FACE_PHONE, FACE_TV),
                    honourWhy = "A browser is one kid's from the door. " +
                        "The QR a parent mints, or the kid's own password, binds it to that " +
                        "child (HubBrowsers); it holds no pairing token to dedicate and draws " +
                        "no picker to hide."
                ),
                SettingsControl(
                    "devices-pause", "Turn off watching here",
                    sub = "This screen only, until midnight or until a grown-up says so.",
                    kind = ControlKind.CUSTOM, writes = "devicePaused",
                    // A pause on a kid follows the child; this one stays with the
                    // screen, whoever sits at it, and changes nobody's rules.
                    honouredBy = listOf(FACE_PHONE, FACE_TV),
                    honourWhy = "Keyed by a pairing token, and a browser has none. " +
                        "It is a page on the hub, not a paired device, so the hub resolves " +
                        "rules with no device named (guard 80 holds :app to the other side " +
                        "of that), and the console says so rather than offering a switch " +
                        "that would do nothing. To stop a browser, pause the kid or pause " +
                        "everyone."
                )
            )),
        SettingsSection("stats", "Stats", Page.DEVICES, "StatsSection",
            emptyList(), Where.BOTH, false,
            "What a kid actually watched on one device, reached from its row on " +
                "the Devices page. Reads rather than writes, and the last " +
                "Where.BOTH group the hub does not have. Two stale reasons have " +
                "stood here: that the hub never initiates (it nudges and it " +
                "crawls), and that the ledger of PLAN-hub-parity steps 5-7 was " +
                "about to arrive. What it is waiting for now is a device→hub " +
                "PUSH of the numbers, and nothing owns that. The numbers live " +
                "in each device's prefs and only ever leave over GET /stats, " +
                "which the hub cannot call: guard 7 lets it reach YouTube and " +
                "the devices' /sync-now, and polling a device would need it " +
                "to hold a credential there — the shape that guard exists to " +
                "refuse. So the direction is settled (ROADMAP §4: push, not " +
                "poll) and the work is not scheduled; the owner tabled the " +
                "budget round that would have carried it. Worth having — an " +
                "always-on box is the natural place to collect them."),
        SettingsSection("search-index", "Search index", Page.DEVICES, "SearchIndexSection",
            emptyList(), Where.BOTH, true,
            "Progress of the crawl that makes search work, and which peer is " +
                "running it. The hub is the natural builder, always on, on the " +
                "NAS, so its Devices page shows what it has crawled and whether " +
                "a device is pulling; the phone shows the same and takes over " +
                "when the hub is off for a day (MasterElection). Read-only on " +
                "both faces: the master is elected, not chosen."),
        SettingsSection("downloads", "Downloads", Page.DEVICES, "DownloadsSection",
            emptyList(), Where.PHONE, false,
            "The platform download manager and this device's storage."),
        SettingsSection("local-videos", "Local videos", Page.DEVICES, "LocalVideosSection",
            emptyList(), Where.PHONE, false,
            "Files a parent sideloaded onto this device."),
        SettingsSection("hub-join", "Hub", Page.BACKUP, "HubSection",
            emptyList(), Where.PHONE, false,
            "How a phone joins a hub, and introduces its TVs. Its card is on " +
                "App, hub & backup, and again behind the hub's row on Devices. " +
                "Meaningless on the hub itself."),

        // --- Playback -------------------------------------------------------
        SettingsSection("playback", "Playback", Page.PLAYBACK, "",
            listOf("sponsorSkip", "autoplayNext", "suggestSimilar"), Where.BOTH, true,
            "Skip sponsors, autoplay the next video, suggest similar. All " +
                "config, all inline on the phone with no composable.",
            controls = listOf(
                SettingsControl(
                    "playback-sponsor-skip", "Skip sponsors & intros",
                    sub = "Using SponsorBlock community markers",
                    kind = ControlKind.TOGGLE, writes = "sponsorSkip",
                    honouredBy = listOf(FACE_PHONE, FACE_TV),
                    honourWhy = "The markers come from SponsorBlock, a host the hub may not reach. " +
                        "Guard 7 holds the hub to YouTube's hosts and the devices' /sync-now, and " +
                        "the kid page loads nothing from the internet (connect-src 'self'), so " +
                        "neither half of the browser can ask. Widening either is a decision of " +
                        "its own, not a switch."
                ),
                SettingsControl(
                    "playback-autoplay", "Autoplay the next video",
                    sub = "Behind a short countdown",
                    kind = ControlKind.TOGGLE, writes = "autoplayNext", json = "autoplay",
                    // When a video ends the hub answers what is next
                    // (HubKidHome.nextAfter): Up next's head, else, with this
                    // on, the channel's next unwatched video by
                    // KidHome.channelAfter - the phone player's own rule -
                    // behind the same six-second card. Never a suggestion.
                    honouredBy = KID_FACES
                ),
                SettingsControl(
                    "playback-suggest", "More like what you watch",
                    sub = "A home row of older videos",
                    kind = ControlKind.TOGGLE, writes = "suggestSimilar", json = "suggest",
                    // Off is an empty row on every face: the phone's
                    // suggestionsRow, and HubKidHome.home's `suggested`.
                    honouredBy = KID_FACES
                )
            )),
        SettingsSection("quality", "Video quality", Page.PLAYBACK, "",
            listOf("qualityTv", "qualityPhone"), Where.BOTH, true,
            "Set per form factor, so a parent on either face is choosing for " +
                "the TVs and the phones separately.",
            controls = listOf(
                SettingsControl(
                    "quality-tv", "On TVs",
                    kind = ControlKind.CHIPS, writes = "qualityTv",
                    options = PLAYBACK_QUALITIES.map { ControlOption(it, qualityLabel(it)) },
                    honouredBy = listOf(FACE_TV),
                    honourWhy = "A television's ceiling. " +
                        "Phones and tablets take quality-phone, and so does the browser: it is " +
                        "drawn for a tablet, and nothing on the hub can tell a television's " +
                        "browser from one (HubKidServer.dash)."
                ),
                SettingsControl(
                    "quality-phone", "On phones & tablets",
                    kind = ControlKind.CHIPS, writes = "qualityPhone",
                    options = PLAYBACK_QUALITIES.map { ControlOption(it, qualityLabel(it)) },
                    // The browser's HD manifest is capped by it (HubDash.mpd),
                    // a filter over renditions already resolved.
                    honouredBy = listOf(FACE_PHONE, FACE_WEB),
                    honourWhy = "Televisions take their own ceiling, quality-tv."
                )
            )),
        SettingsSection("listening", "Listening", Page.PLAYBACK, "",
            listOf("listenPercent"), Where.BOTH, true,
            "Whether playback continues with the screen off. It only affects " +
                "phones, but it is family config rather than device state, so " +
                "the hub can set it and phones honour it.",
            controls = listOf(
                SettingsControl(
                    "listening-rate", "Keep playing when the phone locks",
                    sub = "Phones only. The rate is how fast those minutes count.",
                    kind = ControlKind.CHIPS, writes = "listenPercent", json = "listen",
                    // Off is null, and FREE is 0 — two different things that a
                    // hand-written hub card had collapsed into one "Off".
                    options = listOf(
                        ControlOption(null, "Off"),
                        ControlOption(100, "1x"),
                        ControlOption(75, "0.75x"),
                        ControlOption(50, "0.5x"),
                        ControlOption(25, "0.25x"),
                        ControlOption(0, "FREE")
                    ),
                    honouredBy = listOf(FACE_PHONE),
                    honourWhy = "Sound with the screen off is a phone's to do. " +
                        "A television cannot play with its panel off, and a browser has no " +
                        "sound-only mode and no way to tell the hub its screen is locked, so the " +
                        "rate has nothing to price there."
                )
            )),

        // --- Backup & app ---------------------------------------------------
        SettingsSection("export", "Import, export & backup", Page.BACKUP, "ExportSection",
            emptyList(), Where.BOTH, true,
            "Reads config rather than writing it. Both faces write the same " +
                "envelope (BackupFile) and read each other's, which is the " +
                "point: the day a backup is wanted is the day the box that " +
                "made it is gone. The hub adds the five-slot version ring a " +
                "file picker cannot give you, and on either face a restore is " +
                "a stamped edit rather than a byte copy. Every kid's lists and " +
                "history ride both files on the wire the devices trade " +
                "(watchState), which either face merges; the hub's alone adds " +
                "the browser's searches, and only the phone's carries verdicts."),
        SettingsSection("app-update", "App", Page.BACKUP, "UpdateSection",
            emptyList(), Where.PHONE, false,
            "The app self-updates from a release APK; the hub updates by " +
                "rebuilding its image. Same word, different page."),
        SettingsSection("hub-health", "This hub", Page.BACKUP, "",
            emptyList(), Where.HUB, true,
            "Uptime, data directory, enrolled device count, and which settings " +
                "are still only on the phone. No phone equivalent and none wanted.")
    )

    /**
     * Config leaves that no control sets, and why.
     *
     * Guard 26(a) requires every property of [Whitelist], [Limits] and
     * [AiConfig] to be claimed by exactly one control or named here. A field
     * with nothing to set it is either an omission (the common case, and the
     * one this catches) or a deliberate exception — and an exception with no
     * reason beside it is indistinguishable from the omission.
     */
    val NOT_A_CONTROL: Map<String, String> = mapOf(
        "limits" to "a container; each of its leaves is claimed on its own below",
        "ai" to "a container; each of its leaves is claimed on its own below",
        "sync" to "the merge's own bookkeeping. Only ConfigStamp writes it, and a " +
            "control that could would break causality for the whole household",
        "masterDeviceToken" to "elected between peers by MasterElection, never chosen " +
            "by a parent. Both faces show who holds it and neither offers to set it",
        "limits.budgetScope" to "enforced everywhere it is set — the device folds peers' " +
            "minutes into today's budget, and the hub refuses a kid who is out of them — " +
            "but not yet a switch a parent can reach. Turning it on has to confirm with " +
            "the number (\"Leo has used 47 minutes today, 32 on the Living Room TV; " +
            "sharing leaves him 43\") and confirm the home zone in the same breath, or the first " +
            "thing a family learns about it is a television stopping early. Carried, " +
            "stamped and merged a release ahead of that dialog, the way pins shipped " +
            "ahead of their editor. docs/ROADMAP.md item J",
        "ai.rulesVersion" to "bumped by SettingsForm.toConfig when the rules, the age, " +
            "the model or the endpoint change, so every device re-screens. A parent " +
            "setting it by hand would silently un-screen a catalogue"
    )

    /** [Where.BOTH] groups still to be built on the hub. */
    fun outstandingOnHub(): List<SettingsSection> =
        sections.filter { it.where == Where.BOTH && !it.hubReady }


    /** Groups the hub serves, in the phone's own page order. */
    fun forHub(): List<SettingsSection> =
        sections.filter { it.where != Where.PHONE && it.hubReady }


    /** Every control, in page order. */
    val controls: List<SettingsControl> = sections.flatMap { it.controls }

    private val byId: Map<String, SettingsControl> = controls.associateBy { it.id }

    /**
     * The words for one control. Throws on an unknown id rather than
     * rendering a blank label: a typo would otherwise be a control with no
     * name, which reads as a layout bug and is found by a parent. Guard 26(c)
     * checks the ids the phone asks for against this list, so the throw is a
     * backstop for a build that skipped the gate, not the first line of
     * defence.
     */
    fun control(id: String): SettingsControl =
        byId[id] ?: error("no settings control called \"$id\" — see SettingsSurface")

    /**
     * One group, by id. Throws on an unknown id, as [control] does: both
     * faces title their cards from here, and a typo should fail in front of
     * the author, not show a parent an untitled card.
     */
    fun section(id: String) = sections.firstOrNull { it.id == id }
        ?: error("no settings group called \"$id\" — see SettingsSurface")

    /** The controls of one group, or nothing if the group has none declared. */
    fun controlsFor(groupId: String): List<SettingsControl> =
        sections.firstOrNull { it.id == groupId }?.controls.orEmpty()

    /**
     * What the hub is expected to render: every control that is not
     * phone-only, in a group the hub is ready for. This is exactly the list
     * `/api/state` ships, so the browser cannot be offered a control the
     * guard is not checking, nor left without one it is.
     */
    fun hubControls(): List<SettingsControl> =
        forHub().flatMap { section -> section.controls.filter { it.where != Where.PHONE } }
}
