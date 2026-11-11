package io.yosemitekids.app.data

/**
 * Attempts counted in a sliding window: at most [max] inside any [windowMs],
 * the one shape every door in this product counts attempts with (guard 109).
 *
 * Six throttles grew in three shapes: the hub's plain window (enrolment, the
 * kid's claim, posters per browser), the admin sign-in's own escalating copy
 * of it, and two maps in the device's LAN server that remembered one time per
 * caller address and threw the whole table away at 256 - the only two with no
 * test. This class is all of them, with the differences as options:
 *
 * - **Escalation** ([maxWindowMs] above [windowMs]): each time the window
 *   fills, the next fill is remembered twice as long, up to the cap. The admin
 *   sign-in uses it, because behind it is a password a parent chose and a
 *   slow grind is worth a longer sentence. Recording on a window that is
 *   already full does nothing: a caller hammering a refused door must not
 *   escalate itself to the cap in seconds, since the escalation answers a slow
 *   grind and the fast one is already refused. [reset] forgets the hits and
 *   the escalation together - the guesser was not the parent.
 * - **Keys** ([maxKeys] above 1): one window per key - per caller address on
 *   the device, per claimed browser for posters. The table is bounded: a new
 *   key on a full table drops the quiet keys first (no live hits, no
 *   escalation), and clears the table if every key is still busy.
 *
 * **The flood policy.** On a LAN the caller picks their own source address, so
 * per-address counting is a courtesy - it keeps one chatty peer from holding
 * up another - and never the defence. A flood of invented addresses resets
 * every caller's window when the table clears, exactly as the maps it
 * replaced did. What actually stands in front of an unauthenticated route is
 * the origin and content-type check, and a global window where a burst must
 * stop (enrolment, the kid's claim, the admin sign-in).
 *
 * **[GuessLock] is the other shape, on purpose.** It counts wrong answers to a
 * guessable secret, per key, until a right one, and the right answer is what
 * clears it. This counts attempts, right or wrong, in time.
 *
 * In `:core`, with no clock: the time is a parameter on every call, so a test
 * drives the window and the doubling without sleeping, and `scripts/check.*`
 * keeps it on the clockless list.
 */
class RateWindow(
    private val max: Int,
    private val windowMs: Long,
    private val maxWindowMs: Long = windowMs,
    private val maxKeys: Int = 1
) {

    private class Slot {
        val hits = ArrayDeque<Long>()   // when, oldest first
        var fills = 0                   // times this window filled since the last reset
    }

    private val slots = HashMap<String, Slot>()

    /** Whether an attempt by [key] would be allowed now. Looks; never counts. */
    @Synchronized
    fun allows(key: String, now: Long): Boolean {
        val slot = slots[key] ?: return true
        prune(slot, now)
        return slot.hits.size < max
    }

    /**
     * Counts an attempt by [key]. Does nothing on a full window, so a refused
     * caller can neither deepen nor lengthen the wait.
     */
    @Synchronized
    fun record(key: String, now: Long) {
        val slot = slotFor(key, now)
        prune(slot, now)
        if (slot.hits.size >= max) return
        slot.hits.addLast(now)
        if (slot.hits.size >= max) slot.fills++
    }

    /** Check and count in one step: true, and counted, when [key] may go now. */
    @Synchronized
    fun allow(key: String, now: Long): Boolean {
        if (!allows(key, now)) return false
        record(key, now)
        return true
    }

    /** Seconds until [key] may try again, never 0 while it is shut; 0 when open. */
    @Synchronized
    fun retryAfterSeconds(key: String, now: Long): Long {
        val slot = slots[key] ?: return 0
        prune(slot, now)
        if (slot.hits.size < max) return 0
        val oldest = slot.hits.firstOrNull() ?: return 0
        return ((oldest + windowOf(slot) - now) / 1000).coerceAtLeast(1)
    }

    /** Forgets [key]'s hits and its escalation. */
    @Synchronized
    fun reset(key: String) {
        slots.remove(key)
    }

    /** How many keys the table holds now; bounded by maxKeys. */
    @Synchronized
    fun keyCount(): Int = slots.size

    fun allows(now: Long): Boolean = allows(GLOBAL, now)
    fun record(now: Long) = record(GLOBAL, now)
    fun allow(now: Long): Boolean = allow(GLOBAL, now)
    fun retryAfterSeconds(now: Long): Long = retryAfterSeconds(GLOBAL, now)
    fun reset() = reset(GLOBAL)

    /**
     * How long a slot remembers its hits, and therefore how long it stays
     * shut: the base window, then doubling with each fill after the first, up
     * to [maxWindowMs].
     */
    private fun windowOf(slot: Slot): Long =
        if (slot.fills <= 0) windowMs
        else minOf(windowMs shl (slot.fills - 1).coerceAtMost(20), maxWindowMs)

    private fun prune(slot: Slot, now: Long) {
        val window = windowOf(slot)
        while (slot.hits.isNotEmpty() && slot.hits.first() + window <= now) slot.hits.removeFirst()
    }

    private fun slotFor(key: String, now: Long): Slot {
        slots[key]?.let { return it }
        if (slots.size >= maxKeys) {
            // Quiet keys go first; if every key is still busy, the table
            // clears (see the flood policy in the class KDoc).
            slots.values.forEach { prune(it, now) }
            slots.values.removeAll { it.hits.isEmpty() && (it.fills <= 0 || maxWindowMs <= windowMs) }
            if (slots.size >= maxKeys) slots.clear()
        }
        return Slot().also { slots[key] = it }
    }

    private companion object {
        /** The one key of a window that counts everybody together. */
        const val GLOBAL = ""
    }
}
