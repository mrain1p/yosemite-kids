package io.yosemitekids.app.data

/**
 * The sentences a parent reads on both faces, built from state.
 *
 * [SettingsSurface] says what exists and what each control is called. This
 * says what the settings currently amount to: "Paused until you turn it back
 * on", "Autoplay on · TVs 1080p · phones auto", "3 held for review". Each of
 * those was built where it was drawn, once per face, and the walk found them
 * apart three times over: the phone's own kid card said "Paused until
 * midnight" for a pause with no end, Playback said "quality auto" on the phone
 * and "TVs auto" on the console, and the screening tile and the row under it
 * said "Off" twice. So the phone draws these, and the console is handed them
 * rendered, and neither builds one for itself.
 *
 * Beside the manifest rather than inside it, on purpose: guard 26 reads
 * SettingsSurface.kt as data, a map of words or a sentence builder in there
 * would be read as manifest, and it would be one more thing that file's
 * readers have to step around.
 *
 * Parent words only. A child's sentence lives in [KidWords], and the two
 * never borrow from each other (the voice skill, "Two readers, never one").
 */
object SettingsLines {

    // --- The pause ----------------------------------------------------

    /**
     * Who or what a pause is about.
     *
     * Three subjects, three different claims, and the words differ in more
     * than a name: "stops on every device" is true of the first two and false
     * of the third, which is the whole point of the third. A pair of nullable
     * name strings would let a caller set both, which nobody would ever mean.
     */
    sealed interface PauseFor {
        /** Every kid, every screen. */
        data object Everyone : PauseFor

        /** One child, wherever they go. */
        data class Kid(val name: String) : PauseFor

        /**
         * One screen, whoever sits at it: the television in the lounge goes
         * off for the evening without touching anybody's rules.
         */
        data class Device(val name: String) : PauseFor
    }

    /** The control that offers both lengths. Not "Pause today", which promised less than it does. */
    const val PAUSE_ACTION = "Turn off watching"
    const val RESUME = "Resume"
    const val PAUSE_TONIGHT = "Until midnight"
    const val PAUSE_OPEN = "Until I turn it back on"

    /** What an idle pause switch says it will do. */
    const val PAUSE_IDLE = "Until midnight, or until you turn it back on"
    const val PAUSED_TONIGHT = "Paused until midnight"
    const val PAUSED_OPEN = "Paused until you turn it back on"

    /** Under "Everyone at once": where the other pauses are, and what this one does. */
    const val FAMILY_PAUSE_HELP =
        "Bonus minutes and a single kid's pause are on that kid's page. This one stops every " +
            "kid at once — until midnight, or until you turn it back on."

    /**
     * What a pause amounts to right now, or null when there is none. A pause
     * that has lapsed is no pause: a card that still said "Paused" the morning
     * after would be drawing a state nothing enforces.
     */
    fun pauseState(until: Long?, now: Long): String? = when {
        until == null || until <= now -> null
        until == PAUSE_UNTIL_RESUMED -> PAUSED_OPEN
        else -> PAUSED_TONIGHT
    }

    /** The row's heading. */
    fun pauseHeading(who: PauseFor): String = when (who) {
        PauseFor.Everyone -> SettingsSurface.control("rules-pause").label
        is PauseFor.Kid -> "Turn off ${who.name}'s watching"
        is PauseFor.Device -> "Turn off watching here"
    }

    /** The title of the dialog that asks which length. */
    fun pauseTitle(who: PauseFor): String = when (who) {
        PauseFor.Everyone -> "Turn off watching"
        is PauseFor.Kid -> "Turn off ${who.name}'s watching"
        is PauseFor.Device -> "Turn off watching on ${who.name}"
    }

    /** What the pause will actually do, which is not the same for all three. */
    fun pauseBody(who: PauseFor): String = when (who) {
        PauseFor.Everyone, is PauseFor.Kid ->
            "Watching stops right away on every device. Choose when it comes back."
        is PauseFor.Device ->
            "Watching stops on ${who.name} only. Other devices carry on, and nobody's " +
                "rules change. Choose when it comes back."
    }

    /**
     * The change-feed line a kid's or the family's pause writes ([kid] null).
     * Its own line, because "changed Leo's settings" was the vaguest thing a
     * co-parent could be told about the most consequential tap on the page.
     * Read by the other grown-up, so the open-ended length names a grown-up
     * rather than "you".
     */
    fun pauseLogLine(kid: String?, until: Long?, now: Long): String {
        val whose = kid?.let { "$it's" } ?: "everyone's"
        return when {
            until == null || until <= now -> "turned $whose watching back on"
            until == PAUSE_UNTIL_RESUMED -> "turned off $whose watching until a grown-up turns it back on"
            else -> "turned off $whose watching until midnight"
        }
    }

    // --- The settings root's rows ------------------------------------
    //
    // Each row's second line states a fact the row's title and the tile above
    // do not: a row that repeats the tile is one fact said twice.

    /** "50 sources · 3 with new videos". The new clause only when there is one. */
    fun channels(sources: Int, withNew: Int): String =
        (if (sources == 1) "1 source" else "$sources sources") +
            if (withNew > 0) " · $withNew with new videos" else ""

    /** The screening tile: the switch's state, and nothing else. */
    fun screeningTile(aiOn: Boolean): String = if (aiOn) "On" else "Off"

    /**
     * The screening row, which never says On or Off — the tile beside it
     * does. What waits for the parent, and what they blocked themselves.
     */
    fun screening(aiOn: Boolean, held: Int, blocked: Int): String {
        val mine = when (blocked) {
            0 -> null
            1 -> "1 video blocked by you"
            else -> "$blocked videos blocked by you"
        }
        if (!aiOn) return mine ?: "Nothing blocked by you"
        val queue = if (held == 0) "Nothing held for review" else "$held held for review"
        return queue + (mine?.let { " · $it" } ?: "")
    }

    /**
     * "Autoplay on · up to 720p" while the two ceilings agree, and both named
     * when they do not: the phone used to name only its own and the console
     * only the TVs', so each was half the truth and they disagreed. A ceiling
     * of zero or less is no ceiling.
     */
    fun playback(autoplay: Boolean, qualityTv: Int?, qualityPhone: Int?): String {
        val tv = qualityTv?.takeIf { it > 0 }
        val phone = qualityPhone?.takeIf { it > 0 }
        val head = if (autoplay) "Autoplay on" else "Autoplay off"
        return if (tv == phone) "$head · " + (tv?.let { "up to ${it}p" } ?: "quality auto")
        else "$head · TVs ${ceiling(tv)} · phones ${ceiling(phone)}"
    }

    private fun ceiling(height: Int?): String = height?.let { "${it}p" } ?: "auto"

    /**
     * "3 pinned · dates off · newest first · A to Z". The layout and order
     * words are the manifest's option labels, so the row and the chips it
     * leads to say the same thing; a value no option names (a newer build's)
     * leaves its clause out rather than guessing.
     */
    fun listing(pins: Int, showVideoAge: Boolean, channelLayout: String?, channelOrder: String?): String {
        val clauses = listOfNotNull(
            pins.takeIf { it > 0 }?.let { "$it pinned" },
            if (showVideoAge) "dates on" else "dates off",
            optionWords("listing-channel-layout", channelLayout),
            optionWords("listing-channel-order", channelOrder)
        )
        return clauses.joinToString(" · ").replaceFirstChar { it.uppercaseChar() }
    }

    /**
     * A chip's label as words inside a sentence: "Newest first" becomes
     * "newest first", and "A to Z" stays as it is, because a single letter
     * leading it is the label's own capital.
     */
    internal fun optionWords(controlId: String, value: Any?): String? =
        SettingsSurface.control(controlId).options.firstOrNull { it.value == value }?.label?.let { label ->
            if (label.substringBefore(' ').length == 1) label
            else label.replaceFirstChar { it.lowercaseChar() }
        }

    // --- Whether the devices agree -----------------------------------

    enum class InStep { ALONE, CHECKING, SAME, DIFFERENT }

    data class SyncVerdict(val text: String, val state: InStep)

    /**
     * Whether every device holds these settings, said as a parent asks it.
     * The fingerprint under it is diagnostics; this is the answer. [outOfStep]
     * are devices that answered with other settings, [unreached] the ones that
     * did not answer at all — named, because "the same everywhere" while the
     * kitchen tablet is off would be a promise nobody checked.
     */
    fun syncVerdict(paired: Int, answered: Boolean, outOfStep: List<String>, unreached: List<String>): SyncVerdict =
        when {
            paired == 0 -> SyncVerdict("Nothing to compare with yet — pair a TV or join a hub", InStep.ALONE)
            !answered -> SyncVerdict("Checking the other devices…", InStep.CHECKING)
            outOfStep.isNotEmpty() -> SyncVerdict(
                "Different on " + names(outOfStep) +
                    (if (outOfStep.size == 1) " — it catches up on its own" else " — they catch up on their own") +
                    " within a few minutes",
                InStep.DIFFERENT
            )
            unreached.isEmpty() -> SyncVerdict("Same on every device", InStep.SAME)
            else -> SyncVerdict("Same on every device that answered · ${names(unreached)} did not", InStep.SAME)
        }

    /** "Lounge TV", "Lounge TV and Kitchen tablet", "3 devices". */
    private fun names(list: List<String>): String = when (list.size) {
        1 -> list[0]
        2 -> "${list[0]} and ${list[1]}"
        else -> "${list.size} devices"
    }

    /**
     * Under the fingerprint, on every face that shows one. True only because
     * every face shows the keyless form (the hub always has): a phone holding
     * the AI key showed a different number from an in-step hub.
     */
    const val FINGERPRINT_HINT = "Every phone, TV and hub that is in step shows this same number."

    // --- Words both faces use ------------------------------------------

    /** Where an "Add time" tap goes. The console's version was the longest sentence on its kid page. */
    const val GRANT_REACH = "Awake devices get it now, the rest when they next wake."

    /** What the day's minutes are counted across, under a kid's usage bar. */
    fun usageScope(shared: Boolean): String =
        if (shared) "All devices, one shared limit" else "All devices added up · each has its own limit"

    const val AGE_HINT = "The AI screener judges videos against it"

    /** The ages a kid can be given, on both faces, and what the hub accepts. */
    val KID_AGES: IntRange = 2..16

    const val RATE_LABEL = "How fast it uses screen time"
    const val RATE_HINT =
        "1x is normal: a minute watched is a minute used. FREE never counts. The kid sees the " +
            "same tag on the tile."

    /** A channel's rates, slowest-counting first: FREE, 0.25x … 1.5x. */
    val rates: List<Int> = TIME_MULTIPLIERS.sorted()

    /**
     * The chips a channel offers: the list, plus [current] if it is not on it
     * — a 2x an older console stored is in force, and a row of chips with
     * none selected would be a control drawing a state it cannot show.
     */
    fun rateChoices(current: Int): List<Int> = (rates + current).distinct().sorted()

    /** US spelling on screen (the voice skill's rule). */
    const val LOOK_LABEL = "Picture and color"

    /** The constant words, keyed, for the console, which is handed them rather than spelling them. */
    fun words(): Map<String, String> = linkedMapOf(
        "pauseIdle" to PAUSE_IDLE,
        "pauseTonight" to PAUSE_TONIGHT,
        "pauseOpen" to PAUSE_OPEN,
        "pauseResume" to RESUME,
        "pauseAction" to PAUSE_ACTION,
        "familyPauseHelp" to FAMILY_PAUSE_HELP,
        "grantReach" to GRANT_REACH,
        "rateLabel" to RATE_LABEL,
        "rateHint" to RATE_HINT,
        "ageHint" to AGE_HINT,
        "lookLabel" to LOOK_LABEL,
        "fingerprintHint" to FINGERPRINT_HINT
    )
}
