package io.yosemitekids.app.data

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

/**
 * This phone's share of screening the hub's catalogue: at most one batch of
 * [CatalogueQueue.BATCH] every [CatalogueQueue.MIN_GAP_MS], and only on a
 * phone where a parent turned on "Also screen the hub's catalogue".
 *
 * With screening on, the browser shows an indexed video only once a verdict
 * clears it, and the hub mints none: it reaches YouTube and nothing else
 * (guard 7). So a parent's phone asks the hub for the rows no verdict covers
 * (`GET /index-unscreened`, leased to it), judges them with the family's key
 * through the same [Screener] the feed uses, and posts every verdict back
 * through `POST /verdicts`, as it already posts its own. It keeps only the
 * flagged ones itself, because its review queue is built from its own store.
 *
 * ### Why a pref on this phone, never a config field
 *
 * The switch records a phone volunteering its battery, its network and its
 * parent's API balance - not a family policy. Each parent's phone decides for
 * itself. A family-wide flag would set every parent's phone screening at
 * once, travel to televisions the route refuses, and need a merge unit, a
 * stamp and a change-log line for something no other device acts on. So it
 * lives in `hub_catalogue` prefs, beside when the last batch went, the last
 * week's spend and a batch whose push failed. Not backed up
 * (`backup_rules.xml` is include-mode and does not name the file): a
 * restored phone is turned on again, and the console's card, which names the
 * phone that last asked, shows when nobody is screening.
 *
 * ### The cost ceiling
 *
 * One call a quarter hour at most, about 96 a day, until every row has a
 * verdict; a rules change starts again. A row handed out three times in a
 * day with no answer waits a day on the hub, and the hub stops offering
 * rows at [CatalogueQueue.CEILING]. Before a parent opts in, the AI page says
 * how many wait and roughly how many calls that is; after, what the last
 * day and week cost, in calls, videos and tokens.
 *
 * ### After the sweep, never inside it
 *
 * `ConfigSync.reconcile` calls [run] once its claim is released: an AI reply
 * can take two minutes, and the sweep's claim is what the ring round the
 * avatar and every other caller wait on.
 *
 * Guard 91(c): the opt-in and the gap are decided in [before], [run] asks it
 * first, and nothing else in :app asks the hub for its rows.
 */
class CatalogueSweep(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** A parent turned this on, on this phone. Prefs: read it off the main thread. */
    var optedIn: Boolean
        get() = prefs.getBoolean(KEY_ON, false)
        set(v) { prefs.edit().putBoolean(KEY_ON, v).apply() }

    /** When the last batch was asked for, on this phone's clock. */
    internal var lastBatchAt: Long
        get() = prefs.getLong(KEY_LAST, 0L)
        set(v) { prefs.edit().putLong(KEY_LAST, v).apply() }

    /** What screening the catalogue has cost on this phone over the last week. */
    fun spend(): CatalogueSpend = CatalogueSpend.parse(prefs.getString(KEY_SPEND, null))

    internal fun record(call: CatalogueSpend.Call) {
        prefs.edit().putString(KEY_SPEND, (spend() + call).toJson()).apply()
    }

    /** A batch already paid for whose push failed, posted first on the next turn: that costs nothing. */
    internal var unsent: String?
        get() = prefs.getString(KEY_UNSENT, null)
        set(v) { prefs.edit().putString(KEY_UNSENT, v).apply() }

    /** How a turn ended. Only [SCREENED] and [FAILED] spent anything. */
    enum class Outcome {
        OFF, NOT_READY, TOO_SOON, BUSY, HUB_SILENT, NOT_A_PARENT, HUB_OLDER, HUB_SCREENS,
        OUT_OF_STEP, FULL, NOTHING_WAITING, FAILED, SCREENED
    }

    companion object {
        const val FILE = "hub_catalogue"
        private const val KEY_ON = "on"
        private const val KEY_LAST = "last_batch_at"
        private const val KEY_SPEND = "spend"
        private const val KEY_UNSENT = "unsent"

        /**
         * Whether this phone may spend a call now, before it asks the hub
         * anything: null when it may. The parent's opt-in first, then a
         * screener with something to screen with, then the gap. A clock that
         * moved backwards past the last batch does not hold the gap closed.
         */
        internal fun before(optedIn: Boolean, lastBatchAt: Long, now: Long, ai: AiConfig, degraded: Boolean): Outcome? {
            return when {
                !optedIn -> Outcome.OFF
                degraded || !ai.enabled || ai.model.isBlank() -> Outcome.NOT_READY
                now - lastBatchAt in 0 until CatalogueQueue.MIN_GAP_MS -> Outcome.TOO_SOON
                else -> null
            }
        }

        /**
         * What the hub's answer means for this turn: null when there are rows
         * to screen under the rules this phone is on. A 403 is an enrolment
         * filed as a television's; a 400, or a 200 that is not a page, is a hub
         * older than the route (its `/index` context answers it); anything
         * else that is not a page is a hub that did not answer usefully.
         */
        internal fun of(reply: LanClient.CatalogueReply?, ai: AiConfig): Outcome? {
            reply ?: return Outcome.HUB_SILENT
            val page = reply.page
            return when {
                reply.code == 403 -> Outcome.NOT_A_PARENT
                page == null && (reply.code == 400 || reply.code in 200..299) -> Outcome.HUB_OLDER
                page == null -> Outcome.HUB_SILENT
                page.hubScreens -> Outcome.HUB_SCREENS
                page.rulesVersion != ai.rulesVersion -> Outcome.OUT_OF_STEP
                page.full -> Outcome.FULL
                page.rows.isEmpty() -> Outcome.NOTHING_WAITING
                else -> null
            }
        }

        /**
         * One paid call and what follows from it, pure so a test can drive
         * it: [judge] the rows; a failure is counted as a call that answered
         * nothing and posts nothing. Otherwise count it if the AI was asked,
         * [push] the verdicts, and keep them for the next turn if the push
         * failed.
         */
        internal suspend fun turn(
            rows: List<CatalogueQueue.Row>,
            judge: suspend (List<CatalogueQueue.Row>) -> Screener.CatalogueBatch?,
            push: suspend (String) -> Boolean,
            keepUnsent: (String?) -> Unit,
            record: (CatalogueSpend.Call) -> Unit,
            now: Long
        ): Outcome {
            val batch = judge(rows)
            if (batch == null) {
                record(CatalogueSpend.Call(now, 0, ok = false))
                return Outcome.FAILED
            }
            // A turn this phone answered from its own store asked nobody, and
            // the AI page's count of calls is a count of what was paid for.
            if (batch.called) {
                record(CatalogueSpend.Call(now, batch.count, batch.usage?.promptTokens, batch.usage?.completionTokens))
            }
            keepUnsent(if (push(batch.json)) null else batch.json)
            return Outcome.SCREENED
        }

        /** One turn at a time on this phone: the worker, the in-app sweep, a nudge and the switch all reach [run]. */
        private val running = AtomicBoolean(false)

        /**
         * This phone's turn against [hub], if a parent turned it on and the
         * gap has passed. Blocking: call it on Dispatchers.IO, after the
         * sweep's claim is released.
         */
        suspend fun run(context: Context, store: ConfigStore, hub: PairedDevice): Outcome {
            val sweep = CatalogueSweep(context)
            val config = store.load()
            before(sweep.optedIn, sweep.lastBatchAt, System.currentTimeMillis(), config.ai, store.degraded)?.let { return it }
            if (!running.compareAndSet(false, true)) return Outcome.BUSY
            try {
                // Already paid for: posting it again costs nothing, and the hub
                // takes it as a first verdict or as the answer to its lease.
                sweep.unsent?.let { if (LanClient.pushVerdicts(hub, it)) sweep.unsent = null }
                val reply = LanClient.indexUnscreened(hub, CatalogueQueue.BATCH)
                of(reply, config.ai)?.let { return it }
                val page = reply?.page ?: return Outcome.HUB_SILENT
                val now = System.currentTimeMillis()
                // Before the call, so a reply that never comes, or a process
                // killed while waiting for it, still waits out the gap.
                sweep.lastBatchAt = now
                val outcome = turn(
                    page.rows,
                    judge = { Screener(ScreeningStore(context)).screenCatalogue(config.ai, config.profiles, it) },
                    push = { LanClient.pushVerdicts(hub, it) },
                    keepUnsent = { sweep.unsent = it },
                    record = sweep::record,
                    now = now
                )
                Diag.i("catalogue: ${outcome.name.lowercase()} ${page.rows.size} of the ${page.waiting} videos waiting on ${hub.name}")
                return outcome
            } finally {
                running.set(false)
            }
        }

        /** How many wait on [hub], leasing nothing: what the AI page says before and after a parent opts in. */
        suspend fun peek(hub: PairedDevice): LanClient.CatalogueReply? = LanClient.indexUnscreened(hub, 0)

        /** The AI page's line about the hub's catalogue, from what [peek] answered. */
        fun line(reply: LanClient.CatalogueReply?): String {
            val outcome = of(reply, AiConfig(rulesVersion = reply?.page?.rulesVersion ?: 0))
            val page = reply?.page
            return when {
                outcome == Outcome.NOT_A_PARENT -> CatalogueWords.NOT_A_PARENT
                outcome == Outcome.HUB_OLDER -> CatalogueWords.HUB_OLDER
                page == null -> CatalogueWords.HUB_SILENT
                page.hubScreens -> CatalogueWords.HUB_SCREENS
                page.full -> CatalogueWords.full(CatalogueQueue.CEILING)
                page.waiting == 0 -> CatalogueWords.ALL_SCREENED
                else -> CatalogueWords.hidden(page.waiting) + " " + CatalogueWords.estimate(page.waiting)
            }
        }
    }
}
