package io.yosemitekids.app.data

/**
 * A parent's answers about single videos, the four sets of the document that
 * hold them, taken out as one value so a ruling is decided without the rest.
 *
 * Polarity is the merge's, not this file's (sync skill section 3): [blocked]
 * (`blk|`) and [blockedFor] (`for|`) fail PRESENT, so a lift needs the proof
 * of having held the block, which every face that rules here does; [allowed]
 * (`allow|`) and [allowedFor] (`afor|`) fail ABSENT. Nothing here is a new
 * unit or a new field: an older peer reads every ruling this writes.
 */
data class Rulings(
    /** Blocked for everyone: `Whitelist.blockedVideoIds`. */
    val blocked: Set<String>,
    /** Allowed over the AI for everyone: `Whitelist.aiAllowedVideoIds`. */
    val allowed: Set<String>,
    /** Video id to the kids it is blocked for. */
    val blockedFor: Map<String, Set<String>>,
    /** Video id to the kids it is allowed for. */
    val allowedFor: Map<String, Set<String>>
) {
    fun applyTo(w: Whitelist): Whitelist = w.copy(
        blockedVideoIds = blocked,
        aiAllowedVideoIds = allowed,
        blockedFor = blockedFor,
        allowedFor = allowedFor
    )

    companion object {
        fun of(w: Whitelist) = Rulings(w.blockedVideoIds, w.aiAllowedVideoIds, w.blockedFor, w.allowedFor)
    }
}

/**
 * The one place a ruling on one video becomes the four sets, on every face:
 * the phone's review queue and blocked pile, and the hub's `/api/rule` for
 * the console's buttons and chips (guard 87).
 *
 * Two faces spelled this by hand and each got it wrong a different way. The
 * phone wrote `allowedFor + (id to kids)`, so an allow for one kid sat behind
 * a family block that `Whitelist.isBlockedFor` reads first and never took
 * effect, and a second ruling silently replaced the first. The console
 * toggled raw map entries with the same dead allow, and drew its chips from
 * the raw maps, so a family-blocked video showed no kid as blocked.
 *
 * The rules, which the tests pin:
 * - An answer is the **exact set** for that kind of ruling: what the parent
 *   ticks replaces what was in force, so one kid's ruling can be taken back.
 *   Null, or every kid, is the family answer.
 * - A kid is never both blocked and allowed for one video: turning one on
 *   clears the other, because the block would win and the chip would lie.
 * - A family Allow lifts every block on the video, per kid ones included.
 * - Allowing some kids a video the family blocked turns the block into a
 *   per-kid block for each of the others. The format cannot say "everyone
 *   but Leo", so a kid added later is **not** blocked - screening still
 *   judges it for them - and both faces say so ([SettingsSurface.RULING_SPLIT_NOTE]).
 * - A family Block keeps the per-kid blocks, the safe direction.
 * - Every map drops a video whose kid set becomes empty, which is what the
 *   document said before anyone ruled.
 *
 * [kids] is the family's kids as the caller holds them; an id outside it is
 * not an answer, and a kid-less family has only the family answer.
 */
object VideoRulings {

    /** The kids [v] is blocked for right now: every kid under a family block. */
    fun blockedKids(r: Rulings, v: String, kids: Set<String>): Set<String> {
        if (v in r.blocked) return kids
        val listed = r.blockedFor[v].orEmpty()
        return kids.filterTo(LinkedHashSet()) { it in listed }
    }

    /** The kids [v] is allowed for right now, read through any block, which wins. */
    fun allowedKids(r: Rulings, v: String, kids: Set<String>): Set<String> {
        val held = blockedKids(r, v, kids)
        val listed = r.allowedFor[v].orEmpty()
        return kids.filterTo(LinkedHashSet()) { it !in held && (v in r.allowed || it in listed) }
    }

    /** Allow [v] for [forKids] (null: everyone). An empty answer changes nothing. */
    fun allow(r: Rulings, v: String, forKids: Set<String>?, kids: Set<String>): Rulings {
        val some = answer(forKids, kids) ?: return r
        if (some.isEmpty()) {
            return Rulings(r.blocked - v, r.allowed + v, r.blockedFor - v, r.allowedFor - v)
        }
        val wasFor = r.blockedFor[v].orEmpty()
        // The conversion: a family block becomes a block for each kid not
        // allowed, because the document has no way to say "all but these".
        val stillFor = if (v in r.blocked) (wasFor + (kids - some)) - some else wasFor - some
        return Rulings(
            r.blocked - v,
            r.allowed - v,
            r.blockedFor.withKids(v, stillFor),
            r.allowedFor.withKids(v, some)
        )
    }

    /** Block [v] for [forKids] (null: everyone). An empty answer changes nothing. */
    fun block(r: Rulings, v: String, forKids: Set<String>?, kids: Set<String>): Rulings {
        val some = answer(forKids, kids) ?: return r
        if (some.isEmpty()) {
            return Rulings(r.blocked + v, r.allowed - v, r.blockedFor, r.allowedFor - v)
        }
        // Narrows a family block to these kids: a lift the stamper records
        // with its proof, since the face doing it holds the block.
        return Rulings(
            r.blocked - v,
            r.allowed,
            r.blockedFor.withKids(v, some),
            r.allowedFor.withKids(v, r.allowedFor[v].orEmpty() - some)
        )
    }

    /** Takes every allow off [v], family and per kid. */
    fun clearAllows(r: Rulings, v: String): Rulings = r.copy(allowed = r.allowed - v, allowedFor = r.allowedFor - v)

    /** Takes every block off [v], family and per kid. */
    fun clearBlocks(r: Rulings, v: String): Rulings = r.copy(blocked = r.blocked - v, blockedFor = r.blockedFor - v)

    /**
     * One chip pressed: [kid] goes on or off the kids [v] is allowed (or
     * blocked) for, as that is in force now. The last kid off clears that
     * kind of ruling; every kid on is the family answer.
     *
     * [on] is the state the chip will show - what the parent pressed for -
     * and a chip already in that state changes nothing. A page a moment
     * behind draws a chip off that a co-parent has since turned on, and a
     * flip of what is in force would then undo the very ruling both parents
     * wanted; a double tap would undo itself. Null flips, for a console page
     * cached before [on] was sent: pressing twice then puts back what the
     * chip drew, except over a family block, which the first press has
     * already split per kid.
     */
    fun toggle(r: Rulings, v: String, kid: String, allow: Boolean, kids: Set<String>, on: Boolean? = null): Rulings {
        if (kid !in kids) return r
        val now = if (allow) allowedKids(r, v, kids) else blockedKids(r, v, kids)
        val want = on ?: (kid !in now)
        if (want == (kid in now)) return r
        val next = if (want) now + kid else now - kid
        return when {
            next.isEmpty() -> if (allow) clearAllows(r, v) else clearBlocks(r, v)
            next.size == kids.size -> if (allow) allow(r, v, null, kids) else block(r, v, null, kids)
            else -> if (allow) allow(r, v, next, kids) else block(r, v, next, kids)
        }
    }

    /**
     * What an answer means: the empty set for the family answer (nobody
     * named, or every kid), the kids named who exist otherwise, and null for
     * no answer at all (an empty pick, or only ids that are not kids).
     */
    private fun answer(forKids: Set<String>?, kids: Set<String>): Set<String>? {
        if (forKids == null) return emptySet()
        val some = kids.filterTo(LinkedHashSet()) { it in forKids }
        return when {
            some.isEmpty() -> null
            some.size == kids.size -> emptySet()
            else -> some
        }
    }

    private fun Map<String, Set<String>>.withKids(v: String, these: Set<String>): Map<String, Set<String>> =
        if (these.isEmpty()) this - v else this + (v to these)
}
