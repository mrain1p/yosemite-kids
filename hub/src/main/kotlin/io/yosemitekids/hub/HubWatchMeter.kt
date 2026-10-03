package io.yosemitekids.hub

import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.ScreenTime
import io.yosemitekids.app.data.UsageLedger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Minutes for a viewer that has no `SessionGuard`: a browser.
 *
 * Every other watcher in this project counts its own time. A television and a
 * tablet run `SessionGuard`, which owns a tally in preferences, is written by
 * the player's own tick, and cannot be reached from outside the app. A page in
 * a child's browser has none of that — and, more to the point, **nothing it
 * could be given could be trusted back.** A number the page reports is a
 * number the page can choose.
 *
 * So the box counts, and the page's only move is to say "I am still here".
 * Three properties follow, and each is the answer to a way of cheating:
 *
 * - **The client sends no time.** [beat] takes who is watching and nothing
 *   else; the elapsed figure is this hub's own clock between two calls it
 *   observed. Guard 51 pins that signature, because a `minutes: Int` parameter
 *   added here in good faith is the whole defence gone.
 * - **Minutes cannot be spent twice.** A beat credits the gap since the
 *   previous beat and then moves the mark, so replaying a request credits
 *   nothing; and the ledger cell is raised by `max`, so a stale write cannot
 *   lower it either.
 * - **Nothing can be rewound.** The credited figure only rises within a day,
 *   the day comes from `Whitelist.homeZone` and never from the caller, and the
 *   cell id is derived here from a per-process salt — a page cannot name
 *   another viewer's cell, let alone a paired device's, because every id it
 *   can reach begins with [UsageLedger.WEB_PREFIX] and device tokens do not.
 *
 * **The hole this cannot close on its own**, stated plainly: a page that stops
 * beating stops being counted. Nothing here can tell "the child closed the
 * laptop" from "the child blocked the heartbeat", and it deliberately assumes
 * the first — crediting an hour to a browser that vanished would take time
 * from a child who was not watching. The answer is the other half of the web
 * player, which is a later round: media stops being served when the beats
 * stop, and the session id comes from the hub's own authenticated session
 * rather than from anything the page hands over. Until that exists this is a
 * counting primitive with no route, on purpose.
 *
 * **It measures the sitting as well as the minutes.** A device keeps its
 * sitting in preferences and moves it on every five-second tick; a kid's
 * browser sitting is kept here, one per kid for the day across every browser
 * they are signed in on, and moved on every beat by the same
 * [ScreenTime.afterTick] — so a tablet takes the break a television takes, and
 * a skipped break is skipped once on the web, as once per device. Per kid and
 * not per browser for the reason the minutes are summed as a group: a child
 * who knows their own password mints a new session at will (a private tab is
 * enough), and a sitting held per session would start every one of them
 * fresh, with the break unarmed and the pass unspent. Each beat
 * reads the rules fresh ([rulesFor]), because a parent may have changed the
 * break since the last one, and takes a grant's lift by id, as a device's
 * `applyGrants` does: a timestamp mark would drop a grant from a phone whose
 * clock is behind this box's. `HubPolicy` reads the sitting back through
 * [sitting] when it decides.
 *
 * In memory only, like [HubSessions] and for the same reason. A restart
 * forgets the mark and mints a new salt, so a browser's minutes land in a new
 * cell — which still counts, because browsers are summed as a group
 * ([HubUsage.minutesFor]). It also forgets the sittings and which breaks were
 * skipped: a fresh sitting, and a pass usable once more that day, which is
 * the lenient direction the minutes already chose. Nothing about a watching
 * session is worth writing to a volume a family backs up.
 *
 * A family with no zone still gets its sitting measured — only a sitting
 * length and a break, the one kind of family that never has a zone stamped,
 * needs no day for either — and no minute is filed, because a minute with no
 * day has no cell to go in.
 */
class HubWatchMeter(
    private val usage: HubUsage,
    /**
     * A kid's sitting rules and today's grant ids, read on every beat —
     * `HubPolicy.sittingRules`. Null measures no sitting: the default, so a
     * caller that only counts minutes needs none.
     */
    private val rulesFor: (kidId: String?) -> SittingRules? = { null },
    /** Passed in so tests need no clock, like every other hub class. */
    private val now: () -> Long = { System.currentTimeMillis() }
) {

    /** What a beat needs to move a sitting: the kid's rules, and today's grants by id. */
    data class SittingRules(val limits: Limits, val grantIds: Set<String>)

    companion object {
        /**
         * The most one beat may credit.
         *
         * A page reporting every minute loses nothing. One that goes quiet for
         * an hour and comes back is credited two minutes, not an hour: the hub
         * saw no evidence of the other fifty-eight, and a laptop lid is the
         * ordinary explanation. It errs toward counting less, which is the
         * direction that hands a child time rather than taking it — the only
         * direction a *measurement* may fail in, since taking time away
         * wrongly is the failure a parent cannot debug.
         */
        const val MAX_GAP_MS = 2 * 60_000L

        /**
         * Live meters kept before the least recently seen is dropped.
         *
         * These are allocated from request data by a box facing a home
         * network, so they are bounded, exactly as `LanServer`'s reads are. A
         * dropped meter costs its holder the fraction of a minute it had not
         * yet credited — never a credited minute, which is in the ledger.
         */
        const val MAX_LIVE = 200

        /** Cell ids are this many hex characters after the prefix. */
        private const val ID_HEX = 12

        /** A meter's day when the family has named no zone: a sitting with no minutes. */
        private const val NO_DAY = ""
    }

    private class Meter(var day: String, var kid: String?) {
        var lastBeatAt = 0L
        var accruedMs = 0L
        var creditedMinutes = 0
    }

    /** Whose sitting, on which day ([NO_DAY] without a zone). */
    private data class SittingKey(val kid: String?, val day: String)

    /**
     * One kid's sitting on the web: a device's four prefs keys, held in
     * memory, with its own mark. The kid's mark and not a browser's, so two
     * tabs beating together move it by the wall clock once, not twice, and a
     * session claimed a minute ago picks it up where the last one left it.
     */
    private class KidSitting(var lastBeatAt: Long, var grantsTaken: Set<String>) {
        var state = ScreenTime.SittingState()
    }

    /**
     * Per process, never persisted, and never derived from anything a caller
     * supplies. It is what makes a cell id unguessable and unforgeable: a page
     * that knows another viewer's session string still cannot compute the id
     * its minutes are filed under, and no id it can reach collides with a
     * device's pairing token.
     */
    private val salt = ByteArray(32).also { SecureRandom().nextBytes(it) }

    /** Insertion-ordered so the oldest is the one evicted at [MAX_LIVE]. */
    private val meters = LinkedHashMap<String, Meter>()

    /** The same, per kid and day. Bounded the same way, though a family has few kids. */
    private val sittings = LinkedHashMap<SittingKey, KidSitting>()

    private val lock = Any()

    /**
     * The ledger cell [clientKey]'s minutes are filed under.
     *
     * Stable for as long as this process lives, so a browser that reloads
     * keeps its cell and its minutes. Public because the caller that decides
     * whether a kid may play needs to name the same viewer this one counts —
     * `HubPolicy.mayPlay(kid, video, viewer = meter.ledgerId(key))`.
     */
    fun ledgerId(clientKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        digest.update(clientKey.toByteArray(Charsets.UTF_8))
        return UsageLedger.WEB_PREFIX +
            digest.digest().take(ID_HEX / 2).joinToString("") { "%02x".format(it) }
    }

    /**
     * "Still watching." Credits the time this hub has observed passing since
     * this browser's previous beat and returns the whole minutes it has been
     * charged for [kidId] today — or **-1** when this hub cannot name a day.
     *
     * -1 means there is no day to file minutes under: `Whitelist.homeZone` is
     * unset. A kid with a window or a daily budget is refused by `HubPolicy`
     * without one, so there are no minutes to file. A kid whose only rule is a
     * sitting length and a break may play, and its sitting is still measured
     * below, but no minute is filed and none is counted against a budget,
     * because there is none.
     *
     * The first beat of a session credits nothing — it plants the mark. That
     * is the honest reading: the hub has watched no time pass yet.
     *
     * The same elapsed time moves the kid's sitting, through
     * [ScreenTime.afterTick], whether or not there is a day to file minutes
     * under — measured from that kid's last beat in any browser, so a session
     * claimed in the middle of a sitting, or of a break, carries it on.
     */
    fun beat(clientKey: String, kidId: String?): Int {
        val day = usage.today()
        // Outside this class's lock: it reads the config, which holds a lock
        // of its own.
        val rules = rulesFor(kidId)
        // No day and no sitting to measure is nothing to keep at all.
        if (day == null && rules?.limits?.let(ScreenTime::measuresSitting) != true) return -1
        val key = day ?: NO_DAY
        val id = ledgerId(clientKey)
        val credited: Int
        synchronized(lock) {
            // The sitting before the meter, and apart from it: it is the
            // kid's whichever browser beats, so a new session's first beat
            // moves it too instead of planting a fresh one.
            if (rules != null) moveSitting(SittingKey(kidId, key), rules)
            var m = meters[id]
            // A new day, or the same browser now watching as a different kid,
            // is a different cell: the accrual restarts rather than carrying
            // one child's minutes onto another's budget.
            if (m == null || m.day != key || m.kid != kidId) {
                m = Meter(key, kidId).also { it.lastBeatAt = now() }
                meters.remove(id)
                meters[id] = m
                while (meters.size > MAX_LIVE) {
                    meters.remove(meters.keys.first())
                }
                return if (day == null) -1 else 0
            }
            // Clamped at both ends. A clock that stepped backwards must credit
            // nothing rather than a negative; a gap longer than MAX_GAP_MS is
            // time this hub did not see pass.
            val elapsed = (now() - m.lastBeatAt).coerceIn(0L, MAX_GAP_MS)
            m.lastBeatAt = now()
            if (day == null) return -1
            m.accruedMs += elapsed
            // Rounded down, so the ledger is never ahead of what was actually
            // watched — the same rule a device's cell follows.
            val whole = (m.accruedMs / 60_000L).toInt()
            if (whole > m.creditedMinutes) m.creditedMinutes = whole
            credited = m.creditedMinutes
        }
        // Outside this class's lock: HubUsage holds its own, and taking one
        // inside the other is how two locks become a deadlock.
        if (credited > 0) usage.recordWeb(kidId, id, credited)
        return credited
    }

    /**
     * Moves [key]'s sitting by the time since that kid's last beat in any
     * browser, through the afterTick a device's tick calls. Clamped as the
     * minutes are, so a sitting picked up after an hour's quiet moves by
     * [MAX_GAP_MS] at most, and a quiet as long as the break has already
     * started it fresh inside afterTick. The caller holds [lock].
     */
    private fun moveSitting(key: SittingKey, rules: SittingRules) {
        val s = sittings[key]
        if (s == null) {
            // Grants already made are not news to a sitting that starts now;
            // only one made after this may lift its break. A new day is a new
            // key, so the sitting restarts as a device's does at its midnight
            // rollover.
            sittings[key] = KidSitting(now(), rules.grantIds)
            while (sittings.size > MAX_LIVE) {
                sittings.remove(sittings.keys.first())
            }
            return
        }
        val elapsed = (now() - s.lastBeatAt).coerceIn(0L, MAX_GAP_MS)
        s.lastBeatAt = now()
        val fresh = rules.grantIds - s.grantsTaken
        if (fresh.isNotEmpty()) {
            s.state = ScreenTime.afterGrant(s.state)
            s.grantsTaken = s.grantsTaken + fresh
        }
        s.state = ScreenTime.afterTick(rules.limits, s.state, elapsed, now()).state
    }

    /**
     * Watched time this hub has seen but not yet written to the ledger.
     *
     * The ledger counts whole minutes, rounded down, so at any instant a
     * child has been watching for up to 59 seconds the box knows about and
     * has not recorded. Ignoring that is what made the countdown round: a
     * child told "1 minute left" watched it say so for a whole minute and
     * then stopped mid-sentence, which is the ending happening TO them
     * rather than one they could see coming.
     *
     * Read-only and derived - it credits nothing, moves no clock and takes
     * the same lock the accrual does, so a countdown can be honest without
     * the ledger ever being ahead of what was actually watched.
     */
    fun unsettledMs(ledgerId: String, kidId: String?): Long = synchronized(lock) {
        val m = meters[ledgerId] ?: return 0L
        if (m.day != usage.today() || m.kid != kidId) return 0L
        (m.accruedMs - m.creditedMinutes * 60_000L).coerceIn(0L, 59_999L)
    }

    /**
     * [kidId]'s browser sitting as `HubPolicy` should judge it, whichever of
     * their browsers is asking: the one their beats have moved today, or a
     * fresh one when this hub has watched none. A session claimed a moment
     * ago therefore meets the break another session armed, before its own
     * first beat. Read-only, under the lock the beats take.
     *
     * A grant in [grantIds] that the sitting has not yet taken lifts its break
     * here at once, without being kept — a child whose parent just granted
     * time may press play before the next beat, and must not be refused for a
     * break the grant already ended. The next beat keeps the lift.
     */
    fun sitting(kidId: String?, grantIds: Set<String>): ScreenTime.SittingState = synchronized(lock) {
        // usage.today() inside the lock, as unsettledMs reads it: meter, then
        // store, never the other way round.
        val s = sittings[SittingKey(kidId, usage.today() ?: NO_DAY)] ?: return ScreenTime.SittingState()
        if ((grantIds - s.grantsTaken).isNotEmpty()) ScreenTime.afterGrant(s.state) else s.state
    }

    /** Live meters, for a test and for a health line. Never a promise about who. */
    fun liveCount(): Int = synchronized(lock) { meters.size }

    /**
     * Is a child watching in a browser right now - a beat inside [MAX_GAP_MS]?
     * What the crawl asks before it takes YouTube's attention: finishing the
     * index an hour later is worth nothing next to a video that stalls.
     */
    fun anyoneWatching(): Boolean = synchronized(lock) {
        val t = now()
        meters.values.any { t - it.lastBeatAt < MAX_GAP_MS }
    }
}
