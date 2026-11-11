package io.yosemitekids.app.data

/**
 * Minting the sync blob for a config about to be written.
 *
 * The other half of [ConfigMerge]: `describe` says what changed for a human,
 * this says what changed for the merge. Pure — the clock arrives as a
 * parameter — so every awkward case is a JVM unit test.
 */
object ConfigStamp {

    /** Edits from one device inside this window fold into one log line. */
    const val LOG_COALESCE_MS = 5 * 60 * 1000L

    /** Past this far ahead of the wall clock, a peer's clock is wrong, not fast. */
    const val CLOCK_SKEW_MAX_MS = 7L * 24 * 60 * 60 * 1000

    // --- Unit keys ------------------------------------------------------
    // The key space *is* the design: two parents can edit two units without
    // colliding, and cannot edit one without it being noticed.

    fun src(id: String) = "src|$id"
    fun kid(id: String) = "kid|$id"
    fun kidPin(id: String) = "kid.pin|$id"
    /** The kid's browser password — a credential, so a unit of its own like the PIN. */
    fun kidWeb(id: String) = "kid.web|$id"
    fun kidRules(id: String) = "kid.rules|$id"
    fun kidWindows(id: String) = "kid.windows|$id"
    fun kidPause(id: String) = "kid.pause|$id"
    fun kidBrk(id: String) = "kid.brk|$id"
    fun blk(id: String) = "blk|$id"
    fun allow(id: String) = "allow|$id"
    /** A merge-unit name; ConfigMerge builds the same from raw JSON keys, so it takes the plain token. */
    fun dev(token: String) = "dev|$token"

    /**
     * One screen frozen. Split from [dev] exactly as [kidPause] is from [kid]:
     * a parent reassigning the lounge television to another child and a parent
     * turning it off for the evening are two edits, and on one unit the later
     * stamp would silently discard the other.
     */
    fun devPause(token: String) = "dev.pause|$token"
    /** One "Add time" tap. Its own unit so two phones' taps on one day both land. */
    fun grant(id: String) = "grant|$id"

    /**
     * One card of the pinned hero, keyed by the kid and the source it names;
     * the rank rides inside as a value. `home.pin`, not `pin`: `kid.pin|<id>`
     * is a child's login code and sits one character away in the same
     * fail-absent list, and a namespace that reads as its sibling's is one
     * somebody will one day treat as it.
     */
    fun pin(kidId: String?, sourceId: String) = "home.pin|${kidId ?: PIN_FAMILY}|$sourceId"
    fun pin(p: Pin) = pin(p.kidId, p.sourceId)

    /** One row of a kid's home screen — the pinned hero's shape, one unit per shelf per home. */
    fun row(kidId: String?, id: String) = "home.row|${kidId ?: PIN_FAMILY}|$id"
    fun row(r: HomeRow) = row(r.kidId, r.id)

    /**
     * The kid segment of a family card — [Pin.kidId] null, the row a
     * household with no profiles sees. Never a valid profile id, so it cannot
     * collide with a kid, and `ConfigJson.pinsFromJson` refuses it as a
     * literal kid so one card cannot spell its key two ways.
     */
    const val PIN_FAMILY = "*"

    /**
     * Per-kid overlays. The shape must match ConfigMerge.mergeOverlay, which
     * builds "$ns|$videoId|$kidId" from overlayKeys — a different spelling
     * here would mint stamps the merge never looks at, which is worse than
     * minting none because it looks fixed.
     */
    fun forKid(videoId: String, kidId: String) = "for|$videoId|$kidId"
    fun aforKid(videoId: String, kidId: String) = "afor|$videoId|$kidId"

    const val LIM_RULES = "lim.rules"
    const val LIM_WINDOWS = "lim.windows"
    const val LIM_PAUSE = "lim.pause"
    const val LIM_BRK = "lim.brk"
    const val AI = "ai"
    const val SETTINGS = "settings"
    const val MASTER = "master"

    /** The namespace of a unit key — what [SyncMeta.floor] is keyed by. */
    fun namespace(key: String): String = key.substringBefore('|')

    /** [config] as it should be written, plus whether a peer's clock looks wrong. */
    data class Result(val config: Whitelist, val clockLooksWrong: Boolean)

    /**
     * What a settings edit becomes on disk. A genuine three-way diff, and
     * every part of that is load-bearing:
     *
     * - [previous] is the document **on disk right now**, read under the same
     *   lock as the write that follows. A co-parent's channel can land via
     *   `POST /config` from a LAN worker thread while a parent has Settings
     *   open. That channel is in [previous] and not in [base], and reading it
     *   as "the editor deleted it" would mint a durable, propagating tombstone
     *   at the form's next autosave — deleting a channel nobody touched.
     * - [base] is what the editor opened with. Only a difference between
     *   [base] and [next] is an edit by this parent.
     * - [next] is the form as it stands.
     *
     * [now] is the caller's wall clock, passed in rather than read here, so
     * the merge proper can stay provably clock-free.
     *
     * [today] is the family's calendar day as the caller sees it —
     * [FamilyDay.of] in [FamilyDay.zoneOf] the document's `homeZone`, the day
     * a phone dates a grant by — and the one place a grant expires: every
     * grant dated before it is tombstoned in this save. Never the device's
     * own day where the family named a zone: a phone east of home would
     * tombstone the grant it had just dated. Null means "do not judge" — the
     * hub passes null, because a container's clock is UTC and the family's is
     * not, and a day that ends hours early on the NAS would take a kid's
     * minutes away at teatime.
     */
    fun stamped(
        previous: Whitelist,
        base: Whitelist,
        next: Whitelist,
        now: Long,
        who: String,
        by: String,
        today: String? = null,
        refresh: Set<String> = emptySet()
    ): Result {
        val prevSync = previous.sync
        // Monotonic: a device whose clock came back wrong after a power cut
        // must still win its own edit, rather than losing every unit it
        // touches until somebody notices the date.
        val mint = maxOf(now, prevSync.docAt + 1)
        val clockOff = prevSync.docAt > now + CLOCK_SKEW_MAX_MS

        val at = LinkedHashMap(prevSync.at)
        val gone = LinkedHashMap(prevSync.gone)
        val changes = ArrayList<ConfigMerge.Change>()

        fun touch(key: String) { at[key] = mint }
        fun remove(key: String) {
            // Which of the two stamps survives depends on which way the unit
            // fails, and getting that backwards is silent in both directions.
            //
            // Fails ABSENT (a channel, a kid): the stamp goes. Keeping both
            // would let the unit satisfy its own causality check on the next
            // merge and come straight back.
            //
            // Fails CLOSED (a block): the stamp stays. Here it is lifting the
            // block that has to be proved, and the proof is precisely that
            // this side was holding the block when it removed it. Dropping
            // the stamp produced a document the merge could not tell apart
            // from a stale copy that had never seen the block — so it
            // refused it, correctly, and no unblock ever reached a
            // television. ConfigMergeTest.aDeliberateUnblockWorks asserts
            // the right shape but builds the document by hand, which is why
            // nothing caught that the stamper never produced it.
            if (!ConfigMerge.failsClosed(namespace(key))) at.remove(key)
            gone[key] = mint
        }
        fun readd(key: String) {
            // Deliberately the opposite of SavedListStore.add, which clears its
            // removal marker. Clearing the tombstone destroys the evidence that
            // this add came *after* the delete, so a deliberately re-added
            // channel would vanish again on the next sweep, forever — and the
            // collision banner's own "Add it back" would not work.
            at[key] = mint
        }

        // --- A kid who is gone ------------------------------------------
        // Whatever removed a kid in this write - this parent's form, a console
        // patch that sent the kid list without them, a restore, a stale id an
        // older console left - their references are resolved here, in the
        // same write, by the one rule (KidRefs, guard 85): a channel only they
        // could see becomes the sentinel, never empty, which means everyone.
        // The kids this write ends with are the editor's plus any that arrived
        // under the open form, exactly the list the kids loop below builds.
        //
        // Resolved before the diff, so this save's own conversion is a stamped
        // edit and travels. And again on the result, so a unit carried from
        // disk that names the removed kid is resolved too, unstamped, as the
        // merge resolves it. The pinned cards and home rows below are this
        // rule's other half: tombstoned in the same write as their kid.
        val nextKidIds = next.profiles.map { it.id }.toSet()
        val keptKids = nextKidIds +
            (previous.profiles.map { it.id } - base.profiles.map { it.id }.toSet() - nextKidIds)
        val edited = next.withKidRefsTo(keptKids)

        // --- Channels ---------------------------------------------------
        val prevSrc = previous.sources.associateBy { it.id }
        val baseSrc = base.sources.associateBy { it.id }
        val nextSrc = edited.sources.associateBy { it.id }
        val formSrc = next.sources.associateBy { it.id }
        val sources = ArrayList<WhitelistEntry>()
        nextSrc.forEach { (id, e) ->
            // section3's rule one level down. What this parent changed comes
            // from the form; what they left alone comes from the disk, which
            // may hold a co-parent's edit that landed under the open form.
            // Writing the form's stale copy kept the co-parent's stamp over a
            // value they never wrote, and the next merge settled the tie by
            // string order - the coin flip the settings scalars below record.
            // Who sees the channel is kept apart from the rest of it, because
            // a parent fixing a note has not re-decided which kids see it.
            // With no copy on disk (an unreadable file reads as empty, or a
            // removal landed underneath) the form's is all there is, and
            // nothing it holds may be lost. The stamp still follows b against
            // e alone: carrying a co-parent's value is not this parent's edit.
            //
            // "Left alone" is read off the form as the parent left it (n),
            // before the scrub above. Read off e, deleting a kid made every
            // channel naming them look edited, and the form's stale list minus
            // that kid went out under a fresh stamp over a co-parent's
            // narrower one: the kid the co-parent took off the channel got it
            // back. The carried value is scrubbed at the end like any other.
            val b = baseSrc[id]
            val p = prevSrc[id]
            val n = formSrc[id] ?: e
            sources += when {
                b == null || p == null -> e
                b == n -> p
                b.profileIds == n.profileIds -> e.copy(profileIds = p.profileIds)
                else -> e
            }
            when {
                id !in baseSrc -> {
                    readd(src(id))
                    changes += line("src.add", "added ${label(e)}", who, by, mint)
                }
                baseSrc[id] != e -> {
                    touch(src(id))
                    changes += line("src.edit", "changed ${label(e)}", who, by, mint)
                }
            }
        }
        (baseSrc.keys - nextSrc.keys).forEach { id ->
            remove(src(id))
            changes += line("src.remove", "removed ${label(baseSrc.getValue(id))}", who, by, mint)
        }
        // In previous but never in base: it arrived under the open form. Carry
        // it, do not stamp it, and above all do not tombstone it.
        (prevSrc.keys - baseSrc.keys - nextSrc.keys).forEach { sources += prevSrc.getValue(it) }

        // --- Kids -------------------------------------------------------
        val prevKid = previous.profiles.associateBy { it.id }
        val baseKid = base.profiles.associateBy { it.id }
        val nextKid = edited.profiles.associateBy { it.id }
        val profiles = ArrayList<Profile>()
        nextKid.forEach { (id, p) ->
            profiles += p
            val b = baseKid[id]
            if (b == null) {
                readd(kid(id))
                // And every unit that rides inside the profile object.
                // Removing a kid tombstones all six below; re-adding only
                // the kid left the other five tombstoned and unstamped, so
                // the merge stripped them straight back out of a kid who
                // had just been restored. The PIN is the one that matters:
                // the kid returns without it and the picker lets a sibling
                // into their profile. On a genuinely new kid there is no
                // tombstone, so readd is exactly touch.
                readd(kidPin(id))
                readd(kidWeb(id))
                readd(kidRules(id))
                readd(kidWindows(id))
                readd(kidPause(id))
                readd(kidBrk(id))
                changes += line("kid.add", "added ${p.name}", who, by, mint)
            } else {
                if (b.name != p.name || b.age != p.age || b.avatar != p.avatar ||
                    b.colorArgb != p.colorArgb || b.lookAt != p.lookAt
                ) touch(kid(id))
                // Its own unit because it is a credential riding inside an
                // object: without this, fixing a kid's name on a stale copy
                // silently removes the code a co-parent set an hour ago, and
                // the picker then lets a sibling into that kid's profile.
                if (b.pin != p.pin) touch(kidPin(id))
                // The same argument for the browser password: set on the hub
                // an hour ago, it must survive a phone that still holds the
                // kid without it correcting the kid's age.
                if (b.webPassword != p.webPassword) touch(kidWeb(id))
                if (!sameRules(b.limits, p.limits)) touch(kidRules(id))
                if (b.limits.windows != p.limits.windows) touch(kidWindows(id))
                if (b.limits.pausedUntilMillis != p.limits.pausedUntilMillis) touch(kidPause(id))
                if (b.limits.breakPassUntilMillis != p.limits.breakPassUntilMillis) touch(kidBrk(id))
                // A pause says itself, and "changed Leo's settings" is kept
                // for whatever else moved. Coded by the kid's pause unit, not
                // by the kind: the coalescer folds same-device lines with one
                // code, and pausing Emma then Leo from the root's two cards
                // must leave two lines, not Leo's alone.
                val pauseMoved = b.limits.pausedUntilMillis != p.limits.pausedUntilMillis
                if (pauseMoved) {
                    changes += line(
                        kidPause(id), SettingsLines.pauseLogLine(p.name, p.limits.pausedUntilMillis, now),
                        who, by, mint
                    )
                }
                val restOf = if (pauseMoved) b.copy(limits = b.limits.copy(pausedUntilMillis = p.limits.pausedUntilMillis)) else b
                if (restOf != p) changes += line("kid.edit", "changed ${p.name}'s settings", who, by, mint)
            }
        }
        (baseKid.keys - nextKid.keys).forEach { id ->
            listOf(kid(id), kidPin(id), kidWeb(id), kidRules(id), kidWindows(id), kidPause(id), kidBrk(id))
                .forEach { remove(it) }
            changes += line("kid.remove", "removed ${baseKid.getValue(id).name}", who, by, mint)
        }
        (prevKid.keys - baseKid.keys - nextKid.keys).forEach { profiles += prevKid.getValue(it) }

        // --- Extra minutes ----------------------------------------------
        // Keyed by id like a channel, one unit per tap: two parents adding
        // time on the same day are two units and both survive the merge,
        // where one per-kid "bonus today" value would keep the later stamp
        // and drop the other without a word. A tap only ever adds — nothing
        // in the app removes a grant — so a removal here is expiry below or a
        // programmatic edit, and neither is a parent's act worth a log line.
        val prevGrant = previous.grants.associateBy { it.id }
        val baseGrant = base.grants.associateBy { it.id }
        val nextGrant = edited.grants.associateBy { it.id }
        val grants = ArrayList<Grant>()
        nextGrant.forEach { (id, g) ->
            grants += g
            if (id !in baseGrant) {
                readd(grant(id))
                changes += line(
                    "grant", "gave ${Grants.whose(g, edited.profiles)} ${g.minutes} extra minutes",
                    who, by, mint
                )
            }
        }
        (baseGrant.keys - nextGrant.keys).forEach { remove(grant(it)) }
        (prevGrant.keys - baseGrant.keys - nextGrant.keys).forEach { grants += prevGrant.getValue(it) }
        // Expiry lives here because the merge reads no clock. A day that has
        // passed is tombstoned, never merely dropped: absence never deletes,
        // so a peer still listing the grant would put it straight back and
        // the two would trade it forever — the tombstone-TTL failure the sync
        // skill warns about, arriving by another door.
        if (today != null) {
            grants.removeAll { g ->
                Grants.expired(g.date, today).also { if (it) remove(grant(g.id)) }
            }
        }

        // --- The pinned hero --------------------------------------------
        // One unit per card, keyed by (kid, source) the way a grant is keyed
        // by its id, and the rank is a value inside the unit: a reorder
        // touches exactly the cards that moved, and two parents pinning
        // different things are two units that both land. Two parents moving
        // the SAME card are one unit, and the later stamp wins — per card,
        // silently. That is the trade: one whole-list value would be just as
        // silent and would lose one parent's whole row.
        fun sourceName(id: String): String =
            (sources + base.sources + previous.sources).firstOrNull { it.id == id }?.let { label(it) } ?: id
        fun forWhom(kidId: String?): String = kidId?.let { id ->
            " for " + ((profiles + base.profiles + previous.profiles).firstOrNull { it.id == id }?.name ?: "a kid")
        }.orEmpty()
        val prevPin = previous.pins.associateBy { pin(it) }
        val basePin = base.pins.associateBy { pin(it) }
        val nextPin = edited.pins.associateBy { pin(it) }
        val pins = ArrayList<Pin>()
        nextPin.forEach { (key, p) ->
            pins += p
            val b = basePin[key]
            when {
                b == null -> {
                    readd(key)
                    changes += line("home.pin.add", "pinned ${sourceName(p.sourceId)}${forWhom(p.kidId)}", who, by, mint)
                }
                b.rank != p.rank -> {
                    touch(key)
                    changes += line("home.pin.move", "moved ${sourceName(p.sourceId)}${forWhom(p.kidId)}", who, by, mint)
                }
            }
        }
        (basePin.keys - nextPin.keys).forEach { key ->
            remove(key)
            val p = basePin.getValue(key)
            changes += line("home.pin.remove", "unpinned ${sourceName(p.sourceId)}${forWhom(p.kidId)}", who, by, mint)
        }
        (prevPin.keys - basePin.keys - nextPin.keys).forEach { pins += prevPin.getValue(it) }
        // Coupled to the two lists above, deliberately. A card names a source
        // and a kid and outlives neither, so whatever removed its subject in
        // this save — this parent, a merge that landed under the open form, a
        // hand edit — the card is tombstoned here, in the same write. The
        // merge refuses the same shape in its own loop, but a refusal is not
        // a tombstone: a card a stale peer still lists is refused again on
        // every merge, and returns for good the day the source is
        // deliberately re-added. A tombstone settles it.
        pins.removeAll { p ->
            val orphaned = sources.none { it.id == p.sourceId } ||
                (p.kidId != null && profiles.none { it.id == p.kidId })
            if (orphaned) remove(pin(p))
            orphaned
        }

        // --- The home screen's rows ------------------------------------
        // The pinned hero's shape, one unit per shelf per home: a move is an
        // edit to exactly the rows that moved, a toggle to one, and two
        // parents arranging different rows both land.
        val prevRow = previous.homeRows.associateBy { row(it) }
        val baseRow = base.homeRows.associateBy { row(it) }
        val nextRow = edited.homeRows.associateBy { row(it) }
        val homeRows = ArrayList<HomeRow>()
        // The feed names a row as the parent reads it ("Watched lately", not
        // "history"). A home's first arrangement writes every row of the
        // default list; a row still at its default place and switched on was
        // not touched, so it is not what the line names.
        fun shelf(r: HomeRow) = "the " + io.yosemitekids.app.ui.homeShelfLabel(r.id) + " shelf"
        fun atDefault(r: HomeRow): Boolean =
            r.enabled && HomeRows.rowsOf(edited.homeRows, r.kidId).indexOf(r) ==
                io.yosemitekids.app.ui.HOME_SHELVES.indexOf(r.id)
        // One save is one line per code (a second erases the first), so a
        // home where several rows moved at once - a swap moves two, and a
        // first arrangement writes them all - is named as the home, and a
        // single row by its own name.
        val arrangedRows = ArrayList<HomeRow>()
        val movedRows = ArrayList<HomeRow>()
        nextRow.forEach { (key, r) ->
            homeRows += r
            val b = baseRow[key]
            when {
                b == null -> {
                    readd(key)
                    if (!atDefault(r)) arrangedRows += r
                }
                b.rank != r.rank || b.enabled != r.enabled -> {
                    touch(key)
                    if (b.enabled != r.enabled) {
                        changes += line(
                            "home.row.move",
                            (if (r.enabled) "turned on " else "turned off ") + "${shelf(r)}${forWhom(r.kidId)}",
                            who, by, mint
                        )
                    } else movedRows += r
                }
            }
        }
        arrangedRows.groupBy { it.kidId }.forEach { (kid, rows) ->
            val what = rows.singleOrNull()?.let(::shelf) ?: "the home screen's rows"
            changes += line("home.row.add", "arranged $what${forWhom(kid)}", who, by, mint)
        }
        movedRows.groupBy { it.kidId }.forEach { (kid, rows) ->
            val what = rows.singleOrNull()?.let { "moved " + shelf(it) } ?: "rearranged the home screen's rows"
            changes += line("home.row.move", "$what${forWhom(kid)}", who, by, mint)
        }
        // A home whose every row went is a reset to the default list, said
        // once for the home rather than once per row.
        val goneRows = (baseRow.keys - nextRow.keys).map { baseRow.getValue(it) }
        val resetHomes = goneRows.map { it.kidId }.distinct().filter { kid ->
            base.homeRows.none { it.kidId == kid && row(it) in nextRow } &&
                edited.homeRows.none { it.kidId == kid }
        }.toSet()
        goneRows.forEach { r -> remove(row(r)) }
        resetHomes.forEach { kid ->
            changes += line("home.row.remove", "reset the home screen's rows${forWhom(kid)}", who, by, mint)
        }
        goneRows.filter { it.kidId !in resetHomes }.forEach { r ->
            changes += line("home.row.remove", "removed ${shelf(r)}${forWhom(r.kidId)}", who, by, mint)
        }
        (prevRow.keys - baseRow.keys - nextRow.keys).forEach { homeRows += prevRow.getValue(it) }
        // A row outlives its kid no more than a card does, and a channel row
        // its channel no more than a card its source - tombstoned in the same
        // write, for the reason the cards above give. A playlist row's channel
        // is not in the document, so nothing here can prove it gone; the
        // renderers fail that one closed instead (HomeRows.rowSource).
        homeRows.removeAll { r ->
            val orphaned = (r.kidId != null && profiles.none { it.id == r.kidId }) ||
                HomeRows.namedSource(r.id)?.let { src -> sources.none { it.id == src } } == true
            if (orphaned) remove(row(r))
            orphaned
        }

        // --- Sets -------------------------------------------------------
        val blocked = setUnit(
            previous.blockedVideoIds, base.blockedVideoIds, edited.blockedVideoIds,
            ::blk, at, gone, mint
        )
        if (edited.blockedVideoIds != base.blockedVideoIds) {
            changes += line("blk", "changed the blocked list", who, by, mint)
        }
        val aiAllowed = setUnit(
            previous.aiAllowedVideoIds, base.aiAllowedVideoIds, edited.aiAllowedVideoIds,
            ::allow, at, gone, mint
        )
        if (edited.aiAllowedVideoIds != base.aiAllowedVideoIds) {
            changes += line("allow", "changed the safe list", who, by, mint)
        }

        // --- Per-kid overlays, and which kid a device belongs to ---------
        //
        // These three were decided by the merge on their own unit stamps
        // and minted by nothing. A unit with no stamp and no tombstone is
        // absent — decide() reads `g == 0L -> a > 0` — so every one of
        // these edits was silently dropped by the first peer that merged
        // it. Blocking a video for one kid never reached the television,
        // and neither did dedicating a device to a kid.
        val blockedFor = overlayUnit(
            previous.blockedFor, base.blockedFor, edited.blockedFor, "for", at, gone, mint
        )
        if (edited.blockedFor != base.blockedFor) {
            changes += line("for", "changed what is blocked for one kid", who, by, mint)
        }
        val allowedFor = overlayUnit(
            previous.allowedFor, base.allowedFor, edited.allowedFor, "afor", at, gone, mint
        )
        if (edited.allowedFor != base.allowedFor) {
            changes += line("afor", "changed what is allowed for one kid", who, by, mint)
        }
        val deviceProfiles = mapUnit(
            previous.deviceProfiles, base.deviceProfiles, edited.deviceProfiles,
            { dev(it.value) }, at, gone, mint
        )
        // Through mapUnit like the assignment above, so a resume writes a
        // TOMBSTONE rather than just dropping the entry: without one, a
        // co-parent whose phone still carries the freeze re-asserts it on the
        // next sweep and the screen a parent just turned back on goes dark
        // again, every quarter of an hour, forever.
        val devicePaused = mapUnit(
            previous.devicePaused, base.devicePaused, edited.devicePaused,
            { devPause(it.value) }, at, gone, mint
        )
        // Its own change line, and deliberately NOT the settings one that
        // carries the device assignment a few lines up. An assignment is a setup
        // action taken once; turning a screen off is a daily one, far likelier to
        // land while a co-parent has the settings form open — and riding the
        // `settings` unit would make the two collide for no reason, because this
        // already has units of its own. A parent also wants to read THIS one as
        // itself in Recent changes: "turned a screen off" is one of the most
        // consequential things the other grown-up can do.
        if (base.devicePaused != edited.devicePaused) {
            changes += line("dev.pause", "turned watching off on a device, or back on", who, by, mint)
        }

        // --- Sections ---------------------------------------------------
        val limits = section3(previous.limits, base.limits, edited.limits)
        if (!sameRules(base.limits, edited.limits)) touch(LIM_RULES)
        if (base.limits.windows != edited.limits.windows) touch(LIM_WINDOWS)
        if (base.limits.pausedUntilMillis != edited.limits.pausedUntilMillis) touch(LIM_PAUSE)
        if (base.limits.breakPassUntilMillis != edited.limits.breakPassUntilMillis) touch(LIM_BRK)
        // The family pause names itself, as a kid's does above, and the
        // general line is for the rest.
        val familyPauseMoved = base.limits.pausedUntilMillis != edited.limits.pausedUntilMillis
        if (familyPauseMoved) {
            changes += line(LIM_PAUSE, SettingsLines.pauseLogLine(null, edited.limits.pausedUntilMillis, now), who, by, mint)
        }
        if (base.limits.copy(pausedUntilMillis = edited.limits.pausedUntilMillis) != edited.limits) {
            changes += line("lim", "changed everyone's rules", who, by, mint)
        }

        val ai = section3(previous.ai, base.ai, edited.ai)
        if (base.ai != edited.ai) {
            touch(AI)
            changes += line("ai", "changed screening", who, by, mint)
        }

        val master = section3(
            previous.masterDeviceToken, base.masterDeviceToken, edited.masterDeviceToken
        )
        if (base.masterDeviceToken != edited.masterDeviceToken) touch(MASTER)

        // One stamp for the unit, one line per scalar that moved, each under
        // its own code so a burst on one switch folds and a second switch is
        // not swallowed by the first (SettingsScalars, which also caps a
        // restore's worth at one line).
        val settingsMoved = SettingsScalars.differ(base, edited)
        if (settingsMoved) {
            touch(SETTINGS)
            SettingsScalars.logLines(base, edited).forEach { (code, text) ->
                changes += line(code, text, who, by, mint)
            }
        }
        // The loose scalars follow the same three-way rule as the sections
        // above. Taken from `next` unconditionally, a co-parent's toggle that
        // had merged in under the open form was written back over with the
        // form's copy — under the co-parent's own stamp, since nothing here
        // touched SETTINGS — and the next merge broke that tie by string
        // order. Their edit survived on a coin flip.
        val scalars = if (settingsMoved) edited else previous

        // A refresh is a stamp that moves without its value changing: the
        // master heartbeat, which is how the holder says it is still alive
        // (MasterElection). Nothing above touches a unit whose value held
        // still, and that is right for every other unit, so this is the one
        // place a caller may ask for it by name.
        refresh.forEach { touch(it) }

        // Nothing minted means the bookkeeping is untouched, docAt included:
        // it is "the highest stamp this document carries", and a save that
        // stamped nothing did not raise it. A Push with nothing to say must
        // leave a document a peer already holds byte-for-byte alone.
        val minted = at != prevSync.at || gone != prevSync.gone
        val out = edited.copy(
            sources = sources,
            profiles = profiles,
            grants = grants,
            pins = pins,
            homeRows = homeRows,
            blockedVideoIds = blocked,
            aiAllowedVideoIds = aiAllowed,
            blockedFor = blockedFor,
            allowedFor = allowedFor,
            deviceProfiles = deviceProfiles,
            devicePaused = devicePaused,
            limits = limits,
            ai = ai,
            masterDeviceToken = master,
            sponsorSkip = scalars.sponsorSkip,
            autoplayNext = scalars.autoplayNext,
            suggestSimilar = scalars.suggestSimilar,
            channelLayout = scalars.channelLayout,
            channelOrder = scalars.channelOrder,
            listenPercent = scalars.listenPercent,
            qualityTv = scalars.qualityTv,
            qualityPhone = scalars.qualityPhone,
            pageSize = scalars.pageSize,
            showVideoAge = scalars.showVideoAge,
            homeZone = scalars.homeZone,
            sync = prune(
                SyncMeta(
                    v = SyncMeta.VERSION,
                    docAt = if (minted) maxOf(mint, prevSync.docAt) else prevSync.docAt,
                    at = at,
                    gone = gone,
                    floor = prevSync.floor,
                    log = coalesce(prevSync.log, changes)
                )
            )
        ).withKidRefsTo(keptKids)
        return Result(out, clockOff)
    }

    /**
     * Hold the tombstone map to [SyncMeta.MAX_TOMBSTONES], raising the
     * namespace floor by whatever is dropped — so an evicted tombstone still
     * refuses to let its subject come back.
     */
    fun prune(sync: SyncMeta): SyncMeta {
        if (sync.gone.size <= SyncMeta.MAX_TOMBSTONES) return sync
        val ordered = sync.gone.entries.sortedByDescending { it.value }
        val floor = LinkedHashMap(sync.floor)
        ordered.drop(SyncMeta.MAX_TOMBSTONES).forEach { (k, v) ->
            val ns = namespace(k)
            floor[ns] = maxOf(floor[ns] ?: 0L, v)
        }
        return sync.copy(
            gone = ordered.take(SyncMeta.MAX_TOMBSTONES).associate { it.key to it.value },
            floor = floor
        )
    }

    // --- helpers --------------------------------------------------------

    private fun label(e: WhitelistEntry) = e.label?.takeIf { it.isNotBlank() } ?: e.id

    /** The limits scalars — everything except the three separately-stamped units. */
    private fun sameRules(a: Limits, b: Limits) =
        a.sessionMinutes == b.sessionMinutes &&
            a.weekdaySessions == b.weekdaySessions &&
            a.weekendSessions == b.weekendSessions &&
            a.weekdayMinutes == b.weekdayMinutes &&
            a.weekendMinutes == b.weekendMinutes &&
            a.breakMinutes == b.breakMinutes &&
            a.minVideoMinutes == b.minVideoMinutes &&
            // Compared as written, not through Limits.sharesBudget: two scopes
            // this build reads the same way are still two different parent
            // choices, and a save that stopped moving the stamp would never
            // carry the newer one to the peer that does know the difference.
            a.budgetScope == b.budgetScope

    /**
     * Three-way pick for a section: the editor's value when they changed it,
     * otherwise whatever is on disk now — which may have been merged in from a
     * co-parent while this form sat open.
     */
    private fun <T> section3(previous: T, base: T, next: T): T = if (base != next) next else previous

    private fun setUnit(
        previous: Set<String>,
        base: Set<String>,
        next: Set<String>,
        key: (String) -> String,
        at: MutableMap<String, Long>,
        gone: MutableMap<String, Long>,
        mint: Long
    ): Set<String> {
        val out = LinkedHashSet(next)
        (next - base).forEach { at[key(it)] = mint }
        // Same polarity rule as remove(): a fail-closed unit keeps its add
        // stamp beside the tombstone, because lifting it is the act that has
        // to be proved and that stamp is the proof.
        (base - next).forEach {
            val k = key(it)
            if (!ConfigMerge.failsClosed(namespace(k))) at.remove(k)
            gone[k] = mint
        }
        // Arrived under the open form: keep it, do not stamp, do not tombstone.
        (previous - base - next).forEach { out += it }
        return out
    }

    /**
     * A map of video id to the kids it applies to, diffed pair by pair.
     *
     * Per pair rather than per video, because the merge decides per pair:
     * two parents blocking the same video for different kids must both
     * land, not overwrite each other.
     */
    private fun overlayUnit(
        previous: Map<String, Set<String>>,
        base: Map<String, Set<String>>,
        next: Map<String, Set<String>>,
        ns: String,
        at: MutableMap<String, Long>,
        gone: MutableMap<String, Long>,
        mint: Long
    ): Map<String, Set<String>> {
        fun pairs(m: Map<String, Set<String>>): Set<String> =
            m.entries.flatMap { (video, kids) -> kids.map { "$video|$it" } }.toSet()

        val b = pairs(base)
        val n = pairs(next)
        (n - b).forEach { at["$ns|$it"] = mint }
        (b - n).forEach {
            if (!ConfigMerge.failsClosed(ns)) at.remove("$ns|$it")
            gone["$ns|$it"] = mint
        }

        // Arrived under the open form: keep it, do not stamp, do not
        // tombstone — the same rule setUnit follows.
        val out = LinkedHashMap<String, MutableSet<String>>()
        (n + (pairs(previous) - b - n)).forEach { pair ->
            out.getOrPut(pair.substringBefore(Char(124))) { linkedSetOf() } +=
                pair.substringAfter(Char(124))
        }
        return out.mapValues { it.value.toSet() }
    }

    /** Which kid a device is dedicated to, one unit per device token. */
    /**
     * One unit per key of a device-keyed map: a stamp where the value moved, a
     * tombstone where the key went, and anything the editor never saw carried
     * through from [previous].
     *
     * Generic in the value because two maps ride this now and they hold
     * different things - which kid a device is for, and until when it is turned
     * off. A second copy of these four lines for the second map is the shape
     * that drifts: the carry pass is the half a reader forgets, and forgetting
     * it drops a co-parent's edit that this save never had in hand.
     */
    private fun <K, V> mapUnit(
        previous: Map<K, V>,
        base: Map<K, V>,
        next: Map<K, V>,
        key: (K) -> String,
        at: MutableMap<String, Long>,
        gone: MutableMap<String, Long>,
        mint: Long
    ): Map<K, V> {
        val out = LinkedHashMap(next)
        next.forEach { (token, value) -> if (base[token] != value) at[key(token)] = mint }
        (base.keys - next.keys).forEach { at.remove(key(it)); gone[key(it)] = mint }
        (previous.keys - base.keys - next.keys).forEach { out[it] = previous.getValue(it) }
        return out
    }

    private fun line(code: String, text: String, who: String, by: String, at: Long) =
        ConfigMerge.Change(
            code = code,
            text = text,
            // Deterministic rather than random: nothing here may read a clock
            // or an RNG, and (device, unit, stamp) is already unique.
            id = idFor(by, code, text, at),
            at = at,
            shownAt = at,
            by = by,
            who = who
        )

    private fun idFor(by: String, code: String, text: String, at: Long): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest("$by|$code|$text|$at".toByteArray())
            .take(4)
            .joinToString("") { "%02x".format(it) }

    /**
     * Append the new lines, folding a burst from one device into the last one.
     *
     * Coalesces on [ConfigMerge.Change.by] — the device token — and never on
     * `who`: two parents with the same phone model are both "Pixel 7 Pro", and
     * coalescing on the display name would have one parent's line silently
     * replace the other's, destroying the attribution the log exists for.
     */
    private fun coalesce(
        existing: List<ConfigMerge.Change>,
        fresh: List<ConfigMerge.Change>
    ): List<ConfigMerge.Change> {
        val out = ArrayList(existing)
        fresh.forEach { c ->
            val last = out.lastOrNull()
            // A grant line carries a quantity. Folding "gave Leo 15 extra
            // minutes" into a second one would leave the feed saying 15 when
            // he got 30, so each tap keeps its own line.
            val burst = last != null && last.by == c.by && last.code == c.code &&
                c.code != "grant" && c.at - last.at in 0..LOG_COALESCE_MS
            if (burst) out[out.lastIndex] = c else out += c
        }
        return if (out.size <= SyncMeta.MAX_LOG) out else out.takeLast(SyncMeta.MAX_LOG)
    }
}
