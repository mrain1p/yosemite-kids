package io.yosemitekids.hub

import io.yosemitekids.app.data.Budget
import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.FamilyDay
import io.yosemitekids.app.data.Grants
import io.yosemitekids.app.data.KidFilter
import io.yosemitekids.app.data.KidHome
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.Remaining
import io.yosemitekids.app.data.ScreenTime
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry

/**
 * "May this child play this video, here, now?" — the hub's whole answer, in
 * one call, for a caller that has no [io.yosemitekids.app.data.SessionGuard].
 *
 * A device answers this for itself and always has. The browser cannot: it
 * holds no config, no verdicts, no ledger and no rules, and everything it
 * could be told it could also be told to ignore. So the box decides, and
 * [mayPlay] re-derives **everything** from what this hub already holds. A page
 * calls exactly this and computes nothing of its own; anything it were allowed
 * to compute would be a rule with two implementations, and the one a child's
 * browser runs is the one nobody can inspect.
 *
 * **Not one rule here is new.** Per-kid visibility is
 * `WhitelistEntry.visibleTo`; a row is `KidFilter` in `:crawl` — the parent's
 * blocks, the minimum length and `Screening.isVisible`, with the overrides of
 * `Whitelist.allowedIdsFor` — the object every phone and television shelf
 * and both player rows run (guard 46); and the minutes are the ledger's.
 * Every clock rule — the pause, the windows with their skips, the sitting and
 * its break, the day's budget (guard 50) — is `ScreenTime.decide` in
 * `:core`, the engine a television runs (guard 84). The sitting it is
 * decided over is this browser's own, kept
 * by [HubWatchMeter] from the beats it watches. It always asks as a viewer
 * that is not listening: a browser has no sound-only mode, so a window marked
 * "Allow listening" blocks it outright, as it blocks a television. A second
 * copy of any of these would not throw and would not log — it would let a
 * video the television hides play on a tablet, and what a parent reports is
 * "the filter does not work", with nothing anywhere to say which of the two
 * answered.
 *
 * **It stops nobody watching anything by itself.** This is a verdict, not an
 * enforcer: the hub cannot reach into a television, and a device's own
 * `SessionGuard` remains the thing that stops a child mid-video (D4). What
 * this exists for is the one viewer that has no such thing.
 *
 * ### Failing closed, and saying why
 *
 * A container's clock is UTC and a family's is not, so this box may read
 * exactly one calendar: the one a parent named in `Whitelist.homeZone` (guard
 * 27). Without it the hub does not know what day it is *here* — and every time
 * rule is about here. It therefore **refuses** a kid who has a bedtime or a
 * budget configured, with [NEEDS_HOME_ZONE], rather than guessing UTC and
 * being thirteen hours wrong for half of every day in Auckland. A kid with no
 * time rules at all is unaffected: there is nothing a day would decide.
 *
 * Refusing is the unusual choice and it is deliberate. The alternative — allow
 * and log — reads as working right up until a bedtime silently stops applying,
 * which is the failure a parent would actually be hurt by; and unlike a device
 * the hub has no honest fallback zone of its own to reach for.
 *
 * Refusing is only honest because the refusal is said and can be cured where
 * the parent is: the console names the refused kids in a banner and on their
 * day bars (`HubWeb`, from `Whitelist.needsHomeZoneFor`, the predicate the
 * refusal asks), and offers the browser's own zone in one click (guard 94).
 */
class HubPolicy(
    private val store: HubStore,
    private val usage: HubUsage,
    private val screening: ScreeningStore,
    /** Public for the kid routes that read the index beside the catalogue (a channel's playlists); the rules stay here. */
    val index: ChannelIndex,
    /**
     * A kid's browser sitting, from the meter that watches their beats —
     * `HubWatchMeter.sitting`, given today's grant ids. One per kid across
     * every browser they are signed in on, not per session, or signing in
     * again would be a fresh sitting. Before [now] so every
     * caller that passes the clock as a trailing lambda still does; defaults
     * to a fresh sitting for a caller that holds no meter, which measures no
     * break.
     */
    private val sittingOf: (kidId: String?, grantIds: Set<String>) -> ScreenTime.SittingState =
        { _, _ -> ScreenTime.SittingState() },
    private val now: () -> Long = { System.currentTimeMillis() }
) {

    /**
     * Why the answer was what it was.
     *
     * [reason] is a stable machine code and [detail] is a sentence for a
     * parent's log — never handed to a child as it stands, because the words a
     * child reads belong with the page that knows their name.
     *
     * The three numbers are what the decision was *reached with*, and they are
     * null exactly when nothing was resolved: no day when the hub could not
     * name one, no minutes and no budget when no budget applied. That is what
     * makes the fail-closed branch checkable — a refusal that had quietly
     * resolved a day anyway would be a hub reading a calendar it may not.
     */
    data class Decision(
        val allowed: Boolean,
        val reason: String,
        val detail: String,
        val day: String? = null,
        val spentMinutes: Int? = null,
        val budgetMinutes: Int? = null,
        /**
         * The day this was decided against, unfused.
         *
         * [budgetMinutes] is base and bonus already added together — and the
         * two halves existed separately, one line above where they were
         * folded, and were thrown away. So nothing this hub emitted could say
         * "forty minutes, and fifteen of them a grown-up gave you", and the
         * parent console had started deriving the bonus for itself in
         * JavaScript against the browser's own clock.
         *
         * Null for exactly the same reasons the three fields above are: no
         * config, no day this hub may name, or no budget set at all. A caller
         * with a bar to draw draws nothing.
         */
        val today: Budget.Today? = null,
        /**
         * Which KidWords sentence a CHILD is given.
         *
         * Defaults to [reason], because for almost every refusal the
         * machine code and the words are one to one. A pause is the
         * exception: the code stays the same for everything that branches
         * on it, and the words have to stop promising tomorrow when there
         * is no tomorrow attached to the pause.
         */
        val sayKey: String = reason,
        /** The window refusing, by its name, for the child's sentence; null for every other reason. */
        val windowLabel: String? = null,
        /**
         * When a window or a break lifts, as a minute of the family's day —
         * what a sentence names, spelled by the page's household
         * (`KidWords.clock`). Null when nothing knows, or no zone was named
         * to read the instant in.
         */
        val reopensAtMinute: Int? = null,
        /**
         * What is left before each rule that could stop watching will, from
         * `ScreenTime.remaining` — on an allowed verdict only. The kid routes
         * take the first of them as the page's next stop, apart from the day.
         */
        val remaining: List<Remaining> = emptyList(),
        /**
         * When a window or a break lifts, as an instant — the same moment as
         * [reopensAtMinute], for a page that wakes itself when it comes
         * (`KidState.untilMillis`, sent as `block.untilSeconds`). Known with
         * or without a zone, because it is the engine's own instant.
         */
        val reopensAt: Long? = null
    )

    companion object {
        const val OK = "ok"
        const val NO_CONFIG = "no-config"
        const val UNKNOWN_VIDEO = "unknown-video"
        const val NOT_FOR_THIS_KID = "not-for-this-kid"
        const val BLOCKED = "blocked"
        const val TOO_SHORT = "too-short"
        const val NOT_SCREENED = "not-screened"

        /**
         * The fail-closed code, and the only one that means "this hub cannot
         * answer" rather than "no". A caller renders it as *set your home
         * timezone*, because that is the single action that fixes it.
         */
        const val NEEDS_HOME_ZONE = "needs-home-zone"
        const val PAUSED = "paused"
        const val WINDOW = "window"
        /** The kid's sitting in the browser reached its cap and its break is running. */
        const val BREAK = "break"
        const val OUT_OF_TIME = "out-of-time"

        /** The longest [notes] is kept without reading the noted channels' rows again. */
        const val NOTES_MS = 60_000L
    }

    /**
     * The whole decision for one kid and one video.
     *
     * [viewer] is the ledger id of whoever is asking — for a browser, the id
     * the watch meter counts its minutes under. It matters only under the
     * default, per-device budget, where it names whose cell to hold against
     * the limit. **A null viewer there falls back to the family's whole
     * total**, which is the strictest reading this box can stand behind: with
     * no way to attribute the minutes, counting none would hand out time the
     * rules never allowed, and inventing time is the one direction a
     * child-safety decision must not fail in. Under a shared budget the viewer
     * is irrelevant — every device counts.
     *
     * The id is never taken from a page: a route derives it from the session
     * it minted, or a browser would simply claim a fresh one each morning.
     */
    fun mayPlay(kidId: String?, videoId: String, viewer: String? = null): Decision {
        val config = runCatching { store.load() }.getOrNull()
            ?: return no(NO_CONFIG, "this hub holds no family config it can read")
        val limits = config.limitsFor(kidId)

        // --- what: the catalogue half, which needs no calendar -----------
        catalogue(config, limits, kidId, videoId)?.let { return it }

        // --- when: the clock half ----------------------------------------
        return timeFor(kidId, viewer)
    }

    /**
     * The clock half of [mayPlay], on its own: pauses, bedtimes, and what is
     * left of today's minutes — for a caller that has no particular video in
     * mind.
     *
     * The browser's home screen needs exactly this. It draws the countdown
     * ("20 minutes left today") before a child has picked anything, and it must
     * be the same answer the play route will give, from the same rules — a page
     * that says *nine minutes* and a hub that refuses at eight is a child being
     * lied to by their own screen.
     *
     * An allowed [Decision] here carries the numbers; a refused one carries the
     * sentence. The catalogue half is deliberately not consulted: a home screen
     * has no video to judge.
     */
    fun timeFor(kidId: String?, viewer: String? = null): Decision {
        val config = runCatching { store.load() }.getOrNull()
            ?: return no(NO_CONFIG, "this hub holds no family config it can read")
        return clock(config, config.limitsFor(kidId), kidId, viewer)
    }

    /**
     * The rules a browser's sitting is measured under, and today's grants by
     * id — what [HubWatchMeter] reads on every beat (`rulesFor`), fresh,
     * because a parent may have changed the break or granted time since the
     * last one. Null when this hub holds no config it can read: then nothing
     * is measured, and [mayPlay] refuses anyway.
     *
     * Today's grants only when the family named a zone; with none there is no
     * day a grant could be for, and the meter takes no grant's lift.
     */
    fun sittingRules(kidId: String?): HubWatchMeter.SittingRules? {
        val config = runCatching { store.load() }.getOrNull() ?: return null
        val day = FamilyDay.zoneOrNull(config.homeZone)?.let { FamilyDay.of(now(), it) }
        return HubWatchMeter.SittingRules(
            config.limitsFor(kidId),
            day?.let { d -> config.grantsFor(kidId, d).mapTo(HashSet()) { it.id } }.orEmpty()
        )
    }

    private fun clock(
        config: Whitelist,
        limits: Limits,
        kidId: String?,
        viewer: String?
    ): Decision {
        val at = now()
        // The one calendar this box may read is the family's (guard 27): a
        // day and a week only when a parent named a zone. Without one the
        // engine refuses a rule that needs a day and still decides a pause
        // and a sitting, which need none — a hub that refused to honour a
        // pause for want of a timezone would be failing OPEN on the strictest
        // rule the app has.
        val zone = FamilyDay.zoneOrNull(config.homeZone)
        val day = zone?.let { FamilyDay.of(at, it) }
        val week = zone?.let { ScreenTime.weekAt(at, it) }

        // Grants ride the config, so a parent's "20 more minutes" reaches this
        // box the same way it reaches a sleeping television — and by the same
        // date-as-text rule, so two faces in two zones agree which taps are
        // today's without agreeing when today started. They add to the day and
        // waive every window for their minutes, from the tap (Grants.passUntil)
        // - a tap this box's clock has not reached yet waives nothing, because
        // its instant is the granting phone's own wall clock.
        val grants = day?.let { config.grantsFor(kidId, it) }.orEmpty()
        val bonus = Budget.bonusMs(0L, grants)
        val pass = Grants.passUntil(grants, at)
        // The kid's browser sitting, as the meter has watched their beats in
        // any browser. No viewer named is not a browser asking, so no sitting
        // to hold against the rules — the minutes still fall back to the
        // family's whole total below.
        val sitting = viewer?.let { sittingOf(kidId, grants.mapTo(HashSet()) { g -> g.id }) }
            ?: ScreenTime.SittingState()
        val spent = day?.let { spentMinutes(kidId, it, limits, viewer) }
        val spentMs = (spent ?: 0) * 60_000L

        // Never listening: a browser has no sound-only mode, so a window
        // marked "Allow listening" blocks it outright, as it blocks a
        // television (guard 84).
        val d = ScreenTime.decide(limits, sitting, spentMs, bonus, pass, at, week, listening = false)
        // Built from the ledger's whole minutes; a caller holding the watch
        // meter adds its unsettled remainder with `copy(spentMs = …)`, which
        // is why nothing here subtracts it.
        val budgetMin = d.today?.let { (it.budgetMs / 60_000L).toInt() }
        // A reopening instant as the minute of the family's day it falls on,
        // which is what a sentence names; nothing without a zone to read it in.
        val reopensAtMinute = d.reopensAt?.let { r -> zone?.let { ScreenTime.weekAt(r, it).minuteOfDay } }

        return when (d.kind) {
            ScreenTime.Kind.PAUSED -> no(
                // The parent's own log line. The child's words come from
                // KidWords.refusal, which the kid routes pick by the same
                // question — a pause with no end must not promise tomorrow.
                PAUSED,
                if (limits.pausedIndefinitely) "a parent has paused watching until they turn it back on"
                else "a parent has paused watching",
                sayKey = if (limits.pausedIndefinitely) "paused-open" else PAUSED
            )
            ScreenTime.Kind.NEEDS_HOME_ZONE -> no(
                NEEDS_HOME_ZONE,
                "this kid has a bedtime or a daily budget and nobody has set the " +
                    "family's home timezone, so this hub cannot tell what day it is here"
            )
            ScreenTime.Kind.WINDOW -> no(
                WINDOW, "${d.window?.label} is on now",
                day = day, windowLabel = d.window?.label, reopensAtMinute = reopensAtMinute, reopensAt = d.reopensAt
            )
            ScreenTime.Kind.BREAK -> no(
                BREAK, "this kid's sitting in the browser reached its limit and its break is running",
                day = day, reopensAtMinute = reopensAtMinute, reopensAt = d.reopensAt
            )
            ScreenTime.Kind.OUT_OF_TIME -> no(
                OUT_OF_TIME, "$spent of $budgetMin minutes used today",
                day = day, spent = spent, budgetMin = budgetMin, today = d.today
            )
            ScreenTime.Kind.OK -> {
                val left = ScreenTime.remaining(limits, sitting, spentMs, bonus, pass, at, week)
                when {
                    week == null -> yes("no rule here needs a day", remaining = left)
                    d.today == null || budgetMin == null || spent == null ->
                        yes("no daily budget is set", day = day, remaining = left)
                    else -> yes(
                        "${budgetMin - spent} minutes left today",
                        day = day, spent = spent, budgetMin = budgetMin, today = d.today, remaining = left
                    )
                }
            }
        }
    }

    /**
     * The rules about *what* — blocks, whose list it is on, how long it is,
     * and whether it has been screened. Null when none of them refuses.
     *
     * Every one is a shared predicate called with what this hub already holds.
     */
    private fun catalogue(
        config: Whitelist,
        limits: Limits,
        kidId: String?,
        videoId: String
    ): Decision? {
        val filter = filterFor(config, limits, kidId)
        // Before the lookup, so a blocked video the index has never seen still
        // answers "blocked" — the parent's ruling, not "unknown".
        if (filter.blocks(videoId)) {
            return no(BLOCKED, "a parent has blocked this video")
        }
        // Visible sources first, so a video that is on two lists is judged on
        // the one this kid can actually see. Only if it is nowhere in those do
        // we look wider, and then only to tell "not yours" from "never heard
        // of it" — two answers a parent needs to be able to tell apart.
        val hit = locate(config.sources.filter { it.visibleTo(kidId) }, videoId)
            ?: return if (locate(config.sources, videoId) != null) {
                no(NOT_FOR_THIS_KID, "this channel is not on this kid's list")
            } else {
                no(UNKNOWN_VIDEO, "this hub has never indexed that video")
            }
        val (_, indexed) = hit
        return rowRefusal(filter.withNotes(notes(config)), indexed)
    }

    /**
     * The one row rule (`KidFilter`) for [kidId], over this hub's verdicts.
     * Built once per question — `blockedIdsFor` and `allowedIdsFor` each walk
     * the config, and once per row would turn a fifty-channel browse into
     * fifty thousand walks. [limits] is what this box resolves for a browser,
     * which is no device: `limitsFor`.
     */
    private fun filterFor(config: Whitelist, limits: Limits, kidId: String?): KidFilter =
        KidFilter.of(config, kidId, limits, screening)

    /**
     * The family's channel notes, one per uploader (`KidFilter.familyNotes`):
     * the rule the phone's screener calls too (DeepCheck.notesByChannelName,
     * over the rows the phone holds), so a verdict minted on either face is
     * current or stale on both as far as their rows agree, and the catalogue
     * queue (HubCatalogue) judges currency with this same map.
     *
     * Each entry's note used to cover the rows it was found on, a playlist's
     * included, so a video on a noted channel and on a parent's playlist had
     * two current notes at once: one verdict could satisfy only one of them,
     * and the browser hid it from whichever shelf the other one drew. A
     * playlist's note now covers nothing, as on the phone.
     *
     * Kept while neither the family's sources nor the index's states have
     * moved, and for at most [NOTES_MS]: it reads every noted channel's rows,
     * and `mayPlay` asks on every media chunk. The time bound is for a
     * channel renamed on YouTube, which moves its rows' uploader name
     * without moving a count.
     */
    fun notes(config: Whitelist): Map<String, String> {
        val at = now()
        val key = config.sources to index.allStates()
        notesMemo?.let { (k, t, map) -> if (k == key && at - t in 0 until NOTES_MS) return map }
        return KidFilter.familyNotes(config, index::loadSource).also { notesMemo = Triple(key, at, it) }
    }

    @Volatile
    private var notesMemo: Triple<Pair<List<WhitelistEntry>, Map<String, ChannelIndex.SourceState>>, Long, Map<String, String>>? =
        null

    /**
     * A row's refusal as this hub's reason code: `KidFilter`'s three answers,
     * each kept apart, because a parent's log has to tell "blocked" from "too
     * short" from "not screened yet". Null when the row may be shown.
     */
    private fun rowRefusal(filter: KidFilter, indexed: ChannelIndex.IndexedVideo): Decision? =
        when (filter.refusal(indexed)) {
            null -> null
            KidFilter.Refusal.BLOCKED -> no(BLOCKED, "a parent has blocked this video")
            KidFilter.Refusal.TOO_SHORT -> no(TOO_SHORT, "shorter than this kid's minimum video length")
            KidFilter.Refusal.NOT_SCREENED -> no(NOT_SCREENED, "screening has not cleared this video for this kid")
        }

    /**
     * One channel a kid may see, the rows on it that survived every catalogue
     * rule, and where it stands for this kid ([KidHome.standing], the phone's
     * rule too): whether it is listed, still settling, or gone because every
     * row is ruled out. Pass [standing] by name; it defaults so a caller that
     * only wants rows need not say it.
     */
    data class VisibleSource(
        val entry: WhitelistEntry,
        val videos: List<ChannelIndex.IndexedVideo>,
        val standing: KidHome.Standing = KidHome.Standing.SHOWN
    )

    /**
     * Everything [kidId] may browse: their visible channels, each with the rows
     * that would pass [mayPlay]'s catalogue half.
     *
     * **The browse answer and the play answer are the same rules.** A shelf
     * built from a looser filter is a child tapping a card and being told no,
     * which is the worst of both — they saw it, and they cannot have it. So
     * this walks the identical predicates: `visibleTo`, then `KidFilter`'s
     * blocks, minimum length and `Screening.isVisible` — the object every
     * phone shelf and both player rows run, so the browser's shelves are the
     * television's rule over the whole index.
     *
     * What it deliberately does **not** apply is the clock. Bedtime and a spent
     * budget stop *playing*, not browsing, and a home screen that emptied
     * itself at seven o'clock would read as broken rather than as bedtime — the
     * page says the sentence instead, from [mayPlay]'s reason when a card is
     * actually pressed.
     */
    fun catalogueFor(kidId: String?): List<VisibleSource> {
        val config = runCatching { store.load() }.getOrNull() ?: return emptyList()
        val filter = filterFor(config, config.limitsFor(kidId), kidId).withNotes(notes(config))
        return config.sources.filter { it.visibleTo(kidId) }.map { entry ->
            val all = index.loadSource(entry.id)
            // One verdict per row: the passing ones are the shelf, the ones
            // waiting on screening say whether an all-refused channel is
            // still settling or gone.
            val verdicts = all.map { it to filter.refusal(it) }
            val passing = verdicts.filter { it.second == null }.map { it.first }
            VisibleSource(
                entry,
                passing,
                standing = KidHome.standing(
                    fetched = all.isNotEmpty() || index.state(entry.id) != null,
                    total = all.size,
                    passing = passing.size,
                    held = verdicts.count { it.second == KidFilter.Refusal.NOT_SCREENED }
                )
            )
        }
    }

    /** The whitelisted source [videoId] was indexed under, and the row itself. */
    private fun locate(
        sources: List<WhitelistEntry>,
        videoId: String
    ): Pair<WhitelistEntry, ChannelIndex.IndexedVideo>? {
        sources.forEach { src ->
            index.loadSource(src.id).firstOrNull { it.videoId == videoId }?.let { return src to it }
        }
        return null
    }

    /**
     * Minutes counted against this kid's budget: every device under a shared
     * budget, and one viewer's own cell under the default one.
     *
     * `Limits.sharesBudget` and not a test against a value, so a scope this
     * build has never heard of behaves as the family's devices already do
     * (guard 49).
     */
    private fun spentMinutes(kidId: String?, day: String, limits: Limits, viewer: String?): Int =
        if (limits.sharesBudget || viewer == null) usage.minutesFor(kidId, day)
        else usage.minutesFor(kidId, day, viewer)

    private fun no(
        reason: String,
        detail: String,
        day: String? = null,
        spent: Int? = null,
        budgetMin: Int? = null,
        today: Budget.Today? = null,
        sayKey: String = reason,
        windowLabel: String? = null,
        reopensAtMinute: Int? = null,
        reopensAt: Long? = null
    ) = Decision(false, reason, detail, day, spent, budgetMin, today, sayKey, windowLabel, reopensAtMinute, reopensAt = reopensAt)

    private fun yes(
        detail: String,
        day: String? = null,
        spent: Int? = null,
        budgetMin: Int? = null,
        today: Budget.Today? = null,
        remaining: List<Remaining> = emptyList()
    ) = Decision(true, OK, detail, day, spent, budgetMin, today, remaining = remaining)
}
