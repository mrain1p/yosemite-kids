package io.yosemitekids.app.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * The hub's catalogue, as the rows still waiting for a verdict.
 *
 * With screening on, the browser shows an index row only once a current
 * verdict clears it (`Screening.isVisible`, fail-closed). Verdicts used to be
 * minted only by devices, over what a device had cached, so the browser
 * showed only what some phone happened to have screened, and the gap grew
 * with the index. This is that gap as a list: every indexed row some kid
 * could be shown once a verdict clears it and that has no current verdict,
 * with the channel note it is to be judged under.
 *
 * Built on [KidFilter], the one row rule (guard 46), through [KidFilter.awaits]:
 * a row a parent ruled out (a block, the length) is never queued, nor one
 * already judged under these rules and this note, nor one only a reserved
 * channel holds. One screening call judges every kid at once (AiScreener's
 * per-kid verdicts), so a row is listed once if ANY kid awaits it; a queue
 * per kid would pay twice for the same video.
 *
 * Pure. The hub leases rows from it (`HubCatalogue`), a parent's phone
 * screens what it was handed (`CatalogueSweep`), and both read the one wire
 * shape here. Guard 91.
 */
object CatalogueQueue {

    /** Videos per call: the Screener's own chunk, so a catalogue call costs what a feed call does. */
    const val BATCH = 30

    /** How long a row handed to one phone is that phone's, so two co-parents never pay for one video. */
    const val LEASE_MS = 10 * 60_000L

    /** One batch per screener per quarter hour at most: about 96 calls a day, the ceiling the AI page states. */
    const val MIN_GAP_MS = 15 * 60_000L

    /**
     * Current verdicts past which nothing more is offered. Below
     * [ScreeningStore.HUB_KEEP] on purpose: past the keep, a trim evicts
     * paid verdicts, their rows come back here, and they are paid for again,
     * for ever.
     */
    const val CEILING = 20_000

    /**
     * A row handed out this many times in a day with no answer waits out the
     * day. The backstop against a loop nobody foresaw: three calls per row per
     * day, inside a gap that already caps a screener at about 96 calls a day.
     */
    const val MAX_LEASES_PER_DAY = 3

    const val DAY_MS = 24 * 60 * 60_000L

    /** One row to screen, and the channel note to judge it under (one per uploader, [KidFilter.familyNotes]). */
    data class Row(val video: ChannelIndex.IndexedVideo, val note: String?)

    /** What `GET /index-unscreened` answers. */
    data class Page(
        val rulesVersion: Int,
        /** Every row still waiting, handed out or not: the number the console and the AI page say. */
        val waiting: Int,
        /** The hub holds [CEILING] current verdicts and offers nothing more. */
        val full: Boolean,
        /**
         * The hub screens its own catalogue, so a phone stands aside. No hub
         * sets it yet - ROADMAP 10.5's hub screener would - and a phone that
         * reads it is ready for the hub that does.
         */
        val hubScreens: Boolean,
        /** Rows handed out [MAX_LEASES_PER_DAY] times unanswered, waiting out the day. */
        val setAside: Int,
        val rows: List<Row>
    )

    /**
     * Every row some kid could be shown once a verdict clears it, and that has
     * none under the family's current rules and the row's note.
     *
     * Each kid's filter is the browser's own: [KidFilter.of] with the limits
     * the hub resolves for a browser, which is no device. A source counts for
     * the kids it is visible to, so a channel reserved for a kid who is gone
     * queues nothing. A video on two sources is listed once. Each source's
     * rows keep the index's order (newest first) and the sources take turns,
     * so the newest of every channel are cleared first, which is what a
     * child opening the browser looks at first.
     */
    fun waiting(
        config: Whitelist,
        rowsOf: (String) -> List<ChannelIndex.IndexedVideo>,
        store: ScreeningStore,
        notes: Map<String, String>
    ): List<Row> {
        if (!config.ai.enabled) return emptyList()
        val kids: List<String?> = config.profiles.map { it.id }.ifEmpty { listOf(null) }
        val filters = kids.map { kid -> kid to KidFilter.of(config, kid, config.limitsFor(kid), store, notes) }
        val queued = HashSet<String>()
        val perSource = config.sources.map { entry ->
            val viewers = filters.filter { (kid, _) -> entry.visibleTo(kid) }.map { it.second }
            val rows = ArrayList<Row>()
            if (viewers.isNotEmpty()) {
                for (r in rowsOf(entry.id)) {
                    if (r.videoId in queued) continue
                    val v = r.toVideo()
                    if (viewers.any { it.awaits(v) }) {
                        queued += r.videoId
                        rows += Row(r, notes[r.channelName])
                    }
                }
            }
            rows
        }
        return KidHome.interleave(perSource, Int.MAX_VALUE) { it.video.videoId }
    }

    /**
     * The verdicts a screening call minted for [rows], each judged under its
     * own row's note and marked as the catalogue's. A result for an id that
     * was not asked about is dropped.
     */
    fun entries(
        results: List<AiScreener.Result>,
        rows: List<Row>,
        rulesVersion: Int,
        at: Long
    ): Map<String, ScreeningStore.Entry> {
        val byId = rows.associateBy { it.video.videoId }
        return results.mapNotNull { r ->
            val row = byId[r.videoId] ?: return@mapNotNull null
            r.videoId to Screening.entryFor(r, row.video.toVideo(), rulesVersion, row.note, at, catalogue = true)
        }.toMap()
    }

    /**
     * The answer a screener already holds for [row]: its own verdict [held],
     * when that is current for the rules and the note the hub leased the row
     * under, sent instead of asking the AI again. Null sends the row to the AI.
     *
     * The hub lists a row only when it holds no current verdict, so a phone
     * holding one is a phone whose verdicts never reached the hub (a
     * whole-store push past the hub's request cap is refused). Judged again
     * by title, the row could come back ALLOW for a video this phone holds a
     * deep BLOCK or a REVIEW for, the hub would adopt it as a first verdict,
     * and the browser would play it. It would also pay for an answer already
     * here.
     *
     * Marked as the catalogue's and under the lease's note, and never deep,
     * which is what HubCatalogue.answers takes over a stale verdict the hub
     * holds; an ALLOW goes lean, as a fresh one would ([Screening.entryFor]).
     */
    fun heldAnswer(held: ScreeningStore.Entry?, row: Row, rulesVersion: Int): ScreeningStore.Entry? {
        held ?: return null
        val noteHash = AiScreener.noteHash(row.note)
        val current = held.rulesVersion == rulesVersion &&
            (held.verdict == AiScreener.Verdict.BLOCK || held.noteHash == noteHash)
        if (!current) return null
        val lean = held.verdict == AiScreener.Verdict.ALLOW
        return held.copy(
            reason = if (lean) "" else held.reason,
            title = if (lean) "" else held.title,
            channel = if (lean) "" else held.channel,
            thumb = if (lean) null else held.thumb,
            perProfile = if (lean) emptyMap() else held.perProfile,
            deep = false,
            noteHash = noteHash,
            catalogue = true
        )
    }

    /**
     * The page on the wire. Each video in the index's own short keys
     * (ChannelIndex's source file) plus `s`, its source, and `n`, the note
     * to judge it under, absent when there is none.
     */
    fun toJson(page: Page): String = JSONObject()
        .put("rulesVersion", page.rulesVersion)
        .put("waiting", page.waiting)
        .put("full", page.full)
        .put("hubScreens", page.hubScreens)
        .put("setAside", page.setAside)
        .put("videos", JSONArray().also { arr ->
            page.rows.forEach { r ->
                val v = r.video
                arr.put(
                    JSONObject()
                        .put("id", v.videoId)
                        .put("t", v.title)
                        .put("c", v.channelName)
                        .apply { v.thumbnailUrl?.let { put("th", it) } }
                        .put("d", v.durationSeconds)
                        .put("s", v.sourceId)
                        .apply { r.note?.let { put("n", it) } }
                )
            }
        })
        .toString()

    /**
     * A page off the wire, or null when [text] is not one.
     *
     * Null for anything without `rulesVersion` and a `videos` array, which is
     * what a hub older than this route answers: the JDK server matches
     * contexts by prefix, so its `/index` context takes the path and answers
     * 400 "bad source" - or, older still, the console's page. The phone reads
     * every one of those as "this hub does not offer its catalogue".
     */
    fun parse(text: String): Page? = runCatching {
        val o = JSONObject(text)
        if (!o.has("rulesVersion")) return null
        val arr = o.optJSONArray("videos") ?: return null
        val rows = (0 until arr.length()).mapNotNull { i ->
            val r = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = r.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Row(
                ChannelIndex.IndexedVideo(
                    videoId = id,
                    title = r.optString("t"),
                    channelName = r.optString("c"),
                    thumbnailUrl = r.optString("th").ifEmpty { null },
                    durationSeconds = r.optLong("d"),
                    sourceId = r.optString("s")
                ),
                r.optString("n").ifEmpty { null }
            )
        }
        Page(
            rulesVersion = o.getInt("rulesVersion"),
            waiting = o.optInt("waiting"),
            full = o.optBoolean("full"),
            hubScreens = o.optBoolean("hubScreens"),
            setAside = o.optInt("setAside"),
            rows = rows
        )
    }.getOrNull()
}

/**
 * What screening the catalogue has cost one screener: its calls over the
 * last week, for the 24-hour and 7-day lines a parent reads before and after
 * opting in.
 *
 * Tokens, as the provider's own usage block reports them, never money:
 * prices vary by provider and by model, and fetching a price list would be
 * one more outbound call. Null tokens when the provider reported none.
 * Windows are rolling milliseconds, never calendar days, because the hub
 * reads no calendar of its own (guard 27) and this is shared with it.
 */
data class CatalogueSpend(val calls: List<Call> = emptyList()) {

    /** One screening call: when, how many videos it judged, what it used, and whether it answered at all. */
    data class Call(
        val at: Long,
        val videos: Int,
        val tokensIn: Long? = null,
        val tokensOut: Long? = null,
        val ok: Boolean = true
    )

    data class Totals(
        /** Every call made, answered or not. */
        val calls: Int,
        val failed: Int,
        val videos: Int,
        /** Null when no call in the window reported its tokens. */
        val tokensIn: Long?,
        val tokensOut: Long?
    )

    /** [call] added; anything over a week older than the newest call, or past [MAX_CALLS], dropped. */
    operator fun plus(call: Call): CatalogueSpend {
        val newest = maxOf(call.at, calls.maxOfOrNull { it.at } ?: call.at)
        return CatalogueSpend((calls + call).filter { newest - it.at < WEEK_MS }.takeLast(MAX_CALLS))
    }

    /** The calls of the last [ms] before [now]. */
    fun window(now: Long, ms: Long): Totals {
        val inside = calls.filter { now - it.at < ms }
        return Totals(
            calls = inside.size,
            failed = inside.count { !it.ok },
            videos = inside.sumOf { it.videos },
            tokensIn = inside.mapNotNull { it.tokensIn }.takeIf { it.isNotEmpty() }?.sum(),
            tokensOut = inside.mapNotNull { it.tokensOut }.takeIf { it.isNotEmpty() }?.sum()
        )
    }

    fun toJson(): String = JSONObject()
        .put("calls", JSONArray().also { arr ->
            calls.forEach { c ->
                arr.put(
                    JSONObject()
                        .put("at", c.at)
                        .put("n", c.videos)
                        .apply { c.tokensIn?.let { put("in", it) } }
                        .apply { c.tokensOut?.let { put("out", it) } }
                        .apply { if (!c.ok) put("failed", true) }
                )
            }
        })
        .toString()

    companion object {
        const val DAY_MS = 24 * 60 * 60_000L
        const val WEEK_MS = 7 * DAY_MS

        /** Far above a week of quarter hours (672), so the cap only ever bites on a clock gone wrong. */
        const val MAX_CALLS = 1000

        /** The spend kept in [json], or none at all when there is nothing there that reads. */
        fun parse(json: String?): CatalogueSpend {
            json ?: return CatalogueSpend()
            return runCatching {
                val arr = JSONObject(json).getJSONArray("calls")
                CatalogueSpend((0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    Call(
                        at = o.getLong("at"),
                        videos = o.optInt("n"),
                        tokensIn = if (o.has("in")) o.getLong("in") else null,
                        tokensOut = if (o.has("out")) o.getLong("out") else null,
                        ok = !o.optBoolean("failed")
                    )
                })
            }.getOrDefault(CatalogueSpend())
        }
    }
}

/**
 * What both faces say about the hub's catalogue: the console's card, which
 * the hub renders into `/api/state` so the page builds no sentence of its
 * own, and the phone's AI page. One set of words, because a parent reads
 * both, and one count said two ways reads as two counts. Parent words, in
 * the voice skill's sense: what is true, about which thing, and what to do.
 */
object CatalogueWords {

    const val TITLE = "The hub's catalogue"
    const val HINT = "Videos the browser can show once they are screened. Nothing here asks YouTube for anything."
    const val OFF = "Screening is off, so the browser shows every video the hub has indexed."
    const val NO_INDEX = "No catalogue yet. The hub builds one once a phone or television pulls its search index."
    const val ALL_SCREENED = "Every video on the hub has a verdict under your current rules."
    const val NOBODY = "No phone is screening them. On a parent's phone, open Content screening and turn on " +
        "Also screen the hub's catalogue."
    const val HUB_SCREENS = "Your hub screens its own catalogue, so this phone has nothing to do."
    const val NOT_A_PARENT = "The hub knows this phone as a television. Disconnect it from the hub, then join " +
        "again from Devices, to screen its catalogue."
    const val HUB_OLDER = "Your hub is older than this phone. Update its image to screen its catalogue from here."
    const val HUB_SILENT = "The hub did not answer. This phone asks again when it next syncs."
    const val OUT_OF_STEP = "This phone and the hub are on different screening rules until they next sync."

    private val gapMinutes = CatalogueQueue.MIN_GAP_MS / 60_000L

    /** "1,234 videos on the hub are hidden from the browser until they are screened." */
    fun hidden(waiting: Int): String =
        if (waiting == 1) "1 video on the hub is hidden from the browser until it is screened."
        else "${grouped(waiting.toLong())} videos on the hub are hidden from the browser until they are screened."

    /** What screening [waiting] would take from one phone: "About 42 calls, roughly 11 hours at one every 15 minutes." */
    fun estimate(waiting: Int): String {
        val calls = (waiting + CatalogueQueue.BATCH - 1) / CatalogueQueue.BATCH
        if (calls <= 1) return "About one call."
        return "About ${grouped(calls.toLong())} calls, roughly ${span(calls * gapMinutes)} at one every $gapMinutes minutes."
    }

    /** The hub stopped offering rows at [ceiling] current verdicts. */
    fun full(ceiling: Int): String =
        "The hub holds as many verdicts as it keeps (${grouped(ceiling.toLong())}). " +
            "Removing channels nobody watches makes room."

    /** A phone that took rows within the last hour, named by its enrolment. */
    fun volunteer(name: String, agoMs: Long): String =
        "$name screens ${CatalogueQueue.BATCH} every $gapMinutes minutes, and last asked ${ago(agoMs)}."

    /** A phone that took rows once and has not asked for over an hour. */
    fun lastAsked(name: String, agoMs: Long): String = "$name last asked ${ago(agoMs)}."

    fun setAside(n: Int): String {
        val times = CatalogueQueue.MAX_LEASES_PER_DAY
        return if (n == 1) "1 came back unscreened $times times and waits a day before it is offered again."
        else "${grouped(n.toLong())} came back unscreened $times times and wait a day before they are offered again."
    }

    /** The console's one-line summary of the screening page, when nothing waits for a parent's OK. */
    fun short(waiting: Int): String = "On · ${grouped(waiting.toLong())} not yet screened"

    /**
     * "This phone, last 7 days: 12 calls · 360 videos · 41,200 tokens sent, 9,800 received."
     * Tokens only when the provider reported them, and the failures only when there were any.
     */
    fun spend(who: String, days: Int, t: CatalogueSpend.Totals): String {
        val window = if (days == 1) "last 24 hours" else "last $days days"
        if (t.calls == 0) return "$who, $window: no calls."
        val parts = ArrayList<String>()
        parts += plural(t.calls, "call") + if (t.failed > 0) " (${t.failed} failed)" else ""
        parts += plural(t.videos, "video")
        if (t.tokensIn != null || t.tokensOut != null) {
            parts += "${grouped(t.tokensIn ?: 0)} tokens sent, ${grouped(t.tokensOut ?: 0)} received"
        }
        return "$who, $window: ${parts.joinToString(" · ")}."
    }

    /** "just now", "3 minutes ago", "5 hours ago", "2 days ago": an elapsed time, never a date. */
    fun ago(ms: Long): String {
        val minutes = ms / 60_000L
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> plural(minutes.toInt(), "minute") + " ago"
            minutes < 48 * 60 -> plural((minutes / 60).toInt(), "hour") + " ago"
            else -> plural((minutes / (24 * 60)).toInt(), "day") + " ago"
        }
    }

    /** 1234567 as "1,234,567", whatever locale the box or the phone is in. */
    fun grouped(n: Long): String {
        val digits = kotlin.math.abs(n).toString()
        val out = StringBuilder()
        digits.forEachIndexed { i, c ->
            if (i > 0 && (digits.length - i) % 3 == 0) out.append(',')
            out.append(c)
        }
        return if (n < 0) "-$out" else out.toString()
    }

    private fun plural(n: Int, word: String): String =
        if (n == 1) "1 $word" else "${grouped(n.toLong())} ${word}s"

    private fun span(minutes: Long): String = when {
        minutes < 60 -> "$minutes minutes"
        minutes < 48 * 60 -> plural(((minutes + 30) / 60).toInt(), "hour")
        else -> plural(((minutes + 12 * 60) / (24 * 60)).toInt(), "day")
    }
}
