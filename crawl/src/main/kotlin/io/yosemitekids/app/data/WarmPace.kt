package io.yosemitekids.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/**
 * The page-1 warm's pace, and the one loop that keeps it.
 *
 * The crawl is not the only loop that asks YouTube for pages. Every device
 * keeps its own copy of each channel's newest page (`VideoCache` in `:app`),
 * and it was refreshed by two walks: the worker's, which was capped but
 * unpaced, and the home's, which fetched page 1 of every channel, back to
 * back, after every refresh. On a fifty-channel family that was a hundred
 * extractor fetches at each cold launch and again at every five-minute sweep
 * on Home once the extractor's ten-minute memo had lapsed: the largest burst
 * the product made at YouTube, and the one nothing pinned.
 *
 * Both walks now pick through [pick] and walk through [walk], so they share
 * one set of numbers: at most [PER_RUN] channels a walk, [DELAY_MS] apart,
 * and none whose cached page 1 is younger than [FRESH_MS] ([PULL_FRESH_MS]
 * when a child pulls to refresh). `CrawlPacingTest` pins the values and guard
 * 72 holds every caller to the defaults, as it does for the crawl's.
 *
 * Here rather than in `:app` so that test can see it, and so the hub's own
 * page-1 refresh, when it comes, walks the same loop. Pure apart from the
 * clock inside `delay`: the caller supplies the ages and the fetch.
 */
object WarmPace {

    /**
     * Channels a walk asks for at most. Twelve was already the worker's cap;
     * it is now the home's as well, so "a walk is at most twelve pages" holds
     * on every path. Never-fetched channels lead and count against it.
     */
    const val PER_RUN = 12

    /**
     * Pause between channels: the crawl's own, because the warm is the same
     * kind of traffic and YouTube sees one address. A unit is one channel -
     * its info and its Videos tab, at most two fetches back to back.
     */
    const val DELAY_MS = IndexCrawler.CRAWL_DELAY_MS

    /**
     * A cached page 1 younger than this is not asked for again. Kids'
     * channels upload at most about daily, opening a channel always fetches
     * its page live, and two hours keeps a home that is left running from
     * asking for the same fifty pages every few minutes.
     */
    const val FRESH_MS = 2 * 60 * 60_000L

    /**
     * The window when a child pulls to refresh: the extractor's own memo
     * time, read from it rather than restated, since a page asked for sooner
     * would be answered from memory anyway. The pull still means "get me
     * what is new", inside the cap and the pace.
     */
    const val PULL_FRESH_MS = YouTubeRepository.INFO_TTL_MS

    /**
     * Failures in a row that end a walk. One failure is a channel; two in a
     * row is more likely the extractor or the network, and twelve units with
     * three retries each every five minutes is how an outage becomes a wall.
     */
    const val STOP_AFTER_FAILURES = 2

    /**
     * Which channels to ask for: those whose page 1 is at least the window
     * old, stalest first, at most [perRun]. [ageMillis] answers
     * [Long.MAX_VALUE] for a channel with nothing cached, so a just-added
     * channel leads. The age is the only state, so nothing needs a counter
     * that could drift out of step with the channel list - which is why a
     * caller stamps every unit it tried, failed ones included (see [walk]).
     * The sort is stable, so ties keep list order.
     */
    fun pick(
        sources: List<Source>,
        ageMillis: (Source) -> Long,
        userAsked: Boolean = false,
        perRun: Int = PER_RUN
    ): List<Source> {
        val window = if (userAsked) PULL_FRESH_MS else FRESH_MS
        // One age read per source: the caller's answer is a file stat.
        return sources.map { it to ageMillis(it) }
            .filter { (_, age) -> age >= window }
            .sortedByDescending { (_, age) -> age }
            .take(perRun.coerceAtLeast(0))
            .map { (source, _) -> source }
    }

    /** What a walk did: units that finished, that YouTube called gone, that failed, and whether it ended early. */
    data class Walked(val done: Int, val gone: Int, val failed: Int, val stopped: Boolean)

    /**
     * Runs [unit] for each item, [delayMs] apart and never before the first.
     *
     * A unit that throws is sorted. YouTube's own "gone" (a deleted, private
     * or terminated source: [IndexCrawlRun.goneReason]) goes to [onGone] and
     * the walk carries on. Anything else goes to [onFailure], and a bot wall,
     * or [STOP_AFTER_FAILURES] in a row, ends the walk there. Cancellation is
     * not a failure and is rethrown.
     *
     * The caller stamps the attempt in both, so the unit waits out the window
     * like one that answered. A failure left unstamped kept ageing, so two
     * channels that fail every time (a parse error, not "gone") became the
     * two stalest, led every walk, and stopped it - and no other channel's
     * page was warmed again, by the home or by the worker. Stamped, an outage
     * costs at most two channels a walk a window's wait.
     */
    suspend fun <T> walk(
        items: List<T>,
        onGone: suspend (T, String) -> Unit = { _, _ -> },
        onFailure: suspend (T, Throwable) -> Unit = { _, _ -> },
        delayMs: Long = DELAY_MS,
        unit: suspend (T) -> Unit
    ): Walked {
        var done = 0
        var gone = 0
        var failed = 0
        var inARow = 0
        for ((i, item) in items.withIndex()) {
            if (i > 0) delay(delayMs)
            try {
                unit(item)
                done++
                inARow = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = IndexCrawlRun.goneReason(e)
                if (why != null) {
                    gone++
                    inARow = 0
                    onGone(item, why)
                } else {
                    failed++
                    inARow++
                    onFailure(item, e)
                    if (walled(e) || inARow >= STOP_AFTER_FAILURES) return Walked(done, gone, failed, true)
                }
            }
        }
        return Walked(done, gone, failed, false)
    }

    /** A bot wall anywhere in the chain: asking again within the walk only makes it taller. */
    internal fun walled(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.any { it is ReCaptchaException }
}
