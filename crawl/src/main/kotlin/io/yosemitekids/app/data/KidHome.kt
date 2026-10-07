package io.yosemitekids.app.data

/**
 * Which videos land on which shelf — the rules, not the drawing.
 *
 * **The companion to [io.yosemitekids.app.ui.HomeSections], one level down.**
 * That file answers *which shelves, in what order*; this one answers *what is
 * in them*. Both had to leave `:app` for the same reason: the browser is a
 * third face, and a shelf whose contents are decided in a ViewModel is a shelf
 * the web home has to re-derive — which is not a shared rule, it is two rules
 * that agree until one of them is edited.
 *
 * In `:crawl` rather than `:core` only because [Video] is here. Nothing in this
 * file touches the network, the disk or a clock; it is the same pure-rules
 * shape as `ConfigMerge`, and it is tested by the same suites that tested it
 * when it lived in the app — `SuggestionsTest` and `HistoryAndLayoutTest` still
 * call `:app`'s wrappers, which is the point: they prove the move changed no
 * behaviour rather than merely that the new copy compiles.
 *
 * **Generic over the item type on purpose.** The phone draws `VideoItem`, the
 * hub serializes JSON, and neither should have to adopt the other's class to
 * share a rule. Each caller passes the constructor for its own row type and
 * gets its own type back.
 */
object KidHome {

    /**
     * One point on a kid's watch history — the three things every shelf rule
     * here asks of it.
     *
     * A deliberate re-statement of `:app`'s `WatchProgress` rather than a move
     * of it: that class is a *store* format (`positionMs|durationMs|at`, in
     * SharedPreferences), and the hub's history is a different store with the
     * same meaning. What the rules need is the meaning. [isFinished] is carried
     * rather than recomputed from [fraction] so the 2%-credits grace stays
     * defined by whichever store the point came from, in one place.
     */
    data class WatchPoint(
        val fraction: Float,
        val lastWatchedAt: Long,
        val isFinished: Boolean
    )

    /** "Watched lately" on the home. The History *screen* uses its own, larger cap. */
    const val HISTORY_ROW_MAX = 12

    /** "More like what you watch". */
    const val SUGGEST_ROW_MAX = 12

    /** How far back suggestions look. Beyond this the recency weight is noise anyway. */
    const val SUGGEST_HISTORY_DEPTH = 40

    const val KEEP_WATCHING_MAX = 10

    /**
     * Below this a video counts as never really started, and Keep watching does
     * not offer it back. A kid who opened something, saw four seconds and left
     * did not mean to start it, and a row full of those is a row of mistakes.
     */
    const val KEEP_WATCHING_MIN_FRACTION = 0.02f

    /**
     * At or past this, a video is finished.
     *
     * **One number, and it decides five different things**: whether Keep
     * watching offers a video back, whether the feed drops it, whether a card
     * dims and wears its WATCHED tag, whether a resume position is honoured or
     * ignored, and which of a channel's videos are on its "watched" screen.
     *
     * Deliberately strict, with a 2% grace for backing out during the credits:
     * a video the session guard cut off at 91% must stay resumable, and one
     * abandoned over the closing titles must not.
     *
     * It lived in eight places before this constant existed — `:app` twice as a
     * property and four times as a bare literal, the hub's history store, and
     * the browser's own JavaScript. Eight copies of a threshold do not throw
     * when one of them moves; they make a television and a tablet disagree
     * about whether a child has seen something, which reads as the app losing
     * their place.
     */
    const val FINISHED_FRACTION = 0.98f

    /**
     * Words that carry no signal about what a video is *about*. Kept small and
     * hand-picked rather than a real stoplist: the titles here are kids'
     * YouTube, where "for kids", "episode" and "full" appear on everything and
     * would otherwise dominate every overlap score.
     */
    private val SUGGEST_STOPWORDS = setOf(
        "the", "and", "for", "you", "your", "with", "from", "this", "that", "what",
        "how", "why", "who", "all", "new", "not", "but", "can", "his", "her", "its",
        "our", "out", "one", "two", "get", "got", "are", "was", "were", "has", "had",
        "kids", "kid", "children", "child", "video", "videos", "episode", "episodes",
        "full", "part", "official", "watch", "more", "best", "top", "compilation",
        "season", "vs", "ft", "feat", "live", "let", "lets", "make", "made", "day"
    )

    /**
     * Anything that isn't a letter or a digit splits words — Unicode-aware, so
     * a title in any script the family watches still tokenizes.
     */
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")

    /**
     * Title words worth matching on: letters and digits only, lowercased, three
     * characters or more, stopwords dropped. A set, so a title that says
     * "dinosaur" four times counts once.
     */
    fun titleKeywords(title: String): Set<String> =
        title.lowercase()
            .split(NON_WORD)
            .filter { it.length >= 3 && it !in SUGGEST_STOPWORDS }
            .toSet()

    /**
     * Round-robin across the lists, first of each, then second of each, until
     * [max] — the home feed's mixer.
     *
     * Deduplicated by [key], because the same video legitimately appears in two
     * channels' caches (a collaboration, a re-upload) and a feed that showed it
     * twice would look like a bug in the crawler.
     */
    fun <T> interleave(lists: List<List<T>>, max: Int, key: (T) -> Any): List<T> {
        val out = ArrayList<T>()
        val seen = HashSet<Any>()
        var depth = 0
        while (out.size < max && lists.any { it.size > depth }) {
            for (list in lists) {
                if (out.size >= max) break
                list.getOrNull(depth)?.let { if (seen.add(key(it))) out += it }
            }
            depth++
        }
        return out
    }

    /**
     * Seconds the card between two videos counts before the next one plays,
     * on every face: the phone's and the television's end card, and the
     * browser's, whose seconds the hub sends with the next video. Long enough
     * to read a title and press Not now; short enough that a lineup flows.
     */
    const val UP_NEXT_SECONDS = 6

    /**
     * What may autoplay after [currentUrl] on its channel: the channel's own
     * [rows] after it, in the channel's own order (newest first), wrapping to
     * the top, minus the current one and whatever [keep] refuses (a queued,
     * finished or filtered-out row). A video no longer on the list starts
     * from the top.
     *
     * The phone's player (same-channel autoplay and its "More from" row) and
     * the hub's answer to a finished video (`HubKidHome.nextAfter`) both call
     * this, so neither face orders "what plays next" for itself. The rows are
     * whatever the caller already holds - a device's cache, the hub's index -
     * so choosing costs no request.
     */
    fun <T> channelAfter(rows: List<T>, currentUrl: String, url: (T) -> String, keep: (T) -> Boolean): List<T> {
        val at = rows.indexOfFirst { url(it) == currentUrl }
        val ordered = if (at < 0) rows else rows.drop(at + 1) + rows.take(at)
        return ordered.filter { url(it) != currentUrl && keep(it) }
    }

    /**
     * The newest of [rows] by upload date.
     *
     * Rows arrive newest-first, so the first is usually the answer — but only
     * usually: a row the extractor found no date for has none, and a channel
     * that re-publishes an old upload puts it at the top with an old date on
     * it. An undated row never outranks a dated one, and `maxByOrNull` keeps
     * the FIRST maximal row, so a list with no dates at all still answers
     * "the first one", which is what the NEW badge already assumes.
     */
    fun <T> newest(rows: List<T>, publishedAt: (T) -> Long?): T? =
        rows.maxByOrNull { publishedAt(it) ?: Long.MIN_VALUE }

    /**
     * What a ▶ on a channel plays, on every face: the newest video this child
     * has not finished, else the newest. The pinned hero's play circle, the
     * Channels tab's row button and the browser's play disc on a pin all ask
     * this, so pressing "play" on a channel starts the same video on a phone,
     * a television and a tablet. The rows are the caller's, already through
     * the kid's filter; choosing reads no network.
     */
    fun <T> newestToPlay(rows: List<T>, publishedAt: (T) -> Long?, finished: (T) -> Boolean): T? =
        newest(rows.filterNot(finished), publishedAt) ?: newest(rows, publishedAt)

    /**
     * Where one channel stands for this child — the one rule for which
     * channels a child has, on every face.
     *
     * - [SHOWN]: it has a row this child may see, or it was fetched and holds
     *   nothing at all (an empty channel is still a channel, as the phone
     *   always drew it).
     * - [FETCHING]: never fetched or crawled, so nobody knows yet. A walk
     *   resolves or stamps every channel, so this cannot last for ever.
     * - [CHECKING]: rows exist, none passes yet, and some wait on screening.
     * - [HIDDEN]: every row is ruled out (blocked or too short), so the
     *   channel leaves the list: an all-ruled-out tile opens onto an empty
     *   grid, which reads as broken.
     */
    enum class Standing {
        SHOWN, FETCHING, CHECKING, HIDDEN;

        /** Still settling: counted as "N more loading…", never as a channel yet. */
        val waiting: Boolean get() = this == FETCHING || this == CHECKING

        /**
         * May stand as a door — a pinned card, a search scope — before it is
         * settled: a cold channel must appear on first launch, and one whose
         * whole feed waits on screening must not become the biggest card on
         * the page.
         */
        val reachable: Boolean get() = this == SHOWN || this == FETCHING
    }

    /**
     * A channel's [Standing] from what the caller holds of it: whether it was
     * ever [fetched], how many rows it has in [total], how many pass this
     * child's filter ([passing]) and how many wait on screening ([held]).
     * The phone passes its cache, the hub its index; the answer is the same.
     */
    fun standing(fetched: Boolean, total: Int, passing: Int, held: Int): Standing = when {
        !fetched -> Standing.FETCHING
        total == 0 || passing > 0 -> Standing.SHOWN
        held > 0 -> Standing.CHECKING
        else -> Standing.HIDDEN
    }

    /**
     * How many channels a child has, said once. [shown] counts every
     * [Standing.SHOWN] channel, pinned ones included — the list is every
     * channel, and a pin repeats one of them. [count] is null until nothing
     * is [Standing.waiting], so "48 channels" is never a number that moves
     * while the channels settle; until then a face says [waiting] more are
     * loading.
     */
    data class ChannelTally(val shown: Int, val waiting: Int) {
        val settled: Boolean get() = waiting == 0
        val count: Int? get() = if (settled) shown else null
    }

    /** The [ChannelTally] over [items], each placed by [standingOf]; a hidden channel counts for nothing. */
    fun <T> tally(items: List<T>, standingOf: (T) -> Standing): ChannelTally {
        val standings = items.map(standingOf)
        return ChannelTally(standings.count { it == Standing.SHOWN }, standings.count { it.waiting })
    }

    /** Videos of each channel taken into the feed before the mixer runs. */
    const val FEED_PER_CHANNEL = 12

    /** The whole home feed's ceiling. */
    const val FEED_MAX = 80

    /**
     * The History shelf: every video with a watch timestamp, newest first,
     * joined to whatever metadata the caches hold (first match wins — the same
     * video can sit in two sources' caches). Anything the caches have since
     * forgotten drops out: without a title or poster there is nothing to show.
     */
    fun <T> history(
        watched: Map<String, WatchPoint>,
        known: List<Video>,
        limit: Int,
        item: (Video, Float) -> T
    ): List<T> {
        val byUrl = HashMap<String, Video>(known.size)
        for (v in known) byUrl.putIfAbsent(v.url, v)
        return watched.entries.asSequence()
            .filter { (url, p) -> p.lastWatchedAt > 0 && url in byUrl }
            .sortedByDescending { it.value.lastWatchedAt }
            .take(limit)
            .map { (url, p) -> item(byUrl.getValue(url), p.fraction) }
            .toList()
    }

    /**
     * Which channels this kid lives in: channel name → how many distinct
     * videos of it they have watched, joined to [known] by url (first match
     * wins, as in [history]). A watch the caller holds no row for counts for
     * nothing — there is no channel name to credit it to.
     *
     * Built from watch history because that is the one thing every face
     * has. The phone's search used to weigh by tile opens, which the hub
     * cannot know, so the same query ranked differently on a tablet and in
     * a browser; suggestions already counted watches, spelled out twice.
     * Search ([SearchRank.Signals.channelAffinity]) and [suggestions] both
     * take this, on every face.
     */
    fun channelAffinity(watched: Map<String, WatchPoint>, known: List<Video>): Map<String, Int> {
        if (watched.isEmpty()) return emptyMap()
        val byUrl = HashMap<String, Video>(known.size)
        for (v in known) byUrl.putIfAbsent(v.url, v)
        return watched.entries.asSequence()
            .filter { it.value.lastWatchedAt > 0 }
            .mapNotNull { byUrl[it.key]?.channelName }
            .groupingBy { it }
            .eachCount()
    }

    /**
     * Keep watching: partially-watched, unfinished videos, most recently
     * watched first.
     *
     * [known] is expected to arrive **already filtered** — blocked videos gone,
     * screening-held videos gone, too-short videos gone. That is not vagueness
     * about where the filter belongs: those three questions need a config, a
     * verdict store and a limits object this module deliberately does not take,
     * and every caller has already had to answer them to draw any other shelf.
     * What this owns is *unfinished, recent, capped*.
     */
    fun <T> keepWatching(
        known: List<Video>,
        point: (String) -> WatchPoint?,
        limit: Int = KEEP_WATCHING_MAX,
        item: (Video, Float) -> T
    ): List<T> =
        known.asSequence()
            .distinctBy { it.url }
            .mapNotNull { video ->
                point(video.url)
                    ?.takeIf { !it.isFinished && it.fraction > KEEP_WATCHING_MIN_FRACTION }
                    ?.let { item(video, it.fraction) to it.lastWatchedAt }
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
            .toList()

    /**
     * "More like what you watch": unwatched videos scored by how much their
     * titles overlap the titles the kid actually watched, most recent watches
     * weighted highest, plus a nudge for channels they come back to.
     *
     * Deliberately local and explainable — no model, no network, no view
     * counts. Everything it knows comes from this kid's own history, which is
     * also why it is pure: the interesting cases (a kid with one watch, a kid
     * whose whole history is one channel) are unit tests rather than a guess.
     *
     * [watchedTitles] must be newest-first. [perChannelCap] stops a single
     * prolific channel from owning the row — the point is to widen what they
     * see, not to rebuild the channel page they already have.
     */
    fun <T> suggestions(
        watchedTitles: List<String>,
        candidates: List<T>,
        video: (T) -> Video,
        channelAffinity: Map<String, Int>,
        limit: Int,
        perChannelCap: Int = 2
    ): List<T> {
        if (watchedTitles.isEmpty() || candidates.isEmpty()) return emptyList()

        // Recency weight: the last thing they watched says more about what they
        // want next than the fiftieth thing back, but old watches still count.
        val watchedSets = watchedTitles.take(SUGGEST_HISTORY_DEPTH)
            .mapIndexed { i, t -> titleKeywords(t) to 1.0 / (1.0 + i * 0.2) }
            .filter { it.first.isNotEmpty() }
        if (watchedSets.isEmpty()) return emptyList()

        val maxAffinity = channelAffinity.values.maxOrNull()?.takeIf { it > 0 } ?: 1

        val scored = candidates.mapNotNull { candidate ->
            val v = video(candidate)
            val words = titleKeywords(v.title)
            if (words.isEmpty()) return@mapNotNull null
            var score = 0.0
            for ((watched, weight) in watchedSets) {
                val shared = words.count { it in watched }
                if (shared > 0) score += shared * weight
            }
            if (score <= 0.0) return@mapNotNull null
            // A channel they return to is worth a thumb on the scale, but never
            // enough to promote an unrelated video over a genuine title match.
            val affinity = (channelAffinity[v.channelName] ?: 0).toDouble() / maxAffinity
            candidate to score + affinity * 0.5
        }.sortedByDescending { it.second }

        val perChannel = HashMap<String, Int>()
        val out = ArrayList<T>(limit)
        for ((candidate, _) in scored) {
            if (out.size >= limit) break
            val channel = video(candidate).channelName
            val seen = perChannel.getOrDefault(channel, 0)
            if (seen >= perChannelCap) continue
            perChannel[channel] = seen + 1
            out += candidate
        }
        return out
    }
}
