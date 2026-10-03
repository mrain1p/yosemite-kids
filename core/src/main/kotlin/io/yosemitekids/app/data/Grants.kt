package io.yosemitekids.app.data

/**
 * One "Add time" tap: extra minutes for one day, for one kid or for everyone.
 *
 * Carried in the config rather than fired at devices over the LAN, so it
 * travels by every path a config does — the push, the hub, the fifteen-minute
 * worker, the merge — and a television that was asleep when the parent tapped
 * still finds the minutes when it wakes. The direct `POST /grant` remains as
 * the fast path for a device that is awake, and for builds that predate this
 * field; it carries the same [id], so a device counts a tap once however
 * many ways it hears about it.
 *
 * Each tap is its own entry with its own id, and the merge unit is
 * `grant|<id>` (absent when in doubt, like a channel). Two phones granting on
 * the same day are therefore two units that both land and simply add up,
 * where a single per-kid "bonus for today" value would keep whichever was
 * stamped later and lose the other without a word.
 */
data class Grant(
    /** 8 hex, minted at the tap — [Profile.newId]'s shape. Never reused. */
    val id: String,
    /** The kid the minutes are for; null means everyone (a family with no kids set up). */
    val kidId: String?,
    /**
     * The family's calendar day at the tap, `yyyy-MM-dd`: in `homeZone` when
     * a parent has named one, as every enforcer reads its day, else in the
     * granting phone's own zone. (The console still dates one by the parent's
     * browser, bounded by the hub.) Text, compared as text: a grant counts on
     * the day it names and on no other, and a day that has passed is
     * tombstoned by the stamper on the next save. The merge itself never reads
     * a clock, so it never decides expiry.
     */
    val date: String,
    val minutes: Int,
    /**
     * The granting face's wall clock at the tap. Shown to a parent, and where
     * the hub starts the grant's window pass ([Grants.passUntil]), which is
     * why a tap the hub's clock has not reached yet waives nothing there. The
     * merge orders by its stamp, never by this.
     */
    val at: Long
)

/**
 * The pure half of grants — what counts today, and what is new.
 *
 * Deliberately calendar-free: a grant counts on the day it *names*, compared
 * as text, and the day itself is minted by [FamilyDay] so every bucket in the
 * app is spelled the same way. Nothing here reaches for `java.time`, and
 * guard 43 keeps it that way.
 */
object Grants {

    /**
     * The grants that count for [profileId] on [date]: their own, plus any
     * made for everyone. A grant naming a kid this device has never heard of
     * counts for nobody here and harms nothing — it may precede the push that
     * introduces the kid, exactly as the LAN route allows.
     */
    fun forKid(grants: List<Grant>, profileId: String?, date: String): List<Grant> =
        grants.filter { it.date == date && (it.kidId == null || it.kidId == profileId) }

    /** Extra minutes [profileId] has on [date], every grant summed. */
    fun minutesFor(grants: List<Grant>, profileId: String?, date: String): Int =
        forKid(grants, profileId, date).sumOf { it.minutes }

    /**
     * Of [incoming], the grants [known] has not seen — by id, never by value.
     * This is what stops the LAN fast path and the config counting one tap
     * twice: whichever arrives second finds the id and adds nothing.
     */
    fun unseen(known: List<Grant>, incoming: List<Grant>): List<Grant> {
        val seen = known.map { it.id }.toSet()
        return incoming.filter { it.id !in seen }
    }

    /** Whether a grant dated [date] belongs to a day before [today]. */
    fun expired(date: String, today: String): Boolean = date < today

    /**
     * Where a window pass ends after another grant of [minutes] heard at
     * [now]. Grants stack: a second 15 during bedtime buys 30, matching the
     * daily bonus (a plain sum in `Budget.bonusMs`) and what the parent's
     * stats then report. A lapsed pass counts from now, not from when it
     * ended — nothing is owed for the time in between.
     */
    fun extendPass(existingUntil: Long, now: Long, minutes: Int): Long =
        maxOf(existingUntil, now) + minutes * 60_000L

    /**
     * The window pass today's grants add up to, folded in tap order from each
     * tap's own [Grant.at]; 0 when there are none.
     *
     * The same fold a device runs, from a different start. A device starts
     * each pass when *it* hears the grant (`SessionGuard.lift`): a television
     * that wakes ten minutes after "20 more minutes" still gives twenty, which
     * is what the parent meant, and an older phone's id-less grant never
     * reaches the config at all — so a device keeps its own copy. The hub
     * never sleeps, so the tap is when it heard; and folding from the tap
     * means a hub that restarts mid-evening does not re-open tonight's bedtime
     * for every grant made today. No clock read here (guard 43): the instants
     * are the grants' own, and [now] is the caller's.
     *
     * A tap dated after [now] is skipped until [now] reaches it. Its instant
     * is the granting phone's own wall clock, and nothing bounds it: a phone
     * an hour fast would otherwise waive bedtime from the real tap until an
     * hour and fifteen minutes later. Clamping its start to [now] would not
     * help, since this runs on every request and the pass would move with
     * the clock. So a fast-clocked tap waives nothing until this box's clock
     * reaches it, and then at most the minutes granted; its minutes still
     * count toward the day through `Budget.bonusMs`.
     */
    fun passUntil(grantsToday: List<Grant>, now: Long): Long =
        grantsToday.filter { it.at <= now }.sortedBy { it.at }
            .fold(0L) { until, g -> extendPass(until, g.at, g.minutes) }

    /** Who a grant is for, in the family's words — for the change log and the diff. */
    fun whose(grant: Grant, profiles: List<Profile>): String =
        grant.kidId?.let { id -> profiles.firstOrNull { it.id == id }?.name ?: "a kid" } ?: "everyone"
}

