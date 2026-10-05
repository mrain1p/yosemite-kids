package io.yosemitekids.hub

import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.CatalogueQueue
import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.KidFilter
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.Whitelist
import java.util.concurrent.ConcurrentHashMap

/**
 * The hub's catalogue, handed out to be screened, and how much of it the
 * browser still cannot show.
 *
 * With screening on, the browser shows an indexed video only once a current
 * verdict clears it. This box mints none - it reaches YouTube and nothing
 * else (guard 7) - so a parent's phone that turned on "Also screen the hub's
 * catalogue" asks here for a batch (`GET /index-unscreened`), screens it
 * with its own key, and posts the verdicts back through `POST /verdicts`,
 * the way it already posts its own. What waits is [CatalogueQueue.waiting]:
 * this class adds who holds which rows, and the count.
 *
 * ### Leases
 *
 * Each row handed out is that caller's for [CatalogueQueue.LEASE_MS]: two
 * co-parents' phones that both opted in would otherwise be handed, and pay
 * for, the same thirty videos. A row handed out
 * [CatalogueQueue.MAX_LEASES_PER_DAY] times with no answer waits out the day,
 * so a phone that takes rows and never answers them (a model that returns
 * nothing usable, a key that ran dry) costs three calls per row per day, not
 * one a quarter hour for ever. Leases live in memory: a restart between a
 * lease and its answer can hand one batch out twice, which is one duplicate
 * call, and a record outlives its lease by a day so a late answer still
 * matches it.
 *
 * ### Adoption
 *
 * `POST /verdicts` never overwrites a verdict this box holds, so an exchange
 * settles rather than ping-ponging. That rule alone made a channel-note edit
 * a paid loop: the edit makes the held ALLOWs stale, the queue lists them
 * again, a phone screens them, and the answers are refused because a verdict
 * is held. [answers] is the exception, and it is narrow: the catalogue's
 * answer, to a row this hub leased, under that lease's rules and note, over a
 * held verdict that is not current for them. The lease is this hub's own
 * record of the question it asked, so adoption only ever moves toward the
 * hub's current config, and cannot loop between two devices whose configs
 * lag behind it.
 *
 * ### Lock-free, on purpose
 *
 * [answers] is asked inside ScreeningStore's lock, and [lease] reads the
 * store. A monitor here, held while [lease] read the store, would deadlock
 * against an import that holds the store's lock and asks [answers]. So the
 * leases are a ConcurrentHashMap and nothing here takes a monitor.
 *
 * ### The count
 *
 * [summary] is what the console says. Counting walks every source in the
 * index, and `/api/state` polls every twenty seconds while the console is
 * open, so a count is kept for [SUMMARY_MS] and dropped when an import
 * adopts anything ([invalidate]). [bySource], each channel's tally for the
 * console's channel list, is kept by the same rule.
 */
class HubCatalogue(
    private val index: ChannelIndex,
    private val screening: ScreeningStore,
    /** The family's notes, one per uploader: HubPolicy.notes, so the queue and the browser agree on what is current. */
    private val notes: (Whitelist) -> Map<String, String>,
    /** Current verdicts past which nothing more is offered. A parameter so a test need not hold twenty thousand. */
    val ceiling: Int = CatalogueQueue.CEILING,
    private val now: () -> Long
) {

    /** Who holds a row, until when, and the question it was handed out under. */
    data class Lease(
        val by: String,
        val until: Long,
        val rulesVersion: Int,
        val noteHash: Int,
        /** Times handed out for this question since [firstAt]. */
        val count: Int,
        val firstAt: Long
    )

    /** The console's numbers: what waits, whether the hub is full, what waits out the day. */
    data class Summary(
        val rulesVersion: Int,
        val waiting: Int,
        val full: Boolean,
        val setAside: Int,
        val at: Long
    )

    private val leases = ConcurrentHashMap<String, Lease>()

    @Volatile private var memo: Summary? = null

    /** [bySource]'s answer, what it was counted against, and when. */
    private data class Tallies(val key: Any, val at: Long, val by: Map<String, KidFilter.Tally>)

    @Volatile private var tallies: Tallies? = null

    /** Which phone last took rows, by its enrolment's name, and when: the console says who is screening. */
    @Volatile var volunteer: Pair<String, Long>? = null
        private set

    /**
     * Up to [limit] waiting rows for [by], each leased to it, and the counts.
     *
     * Nothing is handed out when the hub is [full], when [hubScreens] (a hub
     * screening its own catalogue, which no hub does yet), or for a [limit]
     * of 0, which is how the AI page asks how many wait without taking any.
     */
    fun lease(config: Whitelist, by: String, limit: Int, hubScreens: Boolean = false): CatalogueQueue.Page {
        val t = now()
        leases.entries.removeIf { (_, l) -> l.until <= t && t - l.firstAt >= CatalogueQueue.DAY_MS }
        val rv = config.ai.rulesVersion
        val all = CatalogueQueue.waiting(config, index::loadSource, screening, notes(config))
        val full = screening.screenedCount(rv) >= ceiling
        val won = ArrayList<CatalogueQueue.Row>()
        if (!full && !hubScreens && limit > 0) {
            for (row in all) {
                if (won.size >= limit) break
                val id = row.video.videoId
                val nh = AiScreener.noteHash(row.note)
                var mine: Lease? = null
                leases.compute(id) { _, old ->
                    // A record for another question (the rules or the note
                    // moved) is no record: its count was for a different call.
                    val same = old != null && old.rulesVersion == rv && old.noteHash == nh &&
                        t - old.firstAt < CatalogueQueue.DAY_MS
                    when {
                        same && old!!.until > t -> old
                        same && old!!.count >= CatalogueQueue.MAX_LEASES_PER_DAY -> old
                        else -> Lease(
                            by, t + CatalogueQueue.LEASE_MS, rv, nh,
                            count = if (same) old!!.count + 1 else 1,
                            firstAt = if (same) old!!.firstAt else t
                        ).also { mine = it }
                    }
                }
                val l = mine ?: continue
                won += row
                if (l.count == CatalogueQueue.MAX_LEASES_PER_DAY) {
                    println(
                        "catalogue: $id handed out ${l.count} times today with no answer back; " +
                            "if this one goes unanswered too it waits a day"
                    )
                }
            }
        }
        if (won.isNotEmpty()) {
            volunteer = by to t
            println("catalogue: handed $by ${won.size} of ${all.size} videos waiting for a verdict")
        }
        val s = Summary(rv, all.size, full, setAside(all, rv, t), t)
        memo = s
        return CatalogueQueue.Page(rv, s.waiting, full, hubScreens, s.setAside, won)
    }

    /** The console's numbers, kept for [SUMMARY_MS] because counting walks the whole index. */
    fun summary(config: Whitelist): Summary {
        val t = now()
        val rv = config.ai.rulesVersion
        memo?.let { if (it.rulesVersion == rv && t - it.at < SUMMARY_MS) return it }
        val all = CatalogueQueue.waiting(config, index::loadSource, screening, notes(config))
        return Summary(rv, all.size, screening.screenedCount(rv) >= ceiling, setAside(all, rv, t), t)
            .also { memo = it }
    }

    /**
     * Each channel's rows as a parent's channel page counts them - shown,
     * waiting for a verdict, held back by the AI, blocked by a parent -
     * keyed by entry id: the console's channel list. KidFilter.forParent
     * under the same notes the queue judges currency by, so a channel's
     * "waiting" and the catalogue card's hidden count are one rule. Empty
     * with screening off, when there is nothing to tell apart.
     *
     * Kept for [SUMMARY_MS], and dropped by [invalidate], as the summary is:
     * it reads every channel's index rows. Counted again sooner when the
     * rules, the channels or the family's own rulings move, so a block a
     * parent just made is not shown as waiting for a minute.
     */
    fun bySource(config: Whitelist): Map<String, KidFilter.Tally> {
        if (!config.ai.enabled) return emptyMap()
        val t = now()
        val key = listOf(config.ai, config.sources, config.blockedVideoIds, config.aiAllowedVideoIds)
        tallies?.let { if (it.key == key && t - it.at in 0 until SUMMARY_MS) return it.by }
        val filter = KidFilter.forParent(config, screening, notes(config))
        val by = LinkedHashMap<String, KidFilter.Tally>()
        for (e in config.sources) by[e.id] = filter.tally(index.loadSource(e.id).map { it.toVideo() })
        return by.also { tallies = Tallies(key, t, it) }
    }

    /** Verdicts arrived: the next count walks again rather than repeat one they changed. */
    fun invalidate() {
        memo = null
        tallies = null
    }

    /**
     * Whether [incoming] answers a question this hub asked about [id], over
     * [held] - ScreeningStore.importJson's `supersedes`, asked under the
     * store's lock about a verdict already held under the same rules.
     *
     * The catalogue's own title-only answer, under the rules and note this
     * hub leased the row with, over a verdict that is not current for them.
     * A BLOCK is current under any note (it never re-screens), and so is a
     * deep verdict under this note, which is Screening.mayReplace's rule
     * too: a title-only answer never lands over a deep one still in force.
     */
    fun answers(id: String, incoming: ScreeningStore.Entry, held: ScreeningStore.Entry): Boolean {
        val l = leases[id] ?: return false
        if (!incoming.catalogue || incoming.deep) return false
        if (incoming.rulesVersion != l.rulesVersion || incoming.noteHash != l.noteHash) return false
        val current = held.rulesVersion == l.rulesVersion &&
            (held.verdict == AiScreener.Verdict.BLOCK || held.noteHash == l.noteHash)
        return !current
    }

    /** Waiting rows handed out the most times a day allows and not answered: they wait out the day. */
    private fun setAside(all: List<CatalogueQueue.Row>, rv: Int, t: Long): Int = all.count { row ->
        val l = leases[row.video.videoId] ?: return@count false
        l.count >= CatalogueQueue.MAX_LEASES_PER_DAY && l.until <= t &&
            t - l.firstAt < CatalogueQueue.DAY_MS &&
            l.rulesVersion == rv && l.noteHash == AiScreener.noteHash(row.note)
    }

    companion object {
        /** How long the console's count is kept before it walks the index again. */
        const val SUMMARY_MS = 60_000L
    }
}
