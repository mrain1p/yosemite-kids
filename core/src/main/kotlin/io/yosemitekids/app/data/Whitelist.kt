package io.yosemitekids.app.data

import java.io.File

enum class SourceKind { CHANNEL, PLAYLIST }

data class WhitelistEntry(
    /** Stable key for caches: the YouTube ID when known, else the URL path form. */
    val id: String,
    /** Canonical URL handed to the extractor. */
    val url: String,
    /** Optional display name from the file; the real name is fetched from YouTube anyway. */
    val label: String?,
    val kind: SourceKind,
    /**
     * How fast watching this source drains the screen-time budget, in percent:
     * 100 = normal, 50 = half speed, 150 = "junk food" penalty, 0 = FREE
     * (doesn't count at all). One of [TIME_MULTIPLIERS].
     */
    val timeMultiplierPercent: Int = 100,
    /**
     * Which kids see this source. Empty = everyone, including kids added
     * later — so a family that never touches the per-kid switches shares one
     * list, and adding a channel defaults to all. [KidRefs.PROFILE_NONE] =
     * reserved for a kid who is gone: hidden from every kid until a parent
     * picks who gets it.
     */
    val profileIds: Set<String> = emptySet(),
    /**
     * Channel-specific screening instructions, applied by the AI on top of the
     * family rules ("mild cartoon slapstick is fine here; block 'prank' videos").
     * Null/blank = none. Verdicts remember the note they were judged under
     * ([ScreeningStore.Entry.noteHash]), so editing this re-screens only this
     * source's videos — except already-blocked ones, which stay blocked: the
     * note exists to catch more junk, not to relitigate old blocks.
     */
    val aiNote: String? = null,
    /**
     * The channel's own playlists the parent picked to show as rows on its
     * page (YouTube playlist ids, in the parent's order). Empty = no rows.
     * Only the channel's playlists ever appear here — nothing is mixed in
     * from elsewhere — so the row is "this channel's Seasons", not a feed.
     */
    val playlistIds: List<String> = emptyList()
) {
    fun visibleTo(profileId: String?): Boolean =
        profileIds.isEmpty() || profileId == null || profileId in profileIds
}

/**
 * What a list of kids becomes when kids are removed. One rule, because three
 * had grown: the merge wrote the sentinel, the console kept the stale id, and
 * the phone's autosave intersected the list down to empty - everyone - on the
 * first tap after the merge, and won.
 *
 * An empty list means everyone and stays everyone. A list keeps the kids who
 * are left. A list that loses its last kid becomes [PROFILE_NONE]: reserved,
 * hidden from every kid until a parent picks who gets it. A list is never
 * widened to empty, because empty means everyone, and a channel restricted to
 * a removed fourteen-year-old must not become the six-year-old's.
 *
 * Exactly two traversals call it (guard 85): `ConfigStamp.stamped`, through
 * [Whitelist.withKidRefsTo], so every write on every face resolves a removed
 * kid in the same write that removed them; and `ConfigMerge.scrubReferences`,
 * its JSON twin after every merge, which may not round-trip through this model
 * (sync skill §2.6). `DeletedKidTest` holds the two to one answer.
 *
 * Older builds read the sentinel the same way: it is never a valid 8-hex id,
 * so [WhitelistEntry.visibleTo] answers false for every kid. A family with no
 * kids sees every channel (`visibleTo(null)`), so nothing is [reserved] there.
 */
object KidRefs {
    /** Reserved for a kid who is gone. Never a valid profile id. */
    const val PROFILE_NONE = "-"

    /** What a document stores for [listed] once only [valid] kids exist. */
    fun scrub(listed: Set<String>, valid: Set<String>): Set<String> {
        if (listed.isEmpty()) return listed
        val kept = live(listed, valid)
        return if (kept.isEmpty()) setOf(PROFILE_NONE) else kept
    }

    /**
     * The kids of [listed] who exist, in order: what a chip row draws as on.
     * The sentinel and a stale id count as nobody, so picking a kid for a
     * reserved channel starts from no kid rather than from a phantom one.
     */
    fun live(listed: Set<String>, valid: Set<String>): Set<String> =
        listed.filterTo(LinkedHashSet()) { it in valid }

    /** A list that names no kid this family has: Reserved, on both faces. */
    fun reserved(listed: Set<String>, valid: Set<String>): Boolean =
        valid.isNotEmpty() && listed.isNotEmpty() && listed.none { it in valid }
}

/** Chip cycle order in settings: tap steps through these, long-press resets to 100. */
val TIME_MULTIPLIERS = listOf(100, 125, 150, 75, 50, 25, 0)

/**
 * "1.5x" / "0.5x" / "FREE" — one shared spelling of a screen-time multiplier.
 * In :core because the console offers the same chips and the change feed names
 * the listening rate in the same words (SettingsLines, SettingsScalars).
 */
fun timeMultiplierLabel(percent: Int): String = when (percent) {
    0 -> "FREE"
    else -> {
        val whole = percent / 100
        val frac = percent % 100
        if (frac == 0) "${whole}x" else "$whole.${"%02d".format(frac).trimEnd('0')}x"
    }
}

const val CHANNEL_LAYOUT_NEWEST = "newest"
const val CHANNEL_LAYOUT_POPULAR = "popular"

/**
 * Settings order. Anything else reads as newest: a value from a newer build,
 * and "playlists", the 0.8 "By playlist" layout 0.9.1 retired when every
 * channel page got its Playlists strip (ConfigJson.fromJson).
 */
val CHANNEL_LAYOUTS = listOf(CHANNEL_LAYOUT_NEWEST, CHANNEL_LAYOUT_POPULAR)

/**
 * Playback quality ceiling, in pixels of height; null = Auto, which picks
 * from the connection and the device the way the app always has. A ceiling
 * is a *max*, not a target: a weak connection still steps down under it.
 * Separate for TVs and phones — a 1080p ceiling that suits the living room
 * burns a phone's data plan.
 */
val PLAYBACK_QUALITIES = listOf<Int?>(null, 1080, 720, 480, 360)

/** "Auto" / "1080p" — one spelling of a quality, in settings and in the player. */
fun qualityLabel(height: Int?): String = if (height == null) "Auto" else "${height}p"

/**
 * How many videos a grid shows before a "Show more" button; null = all of
 * them (endless scrolling). A kid asked to press a button every twenty
 * videos stops sliding and starts choosing.
 */
val PAGE_SIZES = listOf<Int?>(null, 10, 20, 30)

const val CHANNEL_ORDER_WATCHED = "watched"
const val CHANNEL_ORDER_ALPHA = "alpha"

/**
 * The same alphabet, read from the other end. A direction rather than a
 * second kind of sort: a family whose list starts with four "A…" channels
 * has no way to reach the tail of it without one, and a "reverse" toggle
 * beside the chips would be a second control for a row that has exactly one.
 */
const val CHANNEL_ORDER_ALPHA_DESC = "alphaDesc"
const val CHANNEL_ORDER_RANDOM = "random"
val CHANNEL_ORDERS = listOf(
    CHANNEL_ORDER_WATCHED, CHANNEL_ORDER_ALPHA, CHANNEL_ORDER_ALPHA_DESC,
    CHANNEL_ORDER_RANDOM, CHANNEL_ORDER_LATEST
)

/**
 * Listening chip cycle: Off first — null disables screen-off listening
 * entirely (locking the phone pauses playback, the pre-listen behavior).
 * No penalty rates: listening is only ever as expensive as watching.
 */
val LISTEN_MULTIPLIERS = listOf<Int?>(null, 100, 75, 50, 25, 0)

/**
 * Screen-time drain while listening with the screen off: the source's own
 * rate scaled by the family listening rate. Integer math on purpose — FREE
 * (0) stays exactly 0, and 150% junk food at a 50% listen rate is exactly 75.
 */
fun listenDrainPercent(sourcePercent: Int, listenPercent: Int?): Int =
    sourcePercent * (listenPercent ?: 100) / 100

/** Every day of the week, in [java.util.Calendar]'s 1..7 (Sunday = 1). */
val ALL_DAYS: Set<Int> = (1..7).toSet()
val WEEKDAYS: Set<Int> = setOf(2, 3, 4, 5, 6)
val WEEKEND_DAYS: Set<Int> = setOf(1, 7)

/** Indexed by Calendar day-of-week minus one, so Sunday leads. */
val DAY_LABELS = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

/**
 * A recurring stretch of clock time when watching is blocked outright —
 * bedtime, school hours, homework. Start and end are minutes-of-day and the
 * window may cross midnight (19:30–07:00); [days] are the days it *starts* on.
 *
 * A list rather than one bedtime because the everyday cases already need more
 * than one: a later bedtime at the weekend, and school hours that only apply
 * Monday to Friday. Windows may overlap freely — any window covering the
 * moment blocks it — so a parent never has to reason about interactions.
 */
data class TimeWindow(
    /** Stable across edits; keys the per-window pass. */
    val id: String,
    /** Shown to the kid when this window is what's blocking ("School hours"). */
    val label: String,
    val startMin: Int,
    val endMin: Int,
    val days: Set<Int> = ALL_DAYS,
    /**
     * Parent pass for one occurrence — the sick day, the school holiday, the
     * film that runs past bedtime. Deliberately per-window: skipping bedtime
     * tonight must not also unlock tomorrow morning's school hours. Set to the
     * moment the occurrence would have ended, so it lapses on its own.
     */
    val passUntilMillis: Long? = null,
    /**
     * "Allow listening": this window blocks *watching* only — sound-only
     * playback goes on through it. Bedtime is the case that asks for it, since
     * a bedtime story is the main thing listening is for, and the alternative
     * is a window that either cuts the story off mid-sentence or has to be
     * skipped by hand every night. Per-window and off by default: school hours
     * usually want the plain block, and no window a parent already configured
     * quietly loosens on upgrade.
     *
     * Phones only, like listening itself. A television and a browser enforce
     * every window outright whatever this says, because neither can play with
     * the picture off: a TV's panel is the picture, and a page cannot play
     * with a tablet's screen locked. Both ask `ScreenTime.decide` as a viewer
     * that is not listening, and guard 84 holds the hub to that.
     */
    val allowListening: Boolean = false
)

/**
 * [Limits.budgetScope] when a kid's daily minutes count once across every
 * screen they watch on. Any other value — including one a future build
 * invents — means today's behaviour: each device counts its own.
 */
const val BUDGET_SCOPE_SHARED = "shared"

/**
 * [Limits.pausedUntilMillis] for a pause with no end: nothing lifts it but a
 * parent turning watching back on.
 *
 * The product shipped with pauses that always ended at midnight, and the
 * comment on `endOfToday` said why — "an unbounded pause is one a parent
 * forgets". That is a real risk and it is still true; the owner asked for the
 * open-ended one anyway (2026-10-01), because the case it is for is not
 * forgetfulness but a consequence: *no screens until we have talked about
 * this*, which has no hour attached to it and should not quietly expire
 * overnight.
 *
 * So: an instant, like every other pause, and `Long.MAX_VALUE` rather than a
 * flag beside the field — every comparison in the product is already
 * `now < pausedUntilMillis`, every merge already treats this unit as one
 * value, and a second field would be a second thing to get wrong. The one
 * place that has to know the difference is anything that puts the pause into
 * WORDS, because "see you tomorrow" is a lie about this one.
 */
const val PAUSE_UNTIL_RESUMED = Long.MAX_VALUE

/** Screen-time rules, set in the parent settings UI. All optional. */
data class Limits(
    val sessionMinutes: Int? = null,
    val weekdaySessions: Int? = null,
    val weekendSessions: Int? = null,
    /**
     * A plain cap on the day: this many minutes of watching, and no more.
     *
     * The three rules above express a day as sittings × length, which is how
     * a parent PACES an afternoon — and it is not the number they have in
     * their head. The owner, looking at this card on a real phone: "I don't
     * see a spot where to add a daily limit." Setting 90 meant finding the
     * pair that multiplies to it, and two rules multiply to 90 four
     * different ways.
     *
     * Both rules may be set, and then **the tighter one wins** — see
     * [Budget.dayMs], which is the only place that is decided. A cap does not
     * loosen because another cap exists, so the composition is `min` and
     * never a precedence order a parent would have to learn. Null means no
     * cap of this kind, never zero.
     *
     * Weekday and weekend are independent and neither falls back to the
     * other, exactly as the two session counts are: a fallback here would be
     * an unwritten rule inside the arithmetic, and the screen that collects
     * them is where "the same on both" belongs.
     */
    val weekdayMinutes: Int? = null,
    /** The same cap for a Saturday or Sunday — see [weekdayMinutes]. */
    val weekendMinutes: Int? = null,
    val breakMinutes: Int? = null,
    /**
     * Parent pass over the next break — the film that runs past the sitting
     * cap. One break only: the first break it waives consumes it (per device),
     * and set to the next midnight so an unused skip quietly expires. Kept in
     * the config like a window's pass so it reaches every device and moves the
     * fingerprint.
     */
    val breakPassUntilMillis: Long? = null,
    /**
     * Blocked clock windows. Empty = no window at all; there is no default
     * bedtime for a parent who never set one.
     */
    val windows: List<TimeWindow> = emptyList(),
    /**
     * Hide videos shorter than this many minutes, everywhere a video can be
     * listed — channel grids, Surprise, search, saved lists. Null = no rule.
     * Shorts never reach the app at all (only a channel's Videos tab is
     * fetched), so this is for the clip-length uploads that live alongside
     * real episodes. A video with an unknown (0) duration is never hidden.
     */
    val minVideoMinutes: Int? = null,
    /**
     * Parent timeout: all watching is off until this wall-clock moment (normally
     * the next midnight). A transient override, kept apart from the recurring
     * rules above so pausing never disturbs the configured schedule. Overrides
     * grants while active; the parent's Resume clears it.
     */
    val pausedUntilMillis: Long? = null,
    /**
     * Whose tally the daily budget is measured against. null — and any value
     * this build does not know — means this device's own minutes, which is how
     * every family works today. [BUDGET_SCOPE_SHARED] means one budget across
     * every device the kid watches on.
     *
     * A string rather than a boolean so a future third mode (school nights,
     * say) falls back to today's behaviour on builds that predate it, rather
     * than needing a second field to express "neither of the two I know". That
     * only holds while every reader asks [sharesBudget] instead of testing for
     * a value it recognises; guard 49 is what keeps it that way.
     *
     * Per kid through `Profile.limits`, family-wide through `Whitelist.limits`,
     * resolved by [Whitelist.limitsFor] like every other rule. It is a limits
     * *scalar*, so it rides `kid.rules|<id>` and `lim.rules` and introduces no
     * merge unit. Null serialises to nothing and hashes as nothing, so a
     * family that never touches it keeps its bytes and its fingerprint across
     * the build that added it.
     *
     * What it does **not** do: nothing here is per-device, and nothing here is
     * a counter. The minutes themselves live in their own document with their
     * own join, deliberately unnamed in this file (guard 44) — this is only
     * the parent's assertion about how to read them.
     */
    val budgetScope: String? = null
) {
    /**
     * Paused with no end — see [PAUSE_UNTIL_RESUMED].
     *
     * Asked in one place so no face re-spells the comparison; the same move
     * [sharesBudget] made, and for the same reason guard 49 exists.
     */
    val pausedIndefinitely: Boolean get() = pausedUntilMillis == PAUSE_UNTIL_RESUMED
    /**
     * The one question anything enforcing may ask of [budgetScope].
     *
     * Unknown values fall back to per-device here, in one place, rather than
     * at each of the sites that reads them — a second `== "shared"` written
     * somewhere else is how a build that meets a scope it does not know starts
     * answering two different ways in the same house. Guard 49 holds every
     * other file to this predicate.
     */
    val sharesBudget: Boolean get() = budgetScope == BUDGET_SCOPE_SHARED
}

/**
 * Parent-configured AI screening of new videos. Lives in the synced config so
 * each kid device can screen the feeds it fetches itself. Any OpenAI-compatible
 * chat-completions endpoint works (OpenRouter, OpenAI, Anthropic, Gemini, or a
 * local Ollama — the last keeps all data in the house).
 */
data class AiConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "https://openrouter.ai/api/v1",
    val model: String = "",
    val apiKey: String = "",
    /** Free-text house rules the model judges titles against. */
    val rules: String = "",
    val childAge: Int? = null,
    /** Bumped when rules/age/model change — cached verdicts for older versions are re-screened. */
    val rulesVersion: Int = 0,
    /**
     * What a pre-play check that could not finish means. Off (the default, and
     * what every family had before this field existed): the attempt plays
     * unchecked and nothing is cached, so an outage does not punish the kid.
     * On: the video is held as REVIEW and waits for the parent.
     *
     * A judging input, counted alongside the rules and the model: it decides
     * what verdict a device *stores*, and devices hand each other verdicts by
     * rules version — so two devices under different answers here are not
     * interchangeable sources for the same number.
     */
    val reviewIncompleteChecks: Boolean = false
)

data class Whitelist(
    val sources: List<WhitelistEntry>,
    /** Individual videos a parent has blocked with a leading '!' line. */
    val blockedVideoIds: Set<String>,
    val limits: Limits = Limits(),
    val ai: AiConfig = AiConfig(),
    /** Parent overrides: videos the AI blocked but a parent explicitly allowed. */
    val aiAllowedVideoIds: Set<String> = emptySet(),
    /**
     * The family's kids. Empty = pre-profile behavior everywhere: no picker,
     * the device is the kid, [limits] and [AiConfig.childAge] apply directly.
     */
    val profiles: List<Profile> = emptyList(),
    /**
     * Per-kid overlays from a long-press ruling ("fine for the 12-year-old,
     * not the 5-year-old"): videoId → the kids it's blocked/allowed for. A
     * plain tap uses the family-wide sets above instead.
     */
    val blockedFor: Map<String, Set<String>> = emptyMap(),
    val allowedFor: Map<String, Set<String>> = emptyMap(),
    /**
     * Device pairing-token → the kid that device is dedicated to. Devices not
     * listed are shared and show the who's-watching screen.
     *
     * Keyed by [PairingToken], the device's own identity; never an
     * [EnrolmentToken] — a hub before 1.0.7 filed assignments under one and
     * nothing read them.
     */
    val deviceProfiles: Map<PairingToken, String> = emptyMap(),
    /**
     * Watching is off on these devices until the instant named, keyed by the
     * device's own pairing token — the same key [deviceProfiles] uses, which is
     * what every device already reads itself out of the config by.
     *
     * A pause on a kid stops that child wherever they go; this stops one
     * SCREEN, whoever sits down at it. The television in the lounge goes off
     * for the evening without touching anybody's rules, which is a different
     * sentence from "Ada may not watch" and was the owner's ask: "we have the
     * ability to freeze or turn off watching for profiles but we should also be
     * able to have it for devces as well."
     *
     * [PAUSE_UNTIL_RESUMED] works here exactly as it does on a kid, so a screen
     * can be off until someone turns it back on rather than until midnight.
     *
     * Resolved by [limitsFor], and by nothing else: it arrives at every
     * enforcement path AS a pause, so no face has to learn a second kind. A
     * browser is not a paired device and has no token in here — the hub
     * therefore resolves with no device, and the console says so rather than
     * offering a switch that would do nothing.
     *
     * Its own merge unit, `dev.pause|<token>`, with ABSENT as the safe state and
     * a tombstone on resume: two parents, one pausing the lounge TV and one
     * reassigning it to another kid, must not collide on one stamp — which is
     * exactly why `kid` and `kid.pause` are two units and not one.
     *
     * Keyed by [PairingToken] like [deviceProfiles], and never by an
     * [EnrolmentToken], for the same reason.
     */
    val devicePaused: Map<PairingToken, Long> = emptyMap(),
    /**
     * The one parent device that builds the search index (its YouTube crawl is
     * rate-limit-expensive — doing it once per family, not once per admin
     * phone). null = never chosen: the next admin phone to see that claims it.
     *
     * A [PairingToken] or a [HubSelfToken] as its string — the one field that
     * holds either, so it stays a String; [MasterElection.decide] and
     * [MasterToken.heldBy] are the typed ways in. Never an [EnrolmentToken].
     */
    val masterDeviceToken: String? = null,
    /**
     * Auto-skip community-marked promotional stretches (SponsorBlock): sponsor
     * reads, merch plugs, intros/outros, "subscribe" pleas. On by default —
     * this is the ad-free promise of the app extended to baked-in ads — with
     * a parent switch in settings.
     */
    val sponsorSkip: Boolean = true,
    /**
     * When a video the kid picked ends, line up the next unwatched one from
     * the same channel behind the Up next countdown — the "there is always
     * something next" YouTube trains kids to expect, kept inside the
     * whitelist. On by default with a parent switch; screen-time rules cap it
     * exactly as they cap anything else.
     */
    val autoplayNext: Boolean = true,
    /**
     * Whether the home screen offers "More like what you watch" — older videos
     * from the family's own channels, ranked against what this kid has already
     * watched. Nothing leaves the device to build it and no view counts are
     * involved; see `suggestionsFor`.
     */
    val suggestSimilar: Boolean = true,
    /**
     * How a channel's page is arranged for the kid — one of [CHANNEL_LAYOUTS]:
     * "newest" (the upload feed), "popular" (the same videos ordered by
     * YouTube's view count, never shown). A value this build does not know
     * reads as newest. Family-wide; a parent setting.
     */
    val channelLayout: String = CHANNEL_LAYOUT_NEWEST,
    /**
     * How the home screen's channel row (and the Channels tab) is ordered —
     * one of [CHANNEL_ORDERS]: "watched" (most-opened first, the default),
     * "alpha" and its reverse "alphaDesc", or "random" (reshuffled on every
     * refresh, for the kid who always picks the first tile).
     */
    val channelOrder: String = CHANNEL_ORDER_WATCHED,
    /**
     * Family-wide screen-off listening rate, percent (one of
     * [LISTEN_MULTIPLIERS]). Null = the feature is off: locking the phone
     * pauses playback, exactly the pre-listen behavior — no hidden default
     * rate. Set, audio keeps playing with the screen off and those minutes
     * drain at [listenDrainPercent]. Phones only: a TV can't play with its
     * panel off, so TVs ignore it.
     */
    val listenPercent: Int? = null,
    /**
     * Playback quality ceiling on TVs and on phones/tablets, in pixels of
     * height; null = Auto (the connection-and-device pick). See
     * [PLAYBACK_QUALITIES]. A device applies the one that matches its own
     * form factor, and the kid can still change it for the video they are
     * watching from the player.
     */
    val qualityTv: Int? = null,
    val qualityPhone: Int? = null,
    /**
     * Videos a grid shows before a "Show more" button; null = all of them.
     * See [PAGE_SIZES].
     */
    val pageSize: Int? = null,
    /**
     * Show how long ago a video came out ("3 days ago") under its title, the
     * way every video app does. Off by default: it is one more thing on a
     * tile a small child has to read past, and a family that doesn't care
     * about recency shouldn't have it. A video whose date the extractor
     * didn't carry shows nothing rather than a guess.
     */
    val showVideoAge: Boolean = false,
    /**
     * The family's home time zone, as an IANA id ("Pacific/Auckland"). Null =
     * every device uses its own, which is how every family works today.
     *
     * It exists because a day is a *bucket*, and a shared count only adds up
     * while every device buckets alike. A television in the living room and a
     * tablet in a hotel room are in the same family and not in the same day,
     * and neither of them is wrong — so the family says which day it means,
     * once, in the one document both of them already hold.
     *
     * The reader that needs it most is the one with no answer of its own: a
     * container runs UTC and the family does not, so the hub takes the day it
     * windows the watch ledger by from this field rather than from its own
     * locale. Guard 27 permits it exactly that — `ZoneId.of` on a value that
     * came out of the config, and nothing else. (The ledger itself is named
     * nowhere in this file on purpose: it is a counter, it is not in this
     * document, and guard 44 holds the two apart.)
     *
     * A string rather than an offset because an offset is wrong twice a year.
     * Unknown or malformed ids fall back to the device's own zone
     * ([FamilyDay.zoneOf]) rather than throwing: a typo on a phone must not
     * take a television off the air.
     *
     * A device's day follows it too (10.2: SessionGuard's mirror carries it),
     * and a parent names it on either face (the home-zone control: the
     * phone's Kids page, the console's Kids page and its banner). The phone
     * fills in its own the first time a save finds a rule that needs one
     * ([needsHomeZone], decided in ConfigStore.save); nothing ever clears it.
     */
    val homeZone: String? = null,
    /**
     * Extra minutes parents have handed out ("Add time"), one entry per tap.
     * In the config so a device that slept through the tap finds them at its
     * next sync; the direct LAN grant is only the fast path, and it carries
     * the same id so nothing counts a tap twice. Only today's count on a
     * device ([grantsFor]); days that have passed are tombstoned by the
     * stamper on the next save. See [Grant].
     */
    val grants: List<Grant> = emptyList(),
    /**
     * The home screen's pinned hero, every kid's row in one list — one [Pin]
     * per card, [pinsFor] picks a kid's. Set from the phone's pin editor
     * (`SettingsPins.kt`) and from the console (`HubWeb.normalisedPins`),
     * both through `Pins.withRow` (guard 42). The field shipped a release
     * before its editor so the fleet already agreed on the bytes, which is
     * why an empty list must write nothing and hash as nothing
     * (`PinsConfigTest`). See [Pin] for why it is shaped as it is.
     */
    val pins: List<Pin> = emptyList(),
    /**
     * How each kid's home screen is arranged — which shelves, in what order,
     * drawn or not — one [HomeRow] per shelf per home; [homeRowsFor]
     * resolves a viewer's. Empty is the default layout (`HOME_SHELVES`), and
     * an empty list writes nothing and hashes as nothing, for the reason the
     * pinned hero's does (`HomeRowsConfigTest`). See [HomeRow].
     */
    val homeRows: List<HomeRow> = emptyList(),
    /**
     * Sync bookkeeping: when each part of this config was last edited, what
     * has been deleted, and the recent change log. Never enforced, never read
     * by a screen — it exists so two parents' edits can be merged instead of
     * one silently overwriting the other, and so "why did the TV change?" is
     * answerable. Deliberately last, and deliberately excluded from
     * [ConfigJson.fingerprint]; see `docs/archive/PLAN-sync.md`.
     */
    val sync: SyncMeta = SyncMeta.EMPTY
) {
    fun profile(id: String?): Profile? = profiles.firstOrNull { it.id == id }

    /** The grants that give [profileId] extra minutes on [date] — see [Grants.forKid]. */
    fun grantsFor(profileId: String?, date: String): List<Grant> = Grants.forKid(grants, profileId, date)

    /**
     * Effective screen-time rules for one kid. Two pauses can apply: the
     * kid's own ("pause today" on their page) and the family-wide "pause
     * everyone". Whichever runs later wins — a per-kid Resume must not undo a
     * whole-family timeout, and vice versa.
     *
     * [deviceId] is a [PairingToken], so a kid id passed in its place - two
     * adjacent nullable parameters - no longer compiles.
     */
    fun limitsFor(profileId: String?, deviceId: PairingToken? = null): Limits {
        val base = profile(profileId)?.limits ?: limits
        // Three pauses can be in force at once and the LATEST wins, which is
        // the rule this function already applied to the first two: a parent who
        // stops one child until Sunday is not undone by the family pause ending
        // at midnight, and neither is undone by the lounge television being on.
        //
        // The family's only counts when a kid resolved - with no profile, `base`
        // IS the family's limits and its pause is already in there.
        val family = if (profile(profileId) == null) 0L else (limits.pausedUntilMillis ?: 0L)
        val own = base.pausedUntilMillis ?: 0L
        val device = deviceId?.let { devicePaused[it] } ?: 0L
        val latest = maxOf(family, own, device)
        // Unchanged when nothing is paused, so the common path still hands back
        // the very object the caller would have got before this existed.
        return if (latest <= 0L) base else base.copy(pausedUntilMillis = latest)
    }

    /**
     * Whether a rule in this family waits on a home zone it has not got: a
     * bedtime or a daily budget, for the family or any kid, and no zone that
     * [FamilyDay.zoneOrNull] can read.
     *
     * One predicate for the three places that ask it - the phone's fill
     * (ConfigStore.save), the console's banner, and the hub's refusal
     * (ScreenTime's NEEDS_HOME_ZONE, through [Budget.dayMatters]) - so the
     * banner a parent reads and the refusal a child meets cannot disagree.
     * A name nobody can read is no zone, because every reader resolves it
     * that way. Read-only: not a field, not serialized, not stamped.
     */
    fun needsHomeZone(): Boolean =
        FamilyDay.zoneOrNull(homeZone) == null && Budget.dayMatters(limits, profiles.map { it.limits })

    /**
     * [needsHomeZone] for one kid, on the rules [limitsFor] resolves for
     * them: which kid a browser cannot play for, and which name the console
     * puts in its sentence.
     */
    fun needsHomeZoneFor(profileId: String?): Boolean =
        FamilyDay.zoneOrNull(homeZone) == null && Budget.dayMatters(limitsFor(profileId))

    /**
     * The pinned hero for one kid, in the parent's order. Resolved the way
     * [limitsFor] resolves rules and by no second rule: a kid who exists
     * gets their own row and nothing else, and a profile id that resolves to
     * nobody — a household with no profiles, a device dedicated to a kid
     * since removed — gets the family's own row, the cards with no kid.
     */
    fun pinsFor(profileId: String?): List<Pin> {
        val p = profile(profileId) ?: return Pins.ordered(pins.filter { it.kidId == null })
        return Pins.ordered(pins.filter { it.kidId == p.id })
    }

    /**
     * The home screen's shelves for one kid, in the parent's order and
     * reconciled against this build's catalogue — ready to draw. Resolved the
     * way [pinsFor] is: a kid who exists gets their own arrangement, anyone
     * else the family's; a home nobody has arranged is the default layout.
     */
    fun homeRowsFor(profileId: String?): List<io.yosemitekids.app.ui.HomeSection> =
        HomeRows.sections(homeRows, profile(profileId)?.id)

    fun isBlockedFor(videoId: String?, profileId: String?): Boolean {
        videoId ?: return false
        if (videoId in blockedVideoIds) return true
        return profileId != null && profileId in blockedFor[videoId].orEmpty()
    }

    /**
     * Parent blocks that apply to this kid, family-wide and their own, as one
     * set: what `KidFilter` tests every row against. The per-kid map is
     * folded here, once per config, so a shelf asks a membership question per
     * video instead of walking [blockedFor] per video. Mirrors [allowedIdsFor];
     * agrees with [isBlockedFor] for every id and kid (KidFilterTest).
     */
    fun blockedIdsFor(profileId: String?): Set<String> =
        if (profileId == null) blockedVideoIds
        else blockedVideoIds + blockedFor.filterValues { profileId in it }.keys

    /** Parent allow-overrides that apply to this kid (feeds the screener). */
    fun allowedIdsFor(profileId: String?): Set<String> =
        if (profileId == null) aiAllowedVideoIds
        else aiAllowedVideoIds + allowedFor.filterValues { profileId in it }.keys

    /**
     * This document with every reference to a kid outside [valid] resolved
     * by [KidRefs]: a channel's list through [KidRefs.scrub], a per-kid ruling
     * and a device's assignment dropped. The model twin of
     * `ConfigMerge.scrubReferences`, and `ConfigStamp.stamped` is its caller,
     * so a removed kid is resolved in the write that removed them (guard 85).
     * This very object when nothing names a kid outside [valid], which is
     * every save but the one that removes a kid.
     */
    fun withKidRefsTo(valid: Set<String>): Whitelist {
        val src = sources.map { e ->
            val scrubbed = KidRefs.scrub(e.profileIds, valid)
            if (scrubbed == e.profileIds) e else e.copy(profileIds = scrubbed)
        }
        fun overlay(m: Map<String, Set<String>>) =
            m.mapValues { (_, kids) -> KidRefs.live(kids, valid) }.filterValues { it.isNotEmpty() }
        val blocked = overlay(blockedFor)
        val allowed = overlay(allowedFor)
        val devices = deviceProfiles.filterValues { it in valid }
        if (src == sources && blocked == blockedFor && allowed == allowedFor && devices == deviceProfiles) return this
        return copy(sources = src, blockedFor = blocked, allowedFor = allowed, deviceProfiles = devices)
    }

    /** The channels no kid of this family can see: the Reserved tab, on both faces. */
    fun reservedSources(): List<WhitelistEntry> {
        val kids = profiles.map { it.id }.toSet()
        return sources.filter { KidRefs.reserved(it.profileIds, kids) }
    }
}

/**
 * Parses the parent-maintained list: pure text → Whitelist, free of Android
 * deps so it is unit-testable.
 *
 * File format, one entry per line ('#' starts a comment, blanks ignored):
 *   UC...                        a whole channel (24-char channel ID)
 *   PL... / UU... / OLAK...      a single playlist
 *   @handle                      a channel by its handle
 *   https://youtube.com/...      any channel or playlist URL, pasted as-is:
 *                                /channel/UC..., /user/name, /c/name, /@handle,
 *                                /playlist?list=PL...
 *   ! <videoId or URL>           block one specific video even inside an allowed source
 * Any entry may carry an optional "| Display Name" suffix.
 */
object WhitelistParser {

    private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{22}$")
    private val PLAYLIST_ID = Regex("^(PL|UU|FL|OLAK5uy_)[A-Za-z0-9_-]{10,}$")
    private val VIDEO_ID = Regex("^[A-Za-z0-9_-]{11}$")
    private val HANDLE = Regex("^@[A-Za-z0-9._-]{3,}$")

    /** youtube.com / www. / m. / music., with or without scheme. */
    private val YT_HOST = Regex("^(https?://)?((www|m|music)\\.)?youtube\\.com/", RegexOption.IGNORE_CASE)
    private val V_PARAM = Regex("[?&]v=([A-Za-z0-9_-]{11})")
    private val LIST_PARAM = Regex("[?&]list=([A-Za-z0-9_-]+)")

    fun parse(text: String): Whitelist {
        val sources = mutableListOf<WhitelistEntry>()
        val blocked = mutableSetOf<String>()

        text.lineSequence()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .forEach { line ->
                if (line.startsWith("!")) {
                    blockedVideoId(line.removePrefix("!").trim())?.let { blocked += it }
                    return@forEach
                }
                val token = line.substringBefore('|').trim()
                val label = line.substringAfter('|', "").trim().ifEmpty { null }
                entryFor(token, label)?.let { sources += it }
            }

        // Screen-time rules are set only via the settings UI — files carry links.
        return Whitelist(sources.distinctBy { it.id }, blocked)
    }

    private fun blockedVideoId(token: String): String? =
        V_PARAM.find(token)?.groupValues?.get(1)
            ?: token.substringAfterLast("youtu.be/", "").substringBefore('?')
                .takeIf { VIDEO_ID.matches(it) }
            ?: token.takeIf { VIDEO_ID.matches(it) }

    /** Accepts bare IDs, handles, and any YouTube channel/playlist URL. */
    private fun entryFor(token: String, label: String?): WhitelistEntry? {
        // Bare IDs and handles first — the common, unambiguous cases.
        when {
            CHANNEL_ID.matches(token) ->
                return WhitelistEntry(token, channelUrl(token), label, SourceKind.CHANNEL)
            PLAYLIST_ID.matches(token) ->
                return WhitelistEntry(token, playlistUrl(token), label, SourceKind.PLAYLIST)
            HANDLE.matches(token) ->
                return WhitelistEntry(token, "https://www.youtube.com/$token", label, SourceKind.CHANNEL)
        }

        if (!YT_HOST.containsMatchIn(token)) return null

        // A ?list= playlist URL (watch?v=..&list=.. counts as a playlist too).
        LIST_PARAM.find(token)?.groupValues?.get(1)?.let { listId ->
            if (PLAYLIST_ID.matches(listId)) {
                return WhitelistEntry(listId, playlistUrl(listId), label, SourceKind.PLAYLIST)
            }
        }

        // Channel URL forms: /channel/UC..., /user/name, /c/name, /@handle
        val path = token.replace(YT_HOST, "").substringBefore('?').substringBefore('#').trimEnd('/')
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null

        return when {
            segments[0] == "channel" && segments.size >= 2 && CHANNEL_ID.matches(segments[1]) ->
                WhitelistEntry(segments[1], channelUrl(segments[1]), label, SourceKind.CHANNEL)

            segments[0].startsWith("@") ->
                WhitelistEntry(
                    segments[0], "https://www.youtube.com/${segments[0]}", label, SourceKind.CHANNEL
                )

            (segments[0] == "user" || segments[0] == "c") && segments.size >= 2 ->
                WhitelistEntry(
                    "${segments[0]}/${segments[1]}",
                    "https://www.youtube.com/${segments[0]}/${segments[1]}",
                    label,
                    SourceKind.CHANNEL
                )

            else -> null
        }
    }

    private fun channelUrl(id: String) = "https://www.youtube.com/channel/$id"
    private fun playlistUrl(id: String) = "https://www.youtube.com/playlist?list=$id"
}

/**
 * Whitelist → text in the same file format WhitelistParser reads, so an export
 * can be shared with another parent (file import or per-line paste) or kept as
 * a backup. Screen-time rules are UI-managed, never file-driven — they are
 * written as comments only, for the human reading the file.
 */
object WhitelistExporter {

    fun toText(w: Whitelist, exportedOn: String? = null): String = buildString {
        append("# Yosemite Kids whitelist")
        exportedOn?.let { append(" — exported ").append(it) }
        append('\n')
        append("# Open this file with Settings → \"App, hub & backup\" → \"Import from file\",\n")
        append("# or paste entries one by one under \"Channels & playlists\".\n\n")

        w.sources.forEach { e ->
            append(e.url)
            // '#' starts a comment and '|' separates the label — keep labels clear of both.
            e.label?.filterNot { it == '#' || it == '|' }?.trim()?.ifEmpty { null }
                ?.let { append(" | ").append(it) }
            // Reference only, like the limits below — multipliers are UI-managed
            // and sync device-to-device, not through files.
            if (e.timeMultiplierPercent != 100) {
                append("  # screen time ")
                append(if (e.timeMultiplierPercent == 0) "FREE" else "${e.timeMultiplierPercent}%")
            }
            // Reference only, like the multiplier: notes are UI-managed and
            // sync device-to-device, not through files.
            e.aiNote?.trim()?.ifEmpty { null }?.let {
                append("  # AI note: ").append(it.replace('\n', ' '))
            }
            append('\n')
        }

        if (w.blockedVideoIds.isNotEmpty()) {
            append("\n# Blocked videos:\n")
            w.blockedVideoIds.sorted().forEach { append("! ").append(it).append('\n') }
        }

        limitsComment(w.limits)?.let { append('\n').append(it) }

        w.listenPercent?.let {
            append("\n# Listening with the screen off (reference only — set in the settings UI): ")
            append(if (it == 0) "FREE" else "$it%")
            append('\n')
        }
    }

    private fun limitsComment(l: Limits): String? {
        val lines = buildList {
            l.sessionMinutes?.let { add("time per session: $it min") }
            l.weekdaySessions?.let { add("weekday sessions: $it") }
            l.weekendSessions?.let { add("weekend sessions: $it") }
            l.breakMinutes?.let { add("break between sessions: $it min") }
            l.minVideoMinutes?.let { add("hide videos shorter than: $it min") }
            l.windows.forEach { w ->
                add(
                    "${w.label.lowercase()}: ${clock(w.startMin)}–${clock(w.endMin)} " +
                        "(${dayNames(w.days)})" +
                        if (w.allowListening) ", listening still allowed" else ""
                )
            }
        }
        if (lines.isEmpty()) return null
        return "# Screen time (reference only — set these in the settings UI):\n" +
            lines.joinToString("") { "#   $it\n" }
    }

    private fun clock(minOfDay: Int) = "%d:%02d".format(minOfDay / 60, minOfDay % 60)

    private fun dayNames(days: Set<Int>): String = when (days) {
        ALL_DAYS -> "every day"
        WEEKDAYS -> "Mon–Fri"
        WEEKEND_DAYS -> "weekends"
        else -> days.sorted().joinToString(", ") { DAY_LABELS[it - 1] }
    }
}
