package io.yosemitekids.app.data

import org.json.JSONObject

/**
 * Wrong guesses at a credential, counted per key, and the door they close.
 *
 * Three doors in this product take something a sibling can guess, and until
 * this class only one of them counted: the hub's `/kid/claim` closed a kid's
 * door after five wrong passwords, while the device's who's-watching picker
 * took the four-arrow PIN (625 combinations) and the same password as fast as
 * a thumb could press, and the parent PIN gate took its ten thousand with no
 * pause at all. A throttle on one door of a pair is a throttle on neither, so
 * every door now counts with this one lock (guard 83):
 *
 * - the hub's `/kid/claim {kid, password}`, per kid, in memory;
 * - the device picker, per kid, the direction PIN and the typed password
 *   counted **together** (they open the same door, and two counts would
 *   double the budget of the weaker one), kept across a process restart;
 * - the device's parent PIN, on an instance of its own with a shorter cap.
 *
 * After [MAX_FAILURES] wrong answers for one key that key's door closes for
 * [FIRST_LOCK_MS], doubling each time it closes again up to the instance's
 * cap, and a right answer forgets both the count and the escalation.
 *
 * **Per key, and never global.** A sibling's guessing must never lock a child
 * out of their own shelves, and a child's guessing must never lock a parent
 * out of anything — which is why the parent PIN has its own instance, and why
 * this is never `HubSessions`, the parents' lockout on the hub (guard 59).
 *
 * **Never in `config.json`.** The state is a counter, and a counter in the
 * family document is sync prohibition 12: it would move `syncHash` on every
 * wrong press and push between every pair of peers. The hub keeps it in
 * memory (a restart there needs admin access); a device persists it in its
 * own prefs file through `DeviceLocks`, because swiping the app away is a
 * restart a child can do, and an in-memory throttle on a device would be
 * worth five guesses per swipe.
 *
 * The clock is passed in, like everything else in `:core`, so the doubling
 * and the cap are tested rather than waited for.
 */
class GuessLock(
    private val now: () -> Long,
    /** A saved [snapshot], read back through [fromJson]. Clamped on the way in. */
    initial: Map<String, Entry> = emptyMap(),
    /** The longest the door ever closes for: [MAX_LOCK_MS] for a kid, [PARENT_MAX_LOCK_MS] for a parent. */
    private val maxLockMs: Long = MAX_LOCK_MS,
    /**
     * Told the whole state after every change, from inside the monitor so two
     * changes can never be delivered in the wrong order. A device writes it to
     * prefs with `apply()`, which does its disk write on a thread of its own.
     */
    private val onChange: (Map<String, Entry>) -> Unit = {}
) {

    /** One key's count, when its door opens again, and how long the next close lasts. */
    data class Entry(val failures: Int = 0, val lockedUntil: Long = 0L, val nextLockMs: Long = FIRST_LOCK_MS)

    /** What one try at a door came to. */
    sealed class Attempt {
        /** The credential was right; the count is forgotten. */
        object Open : Attempt()

        /** Wrong. Zero while the door is still open, or how long this miss just closed it for. */
        data class Wrong(val closedForSeconds: Long) : Attempt()

        /** The door was closed, so nothing was checked. */
        data class Wait(val seconds: Long) : Attempt()
    }

    private val lock = Any()
    private val entries = HashMap<String, Entry>()

    init {
        require(maxLockMs >= FIRST_LOCK_MS) { "a cap below the first close is no escalation at all" }
        val t = now()
        // A saved copy is a file on a device, so it is held to the rules it
        // could only have been written under: a count below the close, an
        // escalation inside the cap, and a closed door that opens within one
        // cap of now. A clock wound back or a hand-edited file then costs at
        // most one cap's wait, never a door that stays shut for a year.
        initial.entries.take(MAX_KEYS).forEach { (key, e) ->
            entries[key] = Entry(
                failures = e.failures.coerceIn(0, MAX_FAILURES - 1),
                lockedUntil = e.lockedUntil.coerceIn(0L, t + maxLockMs),
                nextLockMs = e.nextLockMs.coerceIn(FIRST_LOCK_MS, maxLockMs)
            )
        }
    }

    /** Seconds until [key] may try again, or 0 when it may try now. */
    fun retryAfterSeconds(key: String): Long = synchronized(lock) {
        val left = (entries[key] ?: return 0L).lockedUntil - now()
        if (left <= 0) 0L else (left + 999) / 1000
    }

    /**
     * A wrong answer for [key]. Does nothing while the door is already closed:
     * a press at a shut door was never checked, so it is not a guess, and
     * deepening a lock that is already holding is the lesson
     * `HubSessions.recordFailure` learned first.
     */
    fun failed(key: String) {
        synchronized(lock) {
            val t = now()
            val e = entries[key] ?: Entry()
            if (e.lockedUntil > t) return
            val misses = e.failures + 1
            entries[key] = if (misses >= MAX_FAILURES) {
                Entry(0, t + e.nextLockMs, (e.nextLockMs * 2).coerceAtMost(maxLockMs))
            } else {
                e.copy(failures = misses)
            }
            trim(t)
            onChange(HashMap(entries))
        }
    }

    /** A right answer: the count and the escalation both forget. */
    fun passed(key: String) {
        synchronized(lock) {
            if (entries.remove(key) != null) onChange(HashMap(entries))
        }
    }

    /**
     * Ask, count, check — in the one order that is right, so no door can get
     * it wrong. A closed door answers [Attempt.Wait] without running [check];
     * otherwise [check] runs **outside** the monitor (a PBKDF2 derivation is a
     * tenth of a second and must not hold every other key's door).
     *
     * The try is counted as a miss **before** [check] runs, in the same
     * monitor as the ask, and a right answer forgets it. Asked and counted
     * separately, four tries arriving together on the hub's four threads all
     * found the door open and all ran, the first miss closed it, and the
     * other three landed at a shut door and were dropped: eight checks a
     * close instead of five. Reserved first, they share the five.
     */
    fun attempt(key: String, check: () -> Boolean): Attempt {
        synchronized(lock) {
            val wait = retryAfterSeconds(key)
            if (wait > 0) return Attempt.Wait(wait)
            failed(key)
        }
        return if (check()) {
            passed(key)
            Attempt.Open
        } else {
            Attempt.Wrong(retryAfterSeconds(key))
        }
    }

    /** The whole state, for saving. */
    fun snapshot(): Map<String, Entry> = synchronized(lock) { HashMap(entries) }

    /**
     * Bounded, as a backstop: a caller must not let the wire mint keys. The
     * least evidence is forgotten first — an open door with one miss before
     * a door that is closed or escalated — and that order alone does not
     * protect a real key, because a kid's first miss IS the least evidence:
     * sixty-four invented names with two misses each would evict it in the
     * call that recorded it, every time. So the hub keys only a kid who has
     * a password and puts every other name under one shared key
     * (`HubKidServer.claim`), and this never fires there.
     */
    private fun trim(t: Long) {
        if (entries.size <= MAX_KEYS) return
        entries.entries
            .sortedWith(compareBy({ it.value.lockedUntil > t }, { it.value.nextLockMs }, { it.value.failures }))
            .take(entries.size - MAX_KEYS)
            .map { it.key }
            .forEach { entries.remove(it) }
    }

    companion object {
        const val MAX_FAILURES = 5
        const val FIRST_LOCK_MS = 60 * 1000L

        /** A kid's door, on the hub and on a device: fifteen minutes at most. */
        const val MAX_LOCK_MS = 15 * 60 * 1000L

        /**
         * The parent PIN's door: five minutes at most. Shorter than a kid's on
         * purpose. The PIN has no reset path, a device with no biometrics has no
         * other way in, and the person most often locked out of it is the
         * parent who mistyped it — while five guesses every five minutes is
         * still a week of afternoons to walk ten thousand codes.
         */
        const val PARENT_MAX_LOCK_MS = 5 * 60 * 1000L

        /** More keys than any family has kids; see [trim]. */
        const val MAX_KEYS = 64

        /** `{key: {f, u, n}}`, leaving out any key that has nothing to remember. */
        fun toJson(state: Map<String, Entry>): String {
            val root = JSONObject()
            state.forEach { (key, e) ->
                if (e == Entry()) return@forEach
                root.put(key, JSONObject().put("f", e.failures).put("u", e.lockedUntil).put("n", e.nextLockMs))
            }
            return root.toString()
        }

        /**
         * The state [toJson] wrote. Missing or damaged reads as empty — everyone
         * forgiven — because the alternative to forgiving on a bad read is a
         * door nobody can open, and the worst a forgiven guesser gets is one
         * more round of five.
         */
        fun fromJson(text: String?): Map<String, Entry> {
            val root = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
            val out = LinkedHashMap<String, Entry>()
            for (key in root.keys()) {
                if (out.size >= MAX_KEYS) break
                val o = root.optJSONObject(key) ?: continue
                out[key] = Entry(o.optInt("f", 0), o.optLong("u", 0L), o.optLong("n", FIRST_LOCK_MS))
            }
            return out
        }
    }
}
