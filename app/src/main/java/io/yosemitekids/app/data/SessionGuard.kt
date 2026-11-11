package io.yosemitekids.app.data

import android.content.Context
import io.yosemitekids.app.ui.KidState
import io.yosemitekids.app.ui.KidWords

/**
 * This device's rules for one kid: the family's, the kid's own, and whether
 * this SCREEN has been turned off — resolved together by
 * [Whitelist.limitsFor], which takes the latest of the three pauses.
 *
 * Every rule read in :app goes through here or through [SessionGuard.rulesFor],
 * and guard 80 is what keeps it that way. `limitsFor`'s device argument has to
 * default to null, because the hub serves browsers and has no device to name;
 * on a phone or a television that default is always wrong and has no symptom.
 *
 * The identity is [PairingStore.deviceToken] — the key `deviceProfiles` is
 * already keyed by and the one `X-Device-Id` carries, so there is no second
 * notion anywhere of who this device is. It is a [PairingToken], so a kid id
 * in its place does not compile.
 */
internal fun Whitelist.limitsHere(context: Context, profileId: String?): Limits =
    limitsFor(profileId, PairingStore(context).deviceToken())

/** Today's three minute figures, as one screen shows them side by side. */
internal data class TodayMinutes(val watched: Int, val budget: Int?, val remaining: Int?)

/**
 * Today's milliseconds as the minutes a parent reads: "14 min left today"
 * beside "6 of 20 min used". Watched rounds UP (a part-minute is a minute
 * spent) and left is the budget's minutes less those, so the two always add
 * up to the budget; rounding each down on its own dropped the part-minute
 * from both ("59 left" over "0 of 60 used"). Left can only come out lower
 * than the enforcer's own figure, never higher. A pause leaves nothing.
 */
internal fun todayMinutes(budgetMs: Long?, watchedMs: Long, paused: Boolean): TodayMinutes {
    val watched = ((watchedMs.coerceAtLeast(0L) + 59_999L) / 60_000L).toInt()
    val budget = budgetMs?.let { (it / 60_000L).toInt() }
    return TodayMinutes(
        watched = watched,
        budget = budget,
        remaining = budget?.let { if (paused) 0 else (it - watched).coerceAtLeast(0) }
    )
}

/**
 * A device's half of the parent's screen-time rules (see [Limits]): the
 * STATE, over this kid's preferences. The rules themselves are
 * [ScreenTime]'s, in :core, where the hub decides them for a browser too —
 * guard 84 holds this class to calling them rather than keeping its own.
 *
 * What lives here, and only here:
 *  - the rules mirror (`l_json`) and its one writer, [mirrorEveryKid],
 *    which also keeps the family's zone (`l_zone`) that the day, the grants
 *    and the windows are read in ([zone]);
 *  - the day's tallies: this device's own minutes (`dailyWatchedMs`, read
 *    only through [spentTodayMs]) and the peers' mirror;
 *  - the sitting, as [ScreenTime.SittingState] in four keys —
 *    `sittingWatchedMs`, `lastWatchAt`, `lockUntil`, `breakPassSpent`;
 *  - grants, and the window pass they buy (`windowPassUntil`), which runs
 *    from when THIS screen heard the grant: a television that slept through
 *    the tap still gives the full minutes, and an older phone's id-less
 *    grant never reaches the config, so the config alone cannot rebuild it.
 *
 * [checkStart] is a play *attempt*: what [ScreenTime.decide] hands back is
 * kept, so it may spend a break pass, lift a lapsed lock, or start a fresh
 * sitting. [blockReason] is its read-only twin for a screen that only looks.
 * [tick] runs every five seconds of playback. Rules left unset simply do not
 * apply — no rule has a hidden default; the parent's settings screen is the
 * whole truth.
 */
class SessionGuard(context: Context, private val profileSuffix: String = "") {

    private val appContext = context.applicationContext
    private val prefs = DeviceStores.LIMITS.prefs(appContext, profileSuffix)

    companion object {
        /**
         * Deliberately grown-up-attributed, so the kid does not read it as a
         * bug — and taken from :core, so the television, the phone and the
         * tablet refuse in one vocabulary. They did not: this said "A parent
         * paused screen time" while a browser said "A grown-up paused
         * watching", about the same rule, to the same child, in the same
         * afternoon.
         */
        internal fun pausedMessage(l: Limits): String = KidWords.refusal(pauseCode(l))

        /**
         * Which pause a kid is told about, as the refusal code both faces key
         * their words and their [KidState] by: one until tonight, or one with
         * no end ([PAUSE_UNTIL_RESUMED]), which says nothing about when. The
         * hub picks its `sayKey` by the same question.
         */
        internal fun pauseCode(l: Limits): String = if (l.pausedIndefinitely) "paused-open" else "paused"

        /**
         * Today's extra time from both places it can come from: the legacy
         * LAN grant (an older phone, a plain number of ms) and the grants the
         * config carries, taken by id. One number, so the settings root, the
         * stats screen and the enforcement paths cannot disagree about it.
         */
        internal fun bonusMs(legacyBonusMs: Long, grants: List<Grant>): Long =
            Budget.bonusMs(legacyBonusMs, grants)

        /**
         * What this kid has spent today: this device's own minutes, plus what
         * peers reported. One summand, and that is the whole of a shared
         * budget's arithmetic — sittings, break locks, blocked windows, pause
         * and grants stay device-local, because a sitting is a stretch in
         * front of one screen and only the *budget* was ever asked to be
         * shared.
         *
         * [ownMs] is always the live counter, exact to the second; [peerMs] is
         * a mirror refreshed off-main when a ledger arrives.
         */
        internal fun spentMs(ownMs: Long, peerMs: Long): Long = ownMs + peerMs

        /**
         * The peers' half: their mirrored minutes under a shared budget, and
         * nothing at all under any other scope.
         *
         * Pure and here rather than inline at the read site, so the one
         * property the whole feature rests on can be *proved* without a
         * device: under the default scope the arithmetic is byte-for-byte what
         * this app has always done, whatever happens to be sitting in the
         * mirror. See `SessionGuardBudgetTest`.
         *
         * [Limits.sharesBudget] rather than a test against a value: a scope
         * neither this build nor the mirror understands must fall back to the
         * behaviour the family already had, decided in one place (guard 49).
         */
        internal fun peerMs(l: Limits, mirroredMs: Long): Long =
            if (l.sharesBudget) mirroredMs else 0L

        /** The one key the rules mirror lives in: [ConfigJson.limitsMirror]'s text. */
        private const val MIRROR_KEY = "l_json"

        /**
         * The family's [Whitelist.homeZone], beside the rules and from the
         * same writer, so the day and the bedtime are read in the zone the
         * ledger and the hub use (see [zone]). Not a [Limits] field, so not in
         * [MIRROR_KEY]: it is a family-wide setting, not a rule for one kid.
         */
        private const val MIRROR_ZONE_KEY = "l_zone"

        /**
         * The keys a build before the one-key mirror wrote, one per field.
         * Read only until this build's first write, which removes them — and
         * frozen: a new rule rides [MIRROR_KEY] by construction and never
         * gets a key here.
         */
        private val LEGACY_KEYS = listOf(
            "l_session", "l_wd", "l_we", "l_wdmin", "l_wemin", "l_break",
            "l_windows", "l_paused", "l_breakPass", "l_scope"
        )

        /**
         * Serialises [mirrorEveryKid]. Class-level for the reason
         * `ProfileNamespace.LOCK` is: every caller builds a fresh guard, so an
         * instance lock would exclude nothing.
         */
        private val MIRROR_LOCK = Any()

        /**
         * Whose mirror a document writes: every kid in it, or — in a family
         * with no kids — the family under no kid.
         *
         * Never the family's rules under no kid while kids exist. The
         * unsuffixed store is the one [ProfileNamespace] hands to the *first*
         * kid, so writing family-wide limits there would wipe that kid's real
         * rules every time a config landed on the who's-watching screen. This
         * used to be an inline condition at the one write site, which held
         * only while there was one write site; here it holds for every caller.
         *
         * The document's kids rather than `ProfileNamespace`'s map: every
         * profile in a loaded config is already registered, and the map also
         * remembers kids a parent has since removed.
         */
        internal fun everyKid(config: Whitelist): List<String?> =
            if (config.profiles.isEmpty()) listOf(null) else config.profiles.map { it.id }
    }

    /**
     * This device's resolved rules for a kid — [Whitelist.limitsHere] against
     * the Context this guard was built with. Here so a caller holding a guard
     * does not have to find a Context of its own to ask a question the guard is
     * already the right object to answer.
     */
    fun rulesFor(config: Whitelist, profileId: String?): Limits =
        config.limitsHere(appContext, profileId)

    // ---- the rules mirror: one key, one writer (mirrorEveryKid, guard 81) ----

    /**
     * Rewrites every kid's rules mirror from config.json as it stands now.
     * The mirror's one writer (guard 81), and the reason a rule that lands on
     * this device is a rule the player enforces:
     *
     *  - called where every arrival meets ([ConfigSync.applyArrived]: a
     *    phone's push, the hub's nudge, the worker — two of which may have no
     *    screen up to refresh) and by `MainViewModel.refresh` for a save made
     *    here, which arrives by no merge;
     *  - every kid, not only the one on screen, so a sibling picked later is
     *    not enforced on rules from before the change ([everyKid]);
     *  - read fresh, under one lock, rather than handed a document. Two
     *    writers holding documents can land in either order — a refresh that
     *    read before a merge committed, two arrivals on two threads — and the
     *    last write is the one the player enforces;
     *  - never from a config that did not parse. That read is an empty
     *    Whitelist, and writing it would be no rules on the box that does the
     *    stopping; the last rules that parsed stay in force, which is the
     *    direction [ConfigStore] already took for an unreadable file.
     *
     * Disk, prefs and perhaps a Keystore round trip, so never on the main
     * thread. Never call it from inside ConfigStore either: the lock order is
     * this lock, then the file's.
     */
    fun mirrorEveryKid() {
        synchronized(MIRROR_LOCK) {
            val store = ConfigStore(appContext)
            val config = store.load()
            if (store.degraded) return
            val ns = ProfileNamespace(appContext)
            everyKid(config).forEach { kid ->
                val target = SessionGuard(appContext, ns.suffixFor(kid))
                target.saveLimits(target.rulesFor(config, kid), config.homeZone)
            }
        }
    }

    /**
     * One kid's resolved rules into this store, as the wire's own limits
     * object, and the family's zone beside them. Private on purpose:
     * [mirrorEveryKid] is what makes a write fresh, serialised and complete,
     * and a second caller would write around all of that (guard 81).
     */
    private fun saveLimits(l: Limits, homeZone: String?) {
        // Which store got which rules — the first question in any "the TV is
        // still blocking" report, and invisible without this line.
        android.util.Log.i("YosemiteKids",
            "limits[$profileSuffix] <- session=${l.sessionMinutes} " +
                "wd=${l.weekdaySessions} we=${l.weekendSessions} " +
                "cap=${l.weekdayMinutes}/${l.weekendMinutes} break=${l.breakMinutes} " +
                "breakPass=${l.breakPassUntilMillis} " +
                "windows=${l.windows.joinToString { it.label }} paused=${l.pausedUntilMillis} " +
                "scope=${l.budgetScope} zone=$homeZone"
        )
        // One key, holding exactly what the document says, so a rule cannot
        // stop at the config: the list of fields is the serialiser's, and
        // guard 79 holds that list to every scalar on Limits. The per-field
        // keys an older build wrote go in the same edit, so a store never
        // holds two forms of the rules that could disagree. The zone rides
        // the same edit for the same reason: a bedtime and the clock it is
        // read on cannot land apart. A null zone removes the key.
        val edit = prefs.edit()
            .putString(MIRROR_KEY, ConfigJson.limitsMirror(l))
            .putString(MIRROR_ZONE_KEY, homeZone)
        LEGACY_KEYS.forEach { edit.remove(it) }
        edit.apply()
    }

    /**
     * The last mirror text this guard parsed, and what it parsed to. The
     * player asks for its rules several times per five-second tick and the
     * text changes only when a write lands, so parsing it once per write
     * rather than once per question is free and exact.
     */
    @Volatile
    private var parsed: Pair<String, Limits>? = null

    private fun limits(): Limits {
        val text = prefs.getString(MIRROR_KEY, null) ?: return legacyLimits()
        parsed?.let { (seen, l) -> if (seen == text) return l }
        ConfigJson.limitsFromMirror(text)?.let { l ->
            parsed = text to l
            return l
        }
        // The mirror is a cache of config.json, whose truth is on the same
        // disk, so the answer to an unreadable one is the source: neither
        // open nor closed. Removed first, so a rebuild that cannot reach this
        // kid (the config is unreadable too, or this store belongs to no kid
        // in it) is not retried on every tick. A double fault then reads the
        // legacy keys, which the first write removed: no rules, which is what
        // any device with no readable config enforces.
        Diag.w("limits[$profileSuffix]: the enforcer's mirror did not parse - rebuilding it from config.json")
        prefs.edit().remove(MIRROR_KEY).commit()
        mirrorEveryKid()
        return ConfigJson.limitsFromMirror(prefs.getString(MIRROR_KEY, null)) ?: legacyLimits()
    }

    /**
     * The rules as a build before the one-key mirror stored them, a key per
     * field. Read only until this build's first write removes those keys, so
     * an upgraded device enforces what it enforced yesterday until its first
     * refresh, rather than nothing. Frozen with [LEGACY_KEYS].
     */
    private fun legacyLimits(): Limits {
        fun get(key: String) = prefs.getInt(key, -1).takeIf { it >= 0 }
        return Limits(
            sessionMinutes = get("l_session"),
            weekdaySessions = get("l_wd"),
            weekendSessions = get("l_we"),
            weekdayMinutes = get("l_wdmin"),
            weekendMinutes = get("l_wemin"),
            breakMinutes = get("l_break"),
            windows = ConfigJson.windowsFromJson(prefs.getString("l_windows", null)),
            pausedUntilMillis = prefs.getLong("l_paused", -1L).takeIf { it > 0 },
            breakPassUntilMillis = prefs.getLong("l_breakPass", -1L).takeIf { it > 0 },
            budgetScope = prefs.getString("l_scope", null)
        )
    }

    /**
     * Minutes counted against today's budget: this device's own tally, plus
     * whatever peers have reported for the same kid and the same day.
     *
     * **The one and only read of `dailyWatchedMs`** outside the write in
     * [tick], and guard 45 in `scripts/check.*` holds it to that. There are
     * seven enforcement sites in this file and half a dozen screens showing a
     * number derived from them; one of them reading the raw tally while the
     * rest read this is a home screen promising forty minutes in front of a
     * player that stops at ten. That is the failure the accessor exists to
     * make impossible, and it is why the guard ships in the same commit.
     *
     * Enforcement stays local and immediate: a kid pressing play never waits
     * on a round trip, and the peers' figure is a prefs mirror rather than a
     * file read and a JSON parse, because [tick] runs on the main thread every
     * few seconds.
     *
     * [l] is passed rather than read here because every caller already holds
     * it, and because it is the rules — not the mirror — that decide whether
     * the peers' half counts at all.
     */
    private fun spentTodayMs(l: Limits): Long = spentMs(ownWatchedMs(), peerSpentMs(l))

    /**
     * This device's own tally, raw. The single reader of the store, which is
     * what guard 45 counts; the two callers that legitimately want the *own*
     * figure rather than the shared one are the write in [tick] and the
     * archive in [rolloverIfNewDay], because history is per device.
     */
    private fun ownWatchedMs(): Long = prefs.getLong("dailyWatchedMs", 0)

    /**
     * This device's own minutes today, and nothing learned from anyone.
     *
     * The figure the ledger cell this device authors is written from, and the
     * only caller that wants it: a cell that carried the *shared* total would
     * be read back by the peer that contributed half of it, added to that
     * peer's own live counter, and re-authored larger on the next round — a
     * budget that consumes itself in an afternoon, with every number on both
     * screens agreeing. Guard 49(c) keeps [watchedTodayMin] away from that
     * call site.
     */
    fun ownWatchedTodayMin(): Int {
        rolloverIfNewDay()
        return (ownWatchedMs() / 60_000L).toInt()
    }

    /**
     * What other devices have reported for this kid today, in ms — under a
     * shared budget, and zero otherwise.
     *
     * The gate is [Limits.sharesBudget], not the mirror: the mirror is
     * grow-only within a day, so a family that turned sharing off would
     * otherwise keep paying for the minutes it counted before they did.
     * Under the default scope this is arithmetically the behaviour the app
     * has always had, which `SessionGuardBudgetTest` asserts rather than
     * assumes.
     */
    private fun peerSpentMs(l: Limits): Long = peerMs(l, peerMirrorMs())

    /**
     * The mirror as stored: what peers last reported, whether or not it
     * counts. Kept apart from [peerSpentMs] because the two answer different
     * questions — "what did they say" and "does it apply here" — and only the
     * second may look at the rules. [notePeerMinutes] raises this one.
     */
    private fun peerMirrorMs(): Long = prefs.getLong("peerMs", 0)

    /**
     * Take a peers' total for today, from a merged [UsageLedger].
     *
     * `max`, never a plain write: cells are grow-only, and a mirror that could
     * fall would hand a kid minutes back every time a peer went quiet. Cleared
     * by the day rollover, so a stale figure can never outlive its day.
     *
     * Called by `UsageSync.mirror` and only under a shared budget. The rules
     * are checked *again* on the read side, deliberately: this store outlives
     * a parent turning sharing back off, and a mirror that had been allowed to
     * keep counting would go on charging a kid for their sibling's television
     * until midnight.
     */
    fun notePeerMinutes(minutes: Int) {
        rolloverIfNewDay()
        val ms = minutes.coerceAtLeast(0) * 60_000L
        if (ms > peerMirrorMs()) prefs.edit().putLong("peerMs", ms).apply()
    }

    // The two bonus stores are each read in exactly one place — guard 16 in
    // scripts/check.* holds it to that — so the LAN path and the config path
    // can never be summed differently by two callers.
    private fun legacyBonusMs(): Long = prefs.getLong("bonusMs", 0)
    private fun knownGrants(): List<Grant> = ConfigJson.grantsFromJson(prefs.getString("grants", null))
    private fun bonusMs(): Long = bonusMs(legacyBonusMs(), knownGrants())

    /**
     * Parent grant from a build that predates grants in the config (`POST
     * /grant` with no id): adds minutes to today's budget, ends any break
     * lock, starts a fresh sitting, and waives every blocked window for the
     * granted minutes. Resets at midnight.
     */
    fun grantExtraMinutes(minutes: Int) {
        rolloverIfNewDay()
        prefs.edit()
            .putLong("bonusMs", legacyBonusMs() + minutes * 60_000L)
            .apply()
        lift(minutes)
    }

    /**
     * Take the config's grants for this kid — the same effects as
     * [grantExtraMinutes], counted by id. Idempotent: a grant the LAN fast
     * path already delivered adds nothing when the config carrying it lands,
     * and vice versa, so the two paths can never disagree about today's
     * budget. Other days are ignored outright — expiry belongs to the
     * stamper (the phone's next save tombstones them) and to midnight here.
     * "Today" is the family's day ([zone]), the one a grant is dated by on
     * the phone that made it. Returns what was new, so the caller can tell
     * the kid.
     */
    fun applyGrants(grants: List<Grant>): List<Grant> {
        rolloverIfNewDay()
        val today = FamilyDay.of(System.currentTimeMillis(), zone())
        val fresh = Grants.unseen(knownGrants(), grants.filter { it.date == today }).distinctBy { it.id }
        if (fresh.isEmpty()) return fresh
        prefs.edit()
            .putString("grants", ConfigJson.grantsToJson(knownGrants() + fresh))
            .apply()
        lift(fresh.sumOf { it.minutes })
        return fresh
    }

    /** One grant, however it arrived. True when it was new here. */
    fun applyGrant(grant: Grant): Boolean = applyGrants(listOf(grant)).isNotEmpty()

    /**
     * What extra minutes buy beyond the budget: the break lock ends, a fresh
     * sitting starts, and every blocked window is waived for that long. The
     * pass runs from now, not from the tap — a TV that wakes ten minutes
     * after "20 more minutes" still gives the kid twenty, which is what the
     * parent meant — and a second grant inside the window stacks onto the
     * first rather than overlapping it (see [Grants.extendPass], the fold the
     * hub runs from the tap instead).
     */
    private fun lift(minutes: Int) {
        val now = System.currentTimeMillis()
        prefs.edit()
            .putLong("lockUntil", 0)
            .putLong("sittingWatchedMs", 0)
            .putLong(
                "windowPassUntil",
                Grants.extendPass(prefs.getLong("windowPassUntil", 0), now, minutes)
            )
            .apply()
    }

    // ---- the device's half of ScreenTime: state over prefs ----

    /** The sitting as its four keys hold it, for [ScreenTime] to decide over. */
    private fun sitting() = ScreenTime.SittingState(
        sittingMs = prefs.getLong("sittingWatchedMs", 0),
        lastWatchAt = prefs.getLong("lastWatchAt", 0),
        lockUntil = prefs.getLong("lockUntil", 0),
        breakPassSpentAt = prefs.getLong("breakPassSpent", 0)
    )

    /**
     * What [ScreenTime] handed back, written only when it differs from what
     * was read: [tick] runs every five seconds on the main thread, and most
     * answers leave everything but the sitting where it was.
     */
    private fun saveSitting(before: ScreenTime.SittingState, after: ScreenTime.SittingState) {
        if (before == after) return
        prefs.edit()
            .putLong("sittingWatchedMs", after.sittingMs)
            .putLong("lastWatchAt", after.lastWatchAt)
            .putLong("lockUntil", after.lockUntil)
            .putLong("breakPassSpent", after.breakPassSpentAt)
            .apply()
    }

    /** Where this screen's grant pass ends — a key, not the config; see [lift]. */
    private fun windowPassUntil(): Long = prefs.getLong("windowPassUntil", 0)

    /**
     * The zone this device reads its day, its grants, its windows and its
     * weekend in: the family's, when a parent has named one, and this
     * device's own otherwise ([FamilyDay.zoneOf]) — the same day
     * [UsageSync.today] files this device's minutes under and the hub
     * enforces a browser by, so a television, its ledger cell and a tablet
     * agree on what today and bedtime are, and a box with a wrong zone keeps
     * the family's bedtime anyway.
     *
     * What that costs: a device away from home follows the home clock, as a
     * browser always has. And the first time a zone arrives that differs
     * from this device's own, the day may hold once, because
     * [FamilyDay.rollover] only moves forward: a home behind this device
     * keeps today's tally until the home clock catches up.
     */
    private fun zone(): java.time.ZoneId {
        val id = prefs.getString(MIRROR_ZONE_KEY, null) ?: return java.time.ZoneId.systemDefault()
        // Asked several times a tick, and the id changes only when a config
        // lands, so it is resolved once per id rather than once per question.
        named?.let { (seen, zone) -> if (seen == id) return zone }
        return FamilyDay.zoneOf(id).also { named = id to it }
    }

    /** The last named zone [zone] resolved, keyed by the id it was named by. */
    @Volatile
    private var named: Pair<String, java.time.ZoneId>? = null

    /** [now] as the week the rules are asked in. */
    private fun week(now: Long): ScreenTime.Week = ScreenTime.weekAt(now, zone())

    /** [ScreenTime.decide] over this device's grants, its pass and its week. */
    private fun decide(
        l: Limits,
        state: ScreenTime.SittingState,
        spentMs: Long,
        now: Long,
        listening: Boolean,
        multiplierPercent: Int
    ): ScreenTime.Decision =
        ScreenTime.decide(l, state, spentMs, bonusMs(), windowPassUntil(), now, week(now), listening, multiplierPercent)

    /**
     * The page's state for [d]: the refusal code (a pause by its kind,
     * [pauseCode]), the window's name, and the reopening spelled and as an
     * instant, handed to [KidState.of] — the call the hub makes for a browser
     * with the same four arguments (guard 96), so a bedtime rests the
     * television and the tablet the same way.
     */
    private fun stateOf(d: ScreenTime.Decision, l: Limits): KidState = KidState.of(
        if (d.kind == ScreenTime.Kind.PAUSED) pauseCode(l) else d.kind.code,
        d.window?.label,
        d.reopensAt?.let(::timeOf),
        d.reopensAt
    )

    /**
     * What a child reads about [d], or null when watching may go on: the
     * state's own sentence, KidWords.refusal over the same code, so the
     * banner and a refused play can never say two things.
     */
    private fun says(d: ScreenTime.Decision, l: Limits): String? = stateOf(d, l).say

    // ---- enforcement ----

    /**
     * Null if playback may start; otherwise a kid-friendly reason.
     * [multiplierPercent] is the source's screen-time drain rate: at 0 (FREE)
     * an exhausted budget doesn't block — but bedtime and break locks still do.
     * [listening] means sound-only with the screen off, which windows marked
     * "Allow listening" let through; everything else (the pause, the budget,
     * break locks, every other window) applies exactly as it does to watching.
     */
    fun checkStart(multiplierPercent: Int = 100, listening: Boolean = false): String? =
        checkStartInner(multiplierPercent, listening).also { reason ->
            // The enforced store + the rule state behind the verdict. Pairs with
            // the saveLimits line: matching suffixes and values = config applied;
            // anything else points straight at the broken link.
            val l = limits()
            android.util.Log.i("YosemiteKids",
                "checkStart[$profileSuffix listening=$listening] -> ${reason ?: "ok"} " +
                    "(break=${l.breakMinutes} " +
                    "lockUntil=${prefs.getLong("lockUntil", 0)} " +
                    "sitting=${prefs.getLong("sittingWatchedMs", 0) / 60_000}m " +
                    "daily=${spentTodayMs(l) / 60_000}m)"
            )
        }

    private fun checkStartInner(multiplierPercent: Int, listening: Boolean): String? {
        rolloverIfNewDay()
        val l = limits()
        val now = System.currentTimeMillis()
        val before = sitting()
        val d = decide(l, before, spentTodayMs(l), now, listening, multiplierPercent)
        // An attempt keeps what the engine handed back: a pass spent over a
        // running break, a lapsed or switched-off lock lifted, a fresh sitting
        // after a gap. A pause and a window hand the state back untouched, so
        // neither spends the pass a parent meant for a break.
        saveSitting(before, d.state)
        return says(d, l)
    }

    /**
     * Called every few seconds while playback is actually running. Null to
     * continue; otherwise a kid-friendly reason to stop now. [listening] is
     * the caller's current mode, so a window marked "Allow listening" arriving
     * mid-story doesn't stop it — the player switches to sound-only instead.
     *
     * [multiplierPercent] is the playing source's drain rate: a FREE (0%)
     * source is exempt from the daily budget here exactly as it is in
     * [checkStart], [blockReason] and [remainingMs] — the sitting cap and the
     * windows still apply.
     */
    fun tick(deltaMs: Long, listening: Boolean = false, multiplierPercent: Int = 100): String? {
        rolloverIfNewDay()
        val l = limits()
        val now = System.currentTimeMillis()
        val before = sitting()
        // A pause longer than the break inside the player is a break too, read
        // against the *previous* watch, so the sitting is settled before this
        // tick moves it.
        val settled = ScreenTime.settle(l, before, now)

        // Mid-playback too: the pushed config lands, the next tick stops the
        // video. The pause and the windows are asked before anything is counted.
        val gate = decide(l, settled, spentTodayMs(l), now, listening, multiplierPercent)
        when (gate.kind) {
            ScreenTime.Kind.PAUSED, ScreenTime.Kind.WINDOW -> {
                saveSitting(before, settled.copy(lastWatchAt = now))
                return says(gate, l)
            }
            // Cannot arise while playing - the player stopped when the break
            // armed - and stopping is the honest answer if it does.
            ScreenTime.Kind.BREAK -> {
                saveSitting(before, settled)
                return says(gate, l)
            }
            else -> Unit
        }

        // The read half of the one write. Everything else in this file asks
        // spentTodayMs(); this is where the device's own tally is raised, and
        // the comparison below still goes through the summand, so the enforcer
        // and every screen work from one number.
        val own = ownWatchedMs() + deltaMs
        prefs.edit().putLong("dailyWatchedMs", own).apply()

        val after = decide(l, settled, spentMs(own, peerSpentMs(l)), now, listening, multiplierPercent)
        if (after.kind == ScreenTime.Kind.OUT_OF_TIME) {
            // The day's end is the truer sentence when it and the cap land on
            // one tick, as it always was; the sitting still counts what played.
            saveSitting(before, settled.copy(sittingMs = settled.sittingMs + deltaMs, lastWatchAt = now))
            return says(after, l)
        }
        // The sitting's own arithmetic: at the cap an unspent pass waives the
        // break once and the film plays on; otherwise the break arms now.
        val t = ScreenTime.afterTick(l, settled, deltaMs, now)
        saveSitting(before, t.state)
        if (t.armed) return KidWords.breakStarting()
        return null
    }

    /**
     * Wall-clock milliseconds of watching left before some rule will stop
     * playback, or null when no rule applies. Budget and sitting-cap remainders
     * are converted through the source's drain rate ([multiplierPercent]: at 50,
     * 10 budget-minutes last 20 real minutes; at 0 they never run out), while
     * bedtime distance is clock time and never scales. Drives the kid's
     * "5 minutes left" warning, so it must never say more time than tick() will
     * actually allow.
     */
    fun remainingMs(multiplierPercent: Int = 100, listening: Boolean = false): Long? =
        remainingAll(multiplierPercent, listening).minOfOrNull { it.ms }

    /**
     * The same answer, one entry per rule that could stop playback, each
     * saying which clock it counts on ([LimitKind]) — [ScreenTime.remaining]
     * over this device's state.
     *
     * [remainingMs] is the minimum of these, so the two can never disagree.
     * This is the shape the chrome needs: a caller that only knows the
     * minimum cannot age it correctly, because "hold the number while nothing
     * is playing" is right for the budget and wrong for bedtime. Prefs reads
     * and a possible day rollover write — call it off-main, on the cadence
     * the caller already has, and put [interpolateRemainingMs] in between.
     */
    fun remainingAll(multiplierPercent: Int = 100, listening: Boolean = false): List<Remaining> {
        rolloverIfNewDay()
        val l = limits()
        val now = System.currentTimeMillis()
        return ScreenTime.remaining(
            l, sitting(), spentTodayMs(l), bonusMs(), windowPassUntil(), now, week(now), listening, multiplierPercent
        )
    }

    /**
     * The blocked windows this device is enforcing, for the kid's own page to
     * name them. Read from the same store [checkStart] enforces from, so the
     * card on You can never list a window the TV is not actually applying.
     * A prefs read plus a JSON parse — off-main.
     */
    fun windows(): List<TimeWindow> = limits().windows

    /**
     * What would stop a play press right now, phrased for the kid, or null when
     * nothing would — the home screen's banner. A read-only twin of
     * [checkStart]: the same decision with its state thrown away, because that
     * one is a *play attempt* that spends a break pass, lifts a lapsed lock and
     * logs, none of which a screen that merely looks may do.
     */
    fun blockReason(multiplierPercent: Int = 100): String? = kidState(multiplierPercent).say

    /**
     * The whole page's state right now — watching, or resting and why, with
     * its icon and when it lifts — for the home to dim and the banner to
     * draw. The same read-only decision as [blockReason], whose sentence is
     * this state's by construction. Prefs reads and a possible rollover
     * write: off-main.
     */
    fun kidState(multiplierPercent: Int = 100): KidState {
        rolloverIfNewDay()
        val l = limits()
        return stateOf(decide(l, sitting(), spentTodayMs(l), System.currentTimeMillis(), false, multiplierPercent), l)
    }

    // ---- clock helpers ----

    /**
     * Roll the day's counters when the day has actually moved on.
     *
     * The day is [FamilyDay]'s, read in [zone], in the compact `yyyyMMdd`
     * spelling this store has always used, so no install needs a prefs
     * migration — and it goes through [FamilyDay.rollover], which keeps the
     * **later** of the stored day and the clock's.
     *
     * That is a fix, not a tidy-up. This read `if (previous != today)`, so a
     * clock that stepped *backwards* a day — a television that lost NTP and
     * came back guessing, a child who found the date setting — zeroed
     * `dailyWatchedMs` and handed out a whole second budget, today, in the
     * shipped device-local mode. Rolling forward only costs nothing (a day
     * that really has passed still rolls, once) and it is a prerequisite for
     * any shared count: a device that walked its own day backwards would
     * author ledger cells under yesterday and read today's aggregate as empty.
     */
    private fun rolloverIfNewDay() {
        val previous = prefs.getString("day", null)
        val today = FamilyDay.rollover(
            previous, FamilyDay.compact(FamilyDay.of(System.currentTimeMillis(), zone()))
        )
        if (previous != today) {
            // Archive the finished day before clearing, so trends have history.
            val watched = ownWatchedMs()
            if (previous != null && watched > 0) {
                val history = (prefs.getString("history", "") ?: "")
                    .lines().filter { it.isNotBlank() }
                    .takeLast(59) // keep ~60 days
                prefs.edit()
                    .putString("history", (history + "$previous=${watched / 60_000}").joinToString("\n"))
                    .apply()
            }
            prefs.edit()
                .putString("day", today)
                .putLong("dailyWatchedMs", 0)
                // Yesterday's peers are yesterday's too: the mirror is a sum
                // for one day, and a stale one would quietly spend a new day's
                // budget before the kid touched anything.
                .putLong("peerMs", 0)
                .putLong("sittingWatchedMs", 0)
                .putLong("lockUntil", 0)
                .putLong("bonusMs", 0)
                // Yesterday's grants are yesterday's; the config's copies
                // expire on the phone's next save, and applyGrants ignores
                // any other day, so nothing can put them back here.
                .remove("grants")
                .putLong("windowPassUntil", 0)
                .putLong("breakPassSpent", 0)
                .apply()
        }
    }

    /**
     * Today's allowance in minutes: the daily limit or sessions × length,
     * whichever is smaller, plus any bonus granted today. Null when no limit
     * is set.
     *
     * Public so the settings root can draw "used of budget" from the same
     * numbers [remainingTodayMin] enforces. The root card once derived "used"
     * as total − remaining with a total that ignored the bonus, and read
     * "110 min left today" over "0 of 90 min used" the moment a parent granted
     * twenty minutes.
     *
     * [grants] are the config's for this kid ([Whitelist.grantsFor]); a caller
     * holding the config passes them so a device that has only just synced
     * counts them here and now, not on its next refresh.
     */
    fun dailyBudgetMin(l: Limits, grants: List<Grant> = emptyList()): Int? {
        applyGrants(grants)
        return decide(l, sitting(), spentTodayMs(l), System.currentTimeMillis(), false, 100)
            .today?.let { (it.budgetMs / 60_000L).toInt() }
    }

    /**
     * Minutes counted against this kid's budget today, bonus or not — the same
     * number the enforcement above works from, so no screen can promise time
     * the player will not give.
     */
    fun watchedTodayMin(): Int {
        rolloverIfNewDay()
        return (spentTodayMs(limits()) / 60_000L).toInt()
    }

    /**
     * Minutes left in today's budget under [l] (limits straight from the
     * config, so the who's-watching tiles don't depend on this profile having
     * been active since the last rules push). Null when no budget is set.
     */
    fun remainingTodayMin(l: Limits, grants: List<Grant> = emptyList()): Int? {
        applyGrants(grants)
        val now = System.currentTimeMillis()
        if (ScreenTime.paused(l, now)) return 0
        return decide(l, sitting(), spentTodayMs(l), now, false, 100)
            .today?.let { (it.leftMs / 60_000L).toInt() }
    }

    /** yyyyMMdd → minutes watched, for the trend chart (excludes today). */
    fun history(): List<Pair<String, Int>> =
        (prefs.getString("history", "") ?: "")
            .lines().filter { it.isNotBlank() }
            .mapNotNull { line ->
                val (day, mins) = line.split('=').let {
                    if (it.size == 2) it[0] to it[1].toIntOrNull() else null to null
                }
                if (day != null && mins != null) day to mins else null
            }

    /** Everything the phone's stats screen needs about screen time. */
    data class Snapshot(
        val watchedTodayMin: Int,
        val budgetTodayMin: Int?,
        val bonusTodayMin: Int,
        val sittingWatchedMin: Int,
        val sittingCapMin: Int?,
        val state: String,
        val breakUntil: String?,
        /**
         * What is left of the day, with a parent's pause already applied.
         *
         * Here rather than left to the caller because the caller got it
         * wrong: the parent's kid page subtracted `watchedTodayMin` from
         * `budgetTodayMin` itself, which is the same arithmetic without the
         * one line [remainingTodayMin] has always had — a pause returns 0 —
         * so the card could offer a paused child twenty minutes
         * while every enforcing path refused them. It also truncated both
         * halves before subtracting, where the enforcer subtracts in
         * milliseconds and truncates once: 90 minutes of budget against 44
         * minutes 30 seconds spent read 45 there and 46 here.
         *
         * Null means no rule, never zero, exactly as [budgetTodayMin] does.
         */
        val remainingTodayMin: Int?
    )

    /**
     * [rules] are the limits to read the day under; null means this store's
     * mirror, which is what the player enforces. The parent's card passes the
     * config it just saved instead: the mirror is rewritten after the save, so
     * a card that read it straight after "Turn off watching" showed "Paused
     * until midnight" over "14 min left today".
     */
    fun snapshot(rules: Limits? = null): Snapshot {
        rolloverIfNewDay()
        val l = rules ?: limits()
        val now = System.currentTimeMillis()
        val raw = sitting()
        // Settled, so a lock left from before the break rule was switched off,
        // a break already served or one a pass would lift reads as the next
        // play attempt will find it — not as the keys still hold it.
        val st = ScreenTime.settle(l, raw, now)
        val watched = spentTodayMs(l)
        val d = decide(l, raw, watched, now, false, 100)
        val budget = d.today?.budgetMs
        // In the engine's order, so a break the child is told about comes
        // ahead of the day's end, as it does on the child's own screen.
        val state = when (d.kind) {
            ScreenTime.Kind.PAUSED -> "Paused by parent"
            // The parent's stats screen shows this next to what's playing, so a
            // bedtime that lets a story through has to say so — otherwise it
            // reads as "Bedtime" while the kid is audibly still listening.
            ScreenTime.Kind.WINDOW ->
                d.window?.let { if (it.allowListening) "${it.label} (listening)" else it.label } ?: "Can watch"
            ScreenTime.Kind.BREAK -> "On a break"
            ScreenTime.Kind.OUT_OF_TIME -> "Daily limit reached"
            else -> "Can watch"
        }
        val minutes = todayMinutes(budget, watched, ScreenTime.paused(l, now))
        return Snapshot(
            watchedTodayMin = minutes.watched,
            budgetTodayMin = minutes.budget,
            remainingTodayMin = minutes.remaining,
            // Through the one sum, or the stats screen would count the LAN
            // grants and not the config-carried ones (guard 16).
            bonusTodayMin = (bonusMs() / 60_000).toInt(),
            sittingWatchedMin = (st.sittingMs / 60_000).toInt(),
            sittingCapMin = l.sessionMinutes,
            state = state,
            breakUntil = ScreenTime.breakEndsAt(l, st, now)?.let(::timeOf)
        )
    }

    /**
     * A window that blocks watching right now but lets sound-only playback
     * through, or null — either nothing is blocking, or what blocks isn't
     * waivable this way. An overlapping strict window wins: the stricter rule
     * is the one a parent means when two cover the same minute.
     *
     * Drives the player's switch into listening: what this returns non-null
     * for is exactly what [checkStart] refuses at 100% but allows while
     * listening.
     */
    fun listenOnlyWindow(): TimeWindow? {
        rolloverIfNewDay()
        val l = limits()
        val now = System.currentTimeMillis()
        if (ScreenTime.paused(l, now)) return null
        val w = week(now)
        val strict = ScreenTime.activeWindow(l, windowPassUntil(), now, w, listening = false) ?: return null
        return strict.takeIf { ScreenTime.activeWindow(l, windowPassUntil(), now, w, listening = true) == null }
    }

    /**
     * The household's own clock convention: a 24-hour home reads "19:30", not
     * "7:30pm" — the kid is learning to read the clock on the wall, and this
     * should match it. Spelled by [KidWords.clock], as the You tab's pills
     * are, so a banner and the pill under it name one time one way.
     */
    private fun timeOf(epochMs: Long): String =
        KidWords.clock(week(epochMs).minuteOfDay, android.text.format.DateFormat.is24HourFormat(appContext))
}
