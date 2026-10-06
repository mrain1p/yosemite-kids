package io.yosemitekids.app.data

import java.time.ZoneId

/**
 * Which rule a remaining figure belongs to — and therefore which clock it
 * counts down on.
 *
 * This distinction is the whole reason the app's chrome can show a *live*
 * number without asking `SessionGuard` again every second. Budget and
 * sitting remainders have already been divided by the source's drain rate by
 * the time they leave [ScreenTime.remaining], so they fall one millisecond
 * per millisecond **of playback** and not at all while nothing is playing. A
 * blocked window is a stretch of the clock on the wall: bedtime arrives
 * whether the kid is watching, paused, or reading the You page — and paused
 * is exactly when a kid is most likely to be looking at the number.
 */
enum class LimitKind {
    /**
     * Today's budget: [Budget.dayMs] (the daily limit or sittings × length,
     * whichever is smaller), plus grants.
     */
    BUDGET,
    /** The sitting cap before a break is forced. */
    SITTING,
    /** A blocked window (bedtime, school hours) closing in. */
    WINDOW,
    /** A parent's timeout: nothing is left, and nothing will give it back today. */
    PAUSED;

    /**
     * True when this number falls on the wall clock rather than on playback.
     *
     * An exhaustive `when` on purpose: adding a kind and forgetting to say
     * which clock it runs on would silently freeze it in the chrome, which is
     * the failure this whole type exists to prevent. This way it does not
     * compile.
     */
    val onWallClock: Boolean
        get() = when (this) {
            WINDOW, PAUSED -> true
            BUDGET, SITTING -> false
        }
}

/**
 * One rule's wall-clock milliseconds left, and the clock it counts on.
 *
 * [label] is the window's own name, as the parent typed it, and is set only
 * on [LimitKind.WINDOW]: the pill says "20 min till bedtime", and a window
 * candidate that forgot whose window it was could only say "today" — the
 * wrong clock, on the one screen a child reads it from.
 */
data class Remaining(val ms: Long, val kind: LimitKind, val label: String? = null)

/**
 * On a tie, the clock that ends the day is the truer name: a sitting and a
 * budget that run out in the same minute are the day running out, and "this
 * sitting" would promise a break that never comes.
 */
private val TIE = listOf(LimitKind.PAUSED, LimitKind.BUDGET, LimitKind.WINDOW, LimitKind.SITTING)

/**
 * The rule that will stop watching first — the one the pill names. Null when
 * no rule applies.
 *
 * In `:core` because three faces ask it: the phone's pill and the
 * television's rail card through [interpolateRemaining], and the hub's `stop`
 * for the browser. Each choosing its own minimum is how a television says
 * "today" while the tablet beside it says "this sitting".
 */
fun bindingRemaining(reads: List<Remaining>): Remaining? =
    reads.minWithOrNull(compareBy<Remaining>({ it.ms }, { TIE.indexOf(it.kind) }))

/**
 * What the chrome should be showing [sinceMs] after [reads] were taken, of
 * which [playedMs] was spent actually playing — the binding rule, aged, with
 * its clock and its window's name. Null when no rule applies — and null means
 * the pill is **hidden**, never a placeholder.
 *
 * Pure, and deliberately so: it is the one piece of this that runs every
 * second, and it has to be provable without a device. Re-reading
 * `SessionGuard.remainingAll` (which is [ScreenTime.remaining] over prefs) at
 * 1 Hz instead is not merely wasteful — it calls `rolloverIfNewDay()`, which
 * *writes* to preferences.
 *
 * Every candidate is carried, not just the binding one, and each is aged on
 * its own clock before the minimum is taken. Ageing only the binding
 * candidate would be wrong in the ordinary case: with twelve budget-minutes
 * left and bedtime thirteen minutes away the budget binds, but three minutes
 * of staring at the You page later bedtime is ten away and the budget is
 * still twelve. The switch between them happens here, between reads — and
 * so does the switch of NAME, which is why each candidate is aged with
 * `copy` and keeps its label.
 */
fun interpolateRemaining(reads: List<Remaining>, sinceMs: Long, playedMs: Long = 0L): Remaining? {
    if (reads.isEmpty()) return null
    // Clamped rather than trusted: a wall clock that steps backwards must not
    // hand the kid time back, and no more of an interval can be spent playing
    // than the interval itself lasted.
    val since = sinceMs.coerceAtLeast(0L)
    val played = playedMs.coerceIn(0L, since)
    return bindingRemaining(reads.map { r ->
        r.copy(ms = (r.ms - if (r.kind.onWallClock) since else played).coerceAtLeast(0L))
    })
}

/** [interpolateRemaining]'s number alone, for a caller that draws no clock name. */
fun interpolateRemainingMs(reads: List<Remaining>, sinceMs: Long, playedMs: Long = 0L): Long? =
    interpolateRemaining(reads, sinceMs, playedMs)?.ms

/**
 * The screen-time rules, decided once for every face.
 *
 * ### Why this is one object
 *
 * For a season there were two engines. `SessionGuard` decided for a
 * television and a phone — the pause, blocked windows with their skips and
 * "Allow listening", the sitting and its forced break, the one-time "skip the
 * next break", the day — while `HubPolicy` decided for a browser from the
 * pause, the *raw* window list and the day, and stopped there. Nothing said
 * the second was a subset: a child with 30-minute sittings and a break was
 * stopped at 30 on the television and watched 90 straight on the tablet, and
 * a skipped bedtime was skipped on one screen only. Every rule now lives here
 * and both enforcers call it; guard 84 holds the two callers to it.
 *
 * ### Pure, with the clock passed in
 *
 * Like [Budget] and `ConfigMerge`, this reads no clock (the clockless list at
 * the top of the gate). The instant arrives as `now` and the calendar as a
 * [Week], because the two faces do not have the same one: a device has its
 * own zone and a container has none it may believe (guard 27). A null [Week]
 * is the hub saying "I do not know what day it is here", and [decide]
 * answers that exactly as `HubPolicy` always has — a rule that needs a day
 * fails closed, and a sitting, which needs none, is decided anyway.
 *
 * ### What it does not hold
 *
 * State. The sitting is a [SittingState], and whoever calls owns it:
 * `SessionGuard` keeps a device's in preferences, `HubWatchMeter` keeps one
 * per browser in memory. Every function takes a state and hands one back, and
 * nothing here remembers anything between calls.
 *
 * And words. A [Decision] carries a [Kind] whose [Kind.code] is the hub's
 * reason string, the window, and when it reopens; the sentence a child reads
 * is `KidWords.refusal`'s, on every face. Guard 51 holds this file to that as
 * it holds `SessionGuard`: the engine decides and never speaks.
 */
object ScreenTime {

    private const val MIN = 60_000L

    /**
     * What a [decide] came to, in the order the rules are asked.
     *
     * [code] is `HubPolicy`'s reason string and `KidWords.refusal`'s key, one
     * spelling for both, so a refusal decided here is said in the same words
     * on the television and in the browser.
     */
    enum class Kind(val code: String) {
        OK("ok"),
        PAUSED("paused"),
        /** No calendar, and a rule that needs one: the hub's fail-closed answer. */
        NEEDS_HOME_ZONE("needs-home-zone"),
        WINDOW("window"),
        BREAK("break"),
        OUT_OF_TIME("out-of-time")
    }

    /**
     * One screen's sitting: what the break rule remembers between two looks.
     *
     * The four numbers `SessionGuard` has always kept in preferences
     * (`sittingWatchedMs`, `lastWatchAt`, `lockUntil`, `breakPassSpent`),
     * now a value both faces can hold. Zero means "never" throughout, as the
     * preference defaults always have.
     */
    data class SittingState(
        /** Watching since the sitting began, in post-multiplier playback milliseconds. */
        val sittingMs: Long = 0L,
        /** The instant of the last tick or beat that watched. */
        val lastWatchAt: Long = 0L,
        /** When the forced break armed at the cap ends; 0 when none is armed. */
        val lockUntil: Long = 0L,
        /**
         * The [Limits.breakPassUntilMillis] this screen has already spent. The
         * pass is its own deadline, so writing it here is what makes one pass
         * cover one break per screen and never a second.
         */
        val breakPassSpentAt: Long = 0L
    )

    /**
     * A moment in the family's week, in the pair `TimeWindows` works in: the
     * day of the week, Sunday = 1, and the minute of the day.
     *
     * A parameter rather than a reading for [Budget]'s reason: the hub may only
     * compute one from the zone a family named, and a device computes it from
     * its own. [weekAt] is the one conversion.
     */
    data class Week(val dayOfWeek: Int, val minuteOfDay: Int)

    /**
     * The verdict, the state to keep, and what a sentence needs.
     *
     * [state] is the sitting after the rules were applied: a served break
     * cleared, a pass spent over a running break, a fresh sitting after a gap.
     * A caller making an *attempt* keeps it; a caller only *looking* (a
     * banner, the hub's verdict) throws it away. A pause and a window return
     * the input untouched, so neither ever spends a pass.
     *
     * [today] is the day's arithmetic whatever the verdict — computed before
     * any rule refuses, because a countdown drawn beside a bedtime is still
     * the day's. Null with no calendar or no budget.
     */
    data class Decision(
        val kind: Kind,
        val state: SittingState,
        /** The window refusing, for its label. */
        val window: TimeWindow? = null,
        /**
         * When the refusal lifts, as an instant: the end of the chain of
         * windows for [Kind.WINDOW], the break's end for [Kind.BREAK]. Null
         * when nothing knows, which a sentence must then not pretend to.
         */
        val reopensAt: Long? = null,
        val today: Budget.Today? = null
    ) {
        val allowed: Boolean get() = kind == Kind.OK
    }

    /** What a tick or a beat did to the sitting, and whether it armed a break just now. */
    data class Tick(val state: SittingState, val armed: Boolean)

    /** [epochMillis] in [zone], as the [Week] the rules are asked in. */
    fun weekAt(epochMillis: Long, zone: ZoneId): Week =
        FamilyDay.clockAt(epochMillis, zone).let { (day, minute) -> Week(day, minute) }

    /**
     * A parent's timeout in force. Asked ahead of every other rule and waived
     * by nothing — not a grant, not a skipped bedtime — so a pause never
     * spends a pass.
     */
    fun paused(l: Limits, now: Long): Boolean = now < (l.pausedUntilMillis ?: 0L)

    /**
     * The windows still in force: a parent's skip takes one out for its
     * occurrence ([TimeWindow.passUntilMillis]), and while [listening] (sound
     * only, screen off) the ones marked "Allow listening" let it through.
     * Only a phone ever asks with [listening]; a television and a browser
     * have no sound-only mode, so an "Allow listening" window blocks them
     * outright.
     */
    fun liveWindows(l: Limits, now: Long, listening: Boolean): List<TimeWindow> =
        l.windows.filter { now >= (it.passUntilMillis ?: 0L) && !(listening && it.allowListening) }

    /**
     * The window blocking playback at [week], or null. A grant's pass
     * ([windowPassUntil], from `Grants.extendPass`) waives every window for
     * the minutes it bought: a parent handing out twenty more minutes at
     * 19:40 means them, not "except bedtime".
     */
    fun activeWindow(l: Limits, windowPassUntil: Long, now: Long, week: Week, listening: Boolean): TimeWindow? =
        if (now < windowPassUntil) null
        else TimeWindows.activeAt(liveWindows(l, now, listening), week.dayOfWeek, week.minuteOfDay)

    /**
     * The parent's "skip the next break", still unspent on this screen. One
     * break per screen: the first it waives writes the pass's own deadline
     * into [SittingState.breakPassSpentAt]. It lapses at midnight by itself.
     */
    fun breakPassActive(l: Limits, state: SittingState, now: Long): Boolean {
        val pass = l.breakPassUntilMillis ?: return false
        return now < pass && state.breakPassSpentAt != pass
    }

    /**
     * When the armed break ends, or null when none is running.
     *
     * The earlier of the armed deadline and the last watch plus the break as
     * the rules say it *now*. So a break a parent shortens mid-break ends at
     * the new length (the lock was armed at the old one), and one they
     * lengthen keeps the old end — the new length applies from the next
     * break, which is the lenient reading of a rule changed while a child was
     * already waiting. With the break rule off there is no break at all.
     */
    fun breakEndsAt(l: Limits, state: SittingState, now: Long): Long? {
        val breakMs = l.breakMinutes?.let { it * MIN } ?: return null
        if (state.lockUntil == 0L) return null
        val end = if (state.lastWatchAt > 0L) minOf(state.lockUntil, state.lastWatchAt + breakMs) else state.lockUntil
        return end.takeIf { now < it }
    }

    /**
     * The sitting as the rules see it at [now], before anything is decided.
     *
     * What `SessionGuard.checkStart` did in place, now explicit and shared, in
     * three places more lenient than before:
     *  - **the break rule off** clears an armed lock and the sitting — the
     *    parent did that to end a lockout, so it ends now, not at midnight —
     *    and keeps the sitting at zero through play, or a rule switched back
     *    on would spring an instant lock;
     *  - **a break served** is a fresh sitting. It already was through the gap
     *    below, unless the break was lengthened mid-break, which then re-armed
     *    the moment play resumed;
     *  - **a break shortened** mid-break ends at the new length ([breakEndsAt]).
     *
     * A running break with an unspent pass is lifted here, and the pass spent:
     * the break running is the one the parent is looking at. Then a gap of
     * the break's length since the last watch starts a fresh sitting, nothing
     * lost — the same rest a forced break would have imposed.
     */
    fun settle(l: Limits, state: SittingState, now: Long): SittingState {
        val breakMs = l.breakMinutes?.let { it * MIN }
            ?: return if (state.lockUntil != 0L || state.sittingMs != 0L) state.copy(lockUntil = 0L, sittingMs = 0L) else state
        var s = state
        if (s.lockUntil != 0L) {
            if (breakEndsAt(l, s, now) == null) {
                s = s.copy(lockUntil = 0L, sittingMs = 0L)
            } else if (breakPassActive(l, s, now)) {
                s = s.copy(lockUntil = 0L, sittingMs = 0L, breakPassSpentAt = l.breakPassUntilMillis ?: 0L)
            }
        }
        if (s.lockUntil == 0L && s.lastWatchAt > 0L && now - s.lastWatchAt >= breakMs && s.sittingMs != 0L) {
            s = s.copy(sittingMs = 0L)
        }
        return s
    }

    /**
     * A grant's effect on the sitting: the break lock ends and a fresh sitting
     * starts. The window pass and the minutes are the caller's — a device
     * starts the pass when it hears the grant, the hub from the tap
     * (`Grants.extendPass`, `Grants.passUntil`).
     */
    fun afterGrant(state: SittingState): SittingState = state.copy(lockUntil = 0L, sittingMs = 0L)

    /**
     * Whether [l] measures a sitting at all: a length to cap it and a break to
     * force. Without both there is nothing to arm, and a meter with no day
     * has nothing else to keep.
     */
    fun measuresSitting(l: Limits): Boolean = l.sessionMinutes != null && l.breakMinutes != null

    /**
     * May watching start or go on at [now]? The rules in `SessionGuard`'s
     * order, which is the order that matters:
     *
     * 1. **the pause** — first, waived by nothing, and spending nothing;
     * 2. **no calendar** ([week] null) with a window or a budget configured —
     *    refused, never guessed; a sitting needs no day and goes on below;
     * 3. **a blocked window**, honouring each window's skip, "Allow listening"
     *    while [listening], and a grant's pass ([windowPassUntil]). Before the
     *    break, so a window opening mid-sitting stops play without spending a
     *    pass the parent meant for a break;
     * 4. **the break**, after [settle];
     * 5. **the day's budget** — skipped at [multiplierPercent] 0, a FREE
     *    source, which still meets every rule above. After the break, so a
     *    break that is running is the sentence a child reads, and the day's
     *    end the one after it is served.
     *
     * [spentMs] is whoever owns the counter's sum (a device's live tally and
     * its peers' mirror, the hub's ledger), and [bonusMs] its grants: each
     * face owns a different counter, and the rule is the same.
     */
    fun decide(
        l: Limits,
        state: SittingState,
        spentMs: Long,
        bonusMs: Long,
        windowPassUntil: Long,
        now: Long,
        week: Week?,
        listening: Boolean = false,
        multiplierPercent: Int = 100
    ): Decision {
        val budget = week?.let { Budget.dayMs(l, Budget.isWeekend(it.dayOfWeek), bonusMs) }
        val today = budget?.let { Budget.Today(baseMs = it - bonusMs, bonusMs = bonusMs, spentMs = spentMs.coerceAtLeast(0L)) }

        if (paused(l, now)) return Decision(Kind.PAUSED, state, today = today)
        if (week == null) {
            // Budget.dayMatters, the predicate the console's banner asks
            // (Whitelist.needsHomeZoneFor), so the kid it names is this kid.
            if (Budget.dayMatters(l)) return Decision(Kind.NEEDS_HOME_ZONE, state)
        } else {
            activeWindow(l, windowPassUntil, now, week, listening)?.let { w ->
                // From the chain of windows rather than this one's own end:
                // school hours ending where homework begins is one wait, and
                // promising the first end would be taken back a minute later.
                val reopens = TimeWindows.blockedForMin(liveWindows(l, now, listening), week.dayOfWeek, week.minuteOfDay)
                return Decision(Kind.WINDOW, state, w, reopens?.let { now + it * MIN }, today)
            }
        }

        val s = settle(l, state, now)
        breakEndsAt(l, s, now)?.let { end -> return Decision(Kind.BREAK, s, reopensAt = end, today = today) }
        if (multiplierPercent > 0 && budget != null && spentMs >= budget) {
            return Decision(Kind.OUT_OF_TIME, s, today = today)
        }
        return Decision(Kind.OK, s, today = today)
    }

    /**
     * The sitting after [deltaMs] more of watching at [now]: a sitting's
     * arithmetic and nothing else. The caller has already asked [decide]
     * whether watching may go on — the pause and a window before counting,
     * the budget after — so out-of-time still wins over a break that lands
     * on the same tick.
     *
     * A running break accrues nothing and does not move the last watch: an
     * old page still beating through a break is not a sitting. At the cap an
     * unspent pass waives the break once and starts a fresh sitting; with no
     * pass the break arms for its configured length, and [Tick.armed] says it
     * did so now.
     */
    fun afterTick(l: Limits, state: SittingState, deltaMs: Long, now: Long): Tick {
        val s = settle(l, state, now)
        if (breakEndsAt(l, s, now) != null) return Tick(s, false)
        val next = s.copy(sittingMs = s.sittingMs + deltaMs.coerceAtLeast(0L), lastWatchAt = now)
        val breakMs = l.breakMinutes?.let { it * MIN } ?: return Tick(next, false)
        val capMs = l.sessionMinutes?.let { it * MIN } ?: return Tick(next, false)
        if (next.sittingMs < capMs) return Tick(next, false)
        if (breakPassActive(l, next, now)) {
            return Tick(next.copy(sittingMs = 0L, breakPassSpentAt = l.breakPassUntilMillis ?: 0L), false)
        }
        return Tick(next.copy(lockUntil = now + breakMs), true)
    }

    /**
     * Wall-clock milliseconds left before each rule that could stop playback
     * will, one entry per rule: the shape the chrome needs, because "hold the
     * number while nothing plays" is right for the budget and wrong for
     * bedtime ([interpolateRemainingMs]).
     *
     * Budget and sitting remainders go through the drain rate (at 50, ten
     * budget-minutes last twenty real ones; at 0 they never run out); a window
     * is clock time and never scales. The sitting counts only while it can
     * actually lock — a break set, and no unspent pass waiting to waive it —
     * and through [settle], so a break fully served reads as a fresh sitting
     * rather than "less than a minute". Inside a window only a grant keeps
     * playback alive, and only for the minutes it bought.
     *
     * Drives the kid's "5 minutes left" warning, so it never says more time
     * than [decide] will allow.
     */
    fun remaining(
        l: Limits,
        state: SittingState,
        spentMs: Long,
        bonusMs: Long,
        windowPassUntil: Long,
        now: Long,
        week: Week?,
        listening: Boolean = false,
        multiplierPercent: Int = 100
    ): List<Remaining> {
        // A parent timeout is the whole answer: no other rule can give time
        // back while it stands, and nothing about it ticks.
        if (paused(l, now)) return listOf(Remaining(0L, LimitKind.PAUSED))
        val s = settle(l, state, now)
        val out = mutableListOf<Remaining>()
        if (multiplierPercent > 0) {
            week?.let { Budget.dayMs(l, Budget.isWeekend(it.dayOfWeek), bonusMs) }?.let { budget ->
                out += Remaining((budget - spentMs).coerceAtLeast(0L) * 100 / multiplierPercent, LimitKind.BUDGET)
            }
            val capMin = l.sessionMinutes
            if (l.breakMinutes != null && capMin != null && !breakPassActive(l, s, now)) {
                out += Remaining((capMin * MIN - s.sittingMs).coerceAtLeast(0L) * 100 / multiplierPercent, LimitKind.SITTING)
            }
        }
        if (week != null) {
            val live = liveWindows(l, now, listening)
            if (live.isNotEmpty()) {
                // The window's own name rides with it, so the pill can say
                // whose clock this is ("till bedtime") rather than "today".
                val active = TimeWindows.activeAt(live, week.dayOfWeek, week.minuteOfDay)
                val next = if (active != null) {
                    Remaining((windowPassUntil - now).coerceAtLeast(0L), LimitKind.WINDOW, active.label)
                } else {
                    TimeWindows.nextStart(live, week.dayOfWeek, week.minuteOfDay)
                        ?.let { (w, m) -> Remaining(m * MIN, LimitKind.WINDOW, w.label) }
                }
                next?.let { out += it }
            }
        }
        return out
    }
}
