package io.yosemitekids.app.ui

import io.yosemitekids.app.data.LimitKind
import java.util.Locale

/**
 * Time left, in the pieces each face draws it from.
 *
 * One answer in five shapes because the faces have five places to put it:
 * the phone's pill stacks [amount] over [clock] (a one-line "15 min this
 * sitting" does not fit beside "Hi, Emma" on a 380 dp phone), the collapsed
 * television rail stacks [figure] over [unit], the browser and the player say
 * [sentence], and a screen reader reads [spoken]. Every one of them comes
 * from [KidWords.timeLeft], so none of them can drift from the others.
 */
data class ClockWords(
    /** The number: "45", or "30" in the last minute's seconds. */
    val figure: String,
    /** "min", or "sec" in the last minute. */
    val unit: String,
    /** Which clock: "today", "this sitting", "till bedtime"; blank for a pause. */
    val clock: String,
    /** "45 min today" — what the browser's pill and the player's card say. */
    val sentence: String,
    /** "45 minutes left today" — what a screen reader says. */
    val spoken: String
) {
    /** The figure and its unit: the top line of the phone's pill. */
    val amount: String get() = "$figure $unit"
}

/**
 * What a **child** reads when something will not play — and, between two
 * videos, what plays next.
 *
 * ### Why this is a separate vocabulary
 *
 * `HubPolicy.Decision` already carries a `detail`, and its own KDoc says what
 * that is for: *"a sentence for a parent's log — never handed to a child as it
 * stands"*. It reads like one, too — "this kid has a bedtime or a daily budget
 * and nobody has set the family's home timezone". True, useful in a log, and
 * the wrong thing to put in front of a five-year-old who only wants to know
 * whether they can watch.
 *
 * The browser was showing exactly that text. This is the other half: one short
 * sentence per reason, written for the person reading it.
 *
 * ### In `:core`, keyed by the reason code
 *
 * So the television, the phone and the tablet say the same thing about the
 * same refusal. A child who is told *"That is enough for today"* on the TV and
 * something else on the iPad learns that the rules depend on the screen, which
 * is the opposite of what a limit is for.
 *
 * ### The tone, which is a decision and not a default
 *
 * No blame, no apology, and no bargaining. A limit is not the app being mean
 * and it is not the app being sorry — it is simply how things are, the way a
 * closed door is. Where there is a thing the child can do ("ask a grown-up"),
 * it is said; where there is not, nothing is offered, because an invitation
 * that leads nowhere is worse than a plain full stop.
 */
object KidWords {

    /**
     * The sentence for a refusal code, or a safe general one.
     *
     * The fallback matters as much as the cases: a build that meets a reason
     * code from a newer hub must say *something* a child can read, not a code
     * name and not a blank box.
     *
     * [windowLabel] and [reopensAt] are what `ScreenTime.Decision` knows
     * about a window or a break — the window's name, and the clock time it
     * lifts, already spelled by [clock] in the household's convention. Both
     * enforcers pass the same three arguments, so "It's bedtime — you can
     * watch again at 7:00am" is one sentence on the television and in the
     * browser, chosen here, with its fallback chosen here too.
     */
    fun refusal(reason: String, windowLabel: String? = null, reopensAt: String? = null): String = when (reason) {
        "paused" -> "A grown-up paused watching for today. See you tomorrow 💛"
        // The open-ended pause says nothing about when, because nothing knows:
        // it ends when a grown-up turns it back on. Promising tomorrow would
        // be the app telling a child something it cannot know, which is the
        // one thing a refusal on a child's screen must never do.
        "paused-open" -> "A grown-up paused watching. Ask them about it 💛"
        // With no window named (an older hub's reply, a caller that knows
        // only the code), the plain sentence rather than a guessed name.
        "window" -> if (windowLabel != null) windowBlocked(windowLabel, reopensAt) else "It is not watching time right now."
        // A break is a wait a child can sit out, so it says when it ends
        // whenever anything knows; the fallback is for one that does not.
        "break" -> reopensAt?.let(::breakUntil) ?: "Time for a break ⏰"
        "out-of-time" -> "That is all the watching for today 🌟"
        "blocked" -> "A grown-up chose to hide this one."
        "not-for-this-kid" -> "This one is not on your list."
        "too-short" -> "That one is too short."
        "not-screened" -> "This one has not been checked yet."
        "unknown-video" -> "This one is not here any more."
        // Genuinely a fault rather than a rule, and the only case where a
        // child is pointed at a grown-up: nothing they do can fix it.
        "needs-home-zone", "no-config" -> "Something is not set up. Ask a grown-up."
        else -> "That will not play right now."
    }

    /**
     * The countdown, naming its clock, with the last minute counted honestly.
     *
     * **One function, three faces.** The phone's pill, the television's rail,
     * the player's card, the picker and the browser all spell time left from
     * this, because the walk found three spellings on consecutive screens -
     * "15m" on the pill, "45 min left today" on the picker, "30 minutes left"
     * in the browser - and two clocks behind them with neither named.
     *
     * **It names the clock** ([kind]): "today" for the day's budget, "this
     * sitting" for the sitting before a break, "till bedtime" for a window
     * closing in, by the window's own name ([windowLabel], "quiet time" when
     * it has none). A child told "15 min" by a sitting and "45 min" by the
     * picker a minute earlier has been told two different things about one
     * afternoon unless the words say which.
     *
     * **Minutes, never hours.** "1h 0m" beside "60 min" on the next screen
     * was finding 32, and a five-year-old reads "125 min" more easily than
     * "2 h 5 min".
     *
     * **The last minute counts seconds.** Whole minutes are a lie in the last
     * one: a child told "1 minute left" watches it say that for sixty seconds
     * and then stop mid-sentence. Under a minute this counts seconds, which is
     * what makes the ending something they can see coming rather than
     * something that happens to them.
     */
    fun timeLeft(seconds: Long, kind: LimitKind = LimitKind.BUDGET, windowLabel: String? = null): ClockWords {
        val clock = when (kind) {
            LimitKind.BUDGET -> "today"
            LimitKind.SITTING -> "this sitting"
            // Lowered in the root locale, as windowBlocked lowers it.
            LimitKind.WINDOW -> "till " + this.windowLabel(windowLabel.orEmpty()).lowercase(Locale.ROOT)
            LimitKind.PAUSED -> ""
        }
        fun words(figure: String, unit: String, spoken: String) =
            ClockWords(figure, unit, clock, "$figure $unit $clock".trim(), "$spoken $clock".trim())
        return when {
            seconds <= 0 -> ClockWords("0", "min", clock, "No time left", "No time left")
            seconds < 60 -> words("$seconds", "sec", "$seconds second${if (seconds == 1L) "" else "s"} left")
            seconds < 120 -> words("1", "min", "1 minute left")
            else -> words("${seconds / 60}", "min", "${seconds / 60} minutes left")
        }
    }

    /**
     * The one-minute warning in the player, naming the clock that is about
     * to stop — "1 minute left this sitting ⏳" — so it agrees with the card
     * above it and the pill the child just left.
     */
    fun lastMinute(kind: LimitKind = LimitKind.BUDGET, windowLabel: String? = null): String =
        timeLeft(60, kind, windowLabel).spoken + " ⏳"

    /**
     * A grown-up lifted a pause: the notice says so, and how much of today is
     * left when anything knows ([left] null when no budget is set).
     */
    fun backOn(left: ClockWords?): String =
        "Watching is back on" + (left?.let { " — ${it.sentence}" } ?: "") + " 🎉"

    /** A grown-up changed the rules: the notice, with today's time left in the same words. */
    fun rulesChanged(left: ClockWords?): String =
        "Your watching time changed" + (left?.let { " — ${it.sentence}" } ?: "") + " ⏰"

    /**
     * A break the device is holding, and when it ends.
     *
     * The only refusal that carries a number, because it is the only one a
     * child can wait out: telling them a break is on without telling them
     * when it lifts is the same sentence as "no", and they will ask an adult
     * every two minutes until it does.
     */
    fun breakUntil(clock: String): String = "Time for a break. You can watch again at $clock ⏰"

    /**
     * A break that has just begun, where the device has not yet worked out
     * when it lifts. Warmer than [breakUntil] on purpose: this one arrives at
     * the moment a child is stopped, and "great watching" is the difference
     * between being interrupted and being finished.
     */
    fun breakStarting(): String = "Time for a break. Great watching 🎉"

    /**
     * A window's name as a child reads it: what the parent typed, or "Quiet
     * time" for a window they left unnamed — a blank pill, or a sentence
     * with a hole where the name goes, is worse than a gentle general word.
     */
    fun windowLabel(label: String): String = label.trim().ifEmpty { "Quiet time" }

    /**
     * A window that blocks watching, and when it lifts.
     *
     * Names the window and says the time, because "when can I watch again"
     * is the question a blocked child actually has, and the reopening answers
     * it even when the label ("School hours") would not. [reopensAt] is the
     * end of the whole chain of windows, never this one's own end — school
     * ending where homework begins is one wait. Null when nothing knows when,
     * and then the sentence promises nothing.
     *
     * The label is lowered in the root locale: a hub serving Turkish and
     * English browsers from one JVM must not dot an "I" differently for one
     * of them.
     */
    fun windowBlocked(label: String, reopensAt: String?): String {
        val name = windowLabel(label)
        val emoji = if (name.equals("bedtime", ignoreCase = true)) "🌙" else "⏰"
        val lower = name.lowercase(java.util.Locale.ROOT)
        return if (reopensAt == null) "It's $lower right now $emoji"
        else "It's $lower — you can watch again at $reopensAt $emoji"
    }

    /**
     * A minute-of-day the way the household reads its clocks, for every
     * sentence and label a child reads that names a time. [h24] is the
     * household's convention: a device's `DateFormat.is24HourFormat`, the
     * browser's language on the hub.
     *
     * Lowercase am/pm and no space, the You tab's spelling: these sit in an
     * 11 sp mono micro-label as well as in sentences, and capitals shout. The
     * meridiem is kept because half past three and half past eight in the
     * morning are exactly the confusion an early reader must be spared. One
     * spelling, so a kid never sees "20:00" in one place and "8:00pm" in
     * another, or "7:00 PM" on a banner over a "7:00pm" pill.
     */
    fun clock(minuteOfDay: Int, h24: Boolean): String {
        val m = ((minuteOfDay % 1440) + 1440) % 1440
        val h = m / 60
        val mm = (m % 60).toString().padStart(2, '0')
        if (h24) return "$h:$mm"
        val hour12 = when (h % 12) { 0 -> 12; else -> h % 12 }
        return "$hour12:$mm${if (h < 12) "am" else "pm"}"
    }

    /**
     * A window's stretch, as its pill says it: "8:30am–3:30pm", and an
     * overnight one the same way, "7:30pm–7:00am".
     *
     * Both ends, overnight too, since the You tab's card became the schedule
     * ("Videos off", then the pills). The start alone was enough while the
     * card's heading made a sentence of it ("VIDEOS ARE OFF 7:30pm"); under a
     * plain heading a start with no end is half the fact, and a child asking
     * "when can I watch again" is asking for the end. A window whose start
     * and end are the same minute blocks nothing (TimeWindows) and names its
     * start alone.
     */
    fun windowSpan(startMin: Int, endMin: Int, h24: Boolean): String =
        if (endMin == startMin) clock(startMin, h24)
        else "${clock(startMin, h24)}–${clock(endMin, h24)}"

    /**
     * Today's minutes against the budget, as the You tab's schedule card
     * says it beside its heading. The minutes are the pill's unit, never
     * hours, for the reason [timeLeft] gives.
     */
    fun usedToday(watchedMin: Int, budgetMin: Int): String = "$watchedMin of $budgetMin min used today"

    /**
     * Too many wrong tries at a child's own code or password, and how long
     * until the door opens. The other wait a child can sit out, so like
     * [breakUntil] it carries a number — in whole minutes, rounded up, because
     * a five-year-old cannot do anything with "47 seconds" and "a minute" is
     * never a promise broken early. The picker on a device and the browser's
     * sign-in say it in these words, from the same `GuessLock`.
     */
    fun tooManyTries(seconds: Long): String =
        if (seconds <= 60) "Wait a minute. Then try again."
        else "Wait ${(seconds + 59) / 60} minutes. Then try again."

    /** Under this, the countdown stops being information and becomes a warning. */
    const val LOW_SECONDS = 5 * 60L

    // --- who's watching ---------------------------------------------------
    //
    // The picker's words. The phone and the television draw them on their
    // own picker; the hub sends them with /kid/kids and a refused claim, so
    // the browser's sign-in says the same and names no machine: a child does
    // not know what a hub is, and "the code on the hub" sent them looking for
    // a box in a cupboard.

    /** Above the faces, on every face. */
    const val WHO_IS_WATCHING = "Who's watching?"

    /**
     * Under the browser's faces. It lists only the children with a password
     * (the LAN sees no other names), so a child who is not there needs telling
     * who can let them in - and one fixed sentence, whether or not anyone is
     * missing, says nothing about how many are.
     */
    fun letMeIn(listed: Boolean): String =
        if (listed) "Not here? Ask a grown-up to let you in." else "Ask a grown-up to let you in."

    /**
     * A refused sign-in, by `HubBrowsers.Refusal` name. Only the two a child
     * can act on get sentences of their own; anything else (a family already
     * watching on as many browsers as the hub allows) is a grown-up's, so it
     * is [letMeIn]'s sentence.
     */
    fun claimRefused(reason: String): String = when (reason) {
        "WRONG_PASSWORD" -> "That password did not work. Try again."
        "UNKNOWN_CODE" -> "That code did not work. Ask a grown-up for a new one."
        else -> letMeIn(false)
    }

    // --- between two videos ----------------------------------------------
    //
    // The card that counts down to the next video. The phone and the
    // television draw it in the player; the browser draws it from these
    // words, which the hub sends with the next video, so the card says the
    // same thing on all three.

    /** Over the next video's title. */
    const val UP_NEXT = "Up next"

    /** The card's big button: play it now. */
    const val PLAY_NOW = "▶  Play now"

    /** The card's quiet button: back to the shelf. */
    const val NOT_NOW = "Not now"

    /** The countdown under the title, to the second. */
    fun playingIn(seconds: Int): String = "Playing in $seconds second" + if (seconds == 1) "" else "s"

    /**
     * The moon's label in the row under a phone's video: this one is the last
     * one, then the player stops. The words go beside the moon because it is
     * the child's own lever, and a moon alone says bedtime, not "stop after
     * this"; what it does is said in full to a screen reader and in the
     * notice it raises.
     */
    const val LAST_ONE = "Last one"

    // --- a child's own code ----------------------------------------------

    /**
     * What the direction-code screen asks for, in the gesture the face has:
     * the remote's buttons on a television, the arrows on the screen
     * everywhere else. One sentence for both sent a child holding a phone
     * looking for a remote. The browser asks for the typed password instead
     * and never says either.
     */
    fun pinPrompt(onRemote: Boolean): String =
        if (onRemote) "Press the secret buttons on the remote" else "Tap the secret arrows"

    // --- a channel's hold menu -------------------------------------------

    /**
     * The first row of the hold menu on a pinned card: the way to the channel
     * itself, because on that card OK (and the big circle) plays its newest
     * video instead.
     */
    fun seeAllOf(name: String): String = "See all of $name"

    // --- how many channels -----------------------------------------------
    //
    // The count beside "Channels" and under the Channels tab's title, on
    // every face, once it has settled (KidHome.tally); until then, how many
    // are still on their way.

    fun channels(n: Int): String = if (n == 1) "1 channel" else "$n channels"

    fun moreLoading(n: Int): String = "$n more loading…"

    /** The Channels tab's subtitle: how many, or how many still coming, and how many have something new. */
    fun channelsLine(shown: Int, waiting: Int, fresh: Int): String =
        (if (waiting > 0) moreLoading(waiting) else channels(shown)) +
            (if (fresh > 0) " · $fresh with new videos" else "")

    // --- Surprise me -----------------------------------------------------

    /**
     * Under "Surprise me" on the card that leads the Channels tab, on the
     * phone and in the browser: what the card does, before a child presses it.
     */
    const val SURPRISE_LINE = "A mix from all your channels"

    // --- the kid's corner ------------------------------------------------
    //
    // Behind the kid's face in the header: the look of the whole app, which
    // is theirs to pick. The ids are the phone's KidPrefs values and the
    // browser's stored choice; the labels are what both draw on the chips.

    /** Over the theme chips, in the phone's sheet and the browser's. */
    const val THEME_HEADING = "Theme"

    /** The three looks, in the order every face offers them. */
    val THEMES: List<Pair<String, String>> = listOf("dark" to "Dark", "light" to "Light", "color" to "My color")

    /** A look's chip label; an id nobody knows is the dark ground, as every face falls back. */
    fun themeLabel(id: String): String = THEMES.firstOrNull { it.first == id }?.second ?: "Dark"
}
