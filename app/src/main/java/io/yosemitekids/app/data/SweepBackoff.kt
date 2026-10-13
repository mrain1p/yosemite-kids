package io.yosemitekids.app.data

/**
 * How long to wait before sweeping the subnet for a device again.
 *
 * A flat five minutes was written for a phone sweeping while a parent watched
 * a settings screen. The same code now runs from a periodic worker on a TV
 * nobody is looking at, where a device that is simply switched off would cost
 * a full /24 × port-range scan on every tick, for as long as it stays off —
 * unattended, on living-room hardware, forever.
 *
 * Doubling per consecutive miss keeps the first few attempts prompt (a TV
 * rebooting, a router restarting) and lets a genuine absence go quiet.
 *
 * Backing off is close to free, because the common recovery never needs a
 * sweep at all: a device that comes back on the address it left answers
 * `fullStatus` and is found without one. A sweep is only for a device that
 * MOVED while it was away, which is the rare case.
 *
 * Kept pure, and out of [LanClient], so a JVM unit test can state the rule
 * without a Context or a network.
 */
internal object SweepBackoff {
    /** The first wait, and the one a device that was just found gets again. */
    internal const val BASE_MS = 5 * 60_000L

    /**
     * Four sweeps a day for a device that has been off for a week. Long
     * enough to be negligible, short enough that a TV moved to a new subnet
     * and left off overnight is still found the next day without anyone
     * opening settings.
     */
    internal const val MAX_MS = 6 * 60 * 60_000L

    /** [BASE_MS] doubled once per consecutive miss, capped at [MAX_MS]. */
    fun cooldownMs(misses: Int): Long {
        if (misses <= 0) return BASE_MS
        // Shift rather than pow, and clamp the shift itself: 1L shl 64 is a
        // no-op in the JVM (the count is taken mod 64), so a device missed
        // often enough would silently drop back to five minutes.
        val doubled = BASE_MS shl misses.coerceAtMost(20)
        return if (doubled <= 0L || doubled > MAX_MS) MAX_MS else doubled
    }
}
