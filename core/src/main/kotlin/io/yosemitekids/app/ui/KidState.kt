package io.yosemitekids.app.ui

/**
 * The page's one answer to "may this child watch now, and if not, why" - the
 * state a whole home rests in, not a sentence to sniff.
 *
 * ### Why it exists
 *
 * A break left the home fully lit, ▶ and all, under a banner in the app's
 * "go" colour, and the banner (and the player's card) found its glyph by
 * looking for an emoji inside the sentence. A state worked out from a
 * sentence is one wording change away from the wrong picture, and a page that
 * knows only a sentence cannot dim a card or hide a ▶.
 *
 * ### One answer, two computers
 *
 * Built by [of] from the refusal code - the `ScreenTime.Kind` code a device
 * decides with (`SessionGuard.kidState`) and the `sayKey` the hub's verdict
 * carries (`HubKidHome.clockJson`) - never from the words. Both faces call
 * [of] with the same four arguments, so a bedtime rests the television and the
 * tablet the same way, with the same icon and the same sentence (guard 96).
 *
 * [say] is `KidWords.refusal` over the same code, so the banner says exactly
 * what a play press would be told; [icon] is a name in [IconSet], drawn by
 * `YosemiteIcons` on the app and by `--yk-icon-NAME` in the browser.
 *
 * [Other] is the fail-closed case: a code this build does not know - a newer
 * hub's, a missing config - still rests the page, with the safe general
 * sentence and the lock. A state that read an unknown code as "watching"
 * would light the page for exactly the refusal nobody anticipated.
 */
sealed class KidState {

    /** The refusal code it was built from: `KidWords.refusal`'s key. */
    abstract val code: String

    /** True while a rule refuses: the page dims its videos and hides every ▶. */
    open val resting: Boolean get() = true

    /** When it lifts, as the household reads a clock ("7:00am"); null when nothing knows. */
    open val until: String? get() = null

    /** When it lifts, as an instant, for a page that wakes itself; null when nothing knows. */
    open val untilMillis: Long? get() = null

    data object Watching : KidState() {
        override val code: String get() = "ok"
        override val resting: Boolean get() = false
    }

    data class BreakUntil(override val until: String?, override val untilMillis: Long?) : KidState() {
        override val code: String get() = "break"
    }

    data object OutOfTime : KidState() {
        override val code: String get() = "out-of-time"
    }

    /** A blocked window, by the name the parent gave it. */
    data class Window(val label: String?, override val until: String?, override val untilMillis: Long?) : KidState() {
        override val code: String get() = "window"
    }

    data object Paused : KidState() {
        override val code: String get() = "paused"
    }

    /** A pause with no end: it says nothing about when, because nothing knows. */
    data object PausedOpen : KidState() {
        override val code: String get() = "paused-open"
    }

    /** Any other refusal - not set up, or a code from a newer build. */
    data class Other(override val code: String) : KidState()

    /** What the banner says: the refusal's own sentence, or null while watching. */
    val say: String?
        get() = if (!resting) null else KidWords.refusal(code, (this as? Window)?.label, until)

    /**
     * [say] as the banner draws it, beside [icon]: without the sentence's own
     * closing emoji, or the banner showed the clock twice (a drawn alarm
     * clock, then "...again at 11:16am ⏰"). The player's card and a play
     * press, which draw no icon, keep [say] whole.
     */
    val banner: String?
        get() = say?.let(::withoutClosingGlyph)

    /**
     * The [IconSet] name beside it, or null while watching: the moon for
     * bedtime (the window [KidWords.windowBlocked] gives the moon too), the
     * alarm clock for a wait with an end, the star for a day done, and the
     * lock for everything a grown-up holds - a pause, a fault, an unknown code.
     */
    val icon: String?
        get() = when (this) {
            Watching -> null
            is BreakUntil -> "break"
            is Window -> if (label != null && KidWords.windowLabel(label).equals("bedtime", ignoreCase = true)) "moon" else "break"
            OutOfTime -> "star"
            else -> "lock"
        }

    companion object {
        /**
         * [text] without a last word that is only a picture: no letter and no
         * digit in it, and not plain ASCII punctuation.
         */
        internal fun withoutClosingGlyph(text: String): String {
            val cut = text.trimEnd().lastIndexOf(' ')
            if (cut < 0) return text
            val last = text.trimEnd().substring(cut + 1)
            val picture = last.isNotEmpty() && last.none { it.isLetterOrDigit() } && last.any { it.code > 0x7F }
            return if (picture) text.substring(0, cut).trimEnd() else text
        }

        /**
         * The state for a refusal [code] (null or "ok" is watching), the
         * window's name, and when it lifts - spelled ([reopensAt]) and as an
         * instant ([reopensAtMillis]). The one constructor both faces call.
         */
        fun of(
            code: String?,
            windowLabel: String? = null,
            reopensAt: String? = null,
            reopensAtMillis: Long? = null
        ): KidState = when (code) {
            null, "ok" -> Watching
            "break" -> BreakUntil(reopensAt, reopensAtMillis)
            "out-of-time" -> OutOfTime
            "window" -> Window(windowLabel, reopensAt, reopensAtMillis)
            "paused" -> Paused
            "paused-open" -> PausedOpen
            else -> Other(code)
        }
    }
}
