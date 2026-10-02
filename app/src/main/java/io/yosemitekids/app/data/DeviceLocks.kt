package io.yosemitekids.app.data

import android.content.Context

/**
 * This device's two [GuessLock]s: each kid's door in the who's-watching
 * picker, and the parent PIN gate.
 *
 * **Two instances, never one.** A child guessing at their sibling's code must
 * never lock a parent out of settings, and a parent mistyping the PIN must
 * never shut a child out of their shelves; one shared map would do both. The
 * parent's door also stops doubling sooner ([GuessLock.PARENT_MAX_LOCK_MS]):
 * the PIN has no reset path, and biometrics, which are never throttled, are
 * the way past it where the device has them.
 *
 * **Kept on the device, across a restart.** The hub keeps its kid lock in
 * memory because restarting it needs admin access. Here a swipe from the
 * recents list ends the process, and a child can do that; an in-memory count
 * would be worth five guesses per swipe. So each change is written to the
 * `guess_lock` prefs file, one key per instance, as [GuessLock.toJson].
 *
 * Never backed up — `backup_rules.xml` is include-mode and does not name this
 * file, so a restored phone forgives everyone — and never in `config.json`:
 * a count of wrong presses is a counter, which is sync prohibition 12.
 *
 * Both getters read prefs the first time, so call them off the main thread
 * (the picker and the PIN gate load them on `Dispatchers.IO`).
 */
object DeviceLocks {
    /** The parent instance's only key. */
    const val PARENT = "parent"

    private const val PREFS = "guess_lock"
    private const val KIDS_KEY = "kids"
    private const val PARENT_KEY = "parent"

    @Volatile private var kids: GuessLock? = null
    @Volatile private var parent: GuessLock? = null

    /** Per kid, keyed by profile id: the direction PIN and the typed password count together. */
    fun kids(context: Context): GuessLock =
        kids ?: synchronized(this) { kids ?: build(context, KIDS_KEY, GuessLock.MAX_LOCK_MS).also { kids = it } }

    /** The parent PIN gate, keyed [PARENT]. A biometric unlock clears it. */
    fun parent(context: Context): GuessLock =
        parent ?: synchronized(this) {
            parent ?: build(context, PARENT_KEY, GuessLock.PARENT_MAX_LOCK_MS).also { parent = it }
        }

    private fun build(context: Context, key: String, maxLockMs: Long): GuessLock {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return GuessLock(
            now = System::currentTimeMillis,
            initial = GuessLock.fromJson(prefs.getString(key, null)),
            maxLockMs = maxLockMs,
            // apply(): the in-memory copy changes now and the disk write
            // happens on the prefs' own thread, so a wrong press never waits.
            onChange = { state -> prefs.edit().putString(key, GuessLock.toJson(state)).apply() }
        )
    }
}
