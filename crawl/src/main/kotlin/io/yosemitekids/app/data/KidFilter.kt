package io.yosemitekids.app.data

/**
 * "May this child see this row?" — the parent's blocks, the minimum length
 * and screening, always together, for every row a child is shown.
 *
 * The three rules were spelled out by hand seventeen times in the phone's
 * view model, twice in the player and once more in the hub, and the copies
 * drifted the way copies do: the player's two rows (autoplay / "More from",
 * and Similar) tested the blocks and nothing else. So a video the title
 * screen had BLOCKED, or had not judged yet, could be queued for autoplay —
 * and the deep check that should have caught it at the press fails open
 * when the provider is down, which is exactly when a title verdict is all
 * there is. One object is the fix: a rule that cannot be half-applied
 * because nobody applies it but this.
 *
 * Who asks: every phone and television shelf, both player rows, the
 * parent's home rows, search, and the hub's `HubPolicy.catalogueFor` and
 * `mayPlay` — so the browser's shelves and its play answer are this too —
 * and the hub's catalogue queue, which asks [awaits] of every indexed row.
 * Guard 46 fails a row rule spelled anywhere else, and a kid-facing filter
 * built on `Whitelist.isBlockedFor` alone.
 *
 * What it does not decide: WHICH SOURCES a kid reaches — that is
 * `WhitelistEntry.visibleTo`, joined to tiles by [KidReach] — and the
 * clock, which stops playing and never hides a row. The offline shelf is
 * the one shelf that does not ask: a download is a video a parent already
 * approved for this device, and it must play with no network to screen it.
 *
 * The fields are private so no caller can test the block set by hand
 * beside it. A null [store] consults no screening at all: the view model's
 * tests have no screener, and a device without one shows what the parent's
 * own rules allow, as it always has.
 */
class KidFilter(
    private val blocked: Set<String>,
    /** The kid's "hide videos shorter than", in seconds; 0 = no rule. */
    private val minSeconds: Long,
    private val store: ScreeningStore?,
    private val rules: ScreeningRules
) {

    /**
     * Why a row is refused, first rule first. Three values rather than a
     * Boolean because the hub answers each with its own reason code (a
     * parent's log must tell "blocked" from "not screened yet"), and search
     * counts "awaiting screening" apart from what a parent ruled out.
     */
    enum class Refusal { BLOCKED, TOO_SHORT, NOT_SCREENED }

    /** Whether a parent blocked this id for this kid, family-wide or for them alone. */
    fun blocks(videoId: String?): Boolean = videoId != null && videoId in blocked

    // Unknown durations (0) pass: a live stream, or a row stored before
    // durations were, is not a clip. A too-short video is hidden outright,
    // never held for review, so it never counts as waiting on screening.
    private fun tooShort(v: Video): Boolean =
        minSeconds > 0 && v.durationSeconds in 1 until minSeconds

    /** The first rule that refuses [v], or null when it may be shown. */
    fun refusal(v: Video): Refusal? = judge(v, v.videoId)

    /**
     * The same, for an index row. The block is tested against the row's own
     * id, as the hub always tested it, rather than the one a [Video] parses
     * back out of its watch URL — a row whose id does not parse must still
     * meet the parent's block.
     */
    fun refusal(row: ChannelIndex.IndexedVideo): Refusal? = judge(row.toVideo(), row.videoId)

    private fun judge(v: Video, id: String?): Refusal? = when {
        blocks(id) -> Refusal.BLOCKED
        tooShort(v) -> Refusal.TOO_SHORT
        store != null && !Screening.isVisible(store, rules, v) -> Refusal.NOT_SCREENED
        else -> null
    }

    fun passes(v: Video): Boolean = refusal(v) == null

    fun passes(row: ChannelIndex.IndexedVideo): Boolean = refusal(row) == null

    /** Refused by a parent's own rule (a block or the length), which no verdict can clear. */
    fun ruledOut(v: Video): Boolean = blocks(v.videoId) || tooShort(v)

    /** Refused by screening alone: what a shelf counts as "held". */
    fun held(v: Video): Boolean = refusal(v) == Refusal.NOT_SCREENED

    /**
     * Hidden only for want of a verdict: no parent's rule refuses it, and a
     * screening call could still clear it. Narrower than [held], which also
     * counts what the screener already held for review or blocked - a
     * second call about those would be paid for and change nothing. What
     * the hub's catalogue queue asks of every row (CatalogueQueue.waiting),
     * so "what still needs screening" is decided where "what may be shown"
     * is.
     */
    fun awaits(v: Video): Boolean =
        store != null && !ruledOut(v) && Screening.needsScreening(store, rules, v)

    /** One channel's rows as a parent's channel page counts them. See [tally]. */
    data class Tally(val shown: Int, val waiting: Int, val held: Int, val blocked: Int)

    /**
     * Why each of [rows] is or is not shown, counted for a parent: shown;
     * waiting for a verdict ([awaits]: a screening call could still clear
     * it); held back by the screener (REVIEW, BLOCK, or an ALLOW the
     * strictest kid does not share); blocked by a parent's own rule. Three
     * kinds of hidden because a parent does three different things about
     * them: wait, review, or nothing. Both channel pages count with this,
     * the phone's source page and the console's channel row, so they can
     * differ by what each face has indexed, never by the rule. A row listed
     * twice counts twice: these are the channel's rows as its page lists them.
     */
    fun tally(rows: List<Video>): Tally {
        var shown = 0
        var waiting = 0
        var held = 0
        var blocked = 0
        for (v in rows) {
            when (refusal(v)) {
                null -> shown++
                Refusal.BLOCKED, Refusal.TOO_SHORT -> blocked++
                Refusal.NOT_SCREENED -> if (awaits(v)) waiting++ else held++
            }
        }
        return Tally(shown, waiting, held, blocked)
    }

    /**
     * The same blocks and length over other screening inputs. The phone lays
     * its screener's live rules over the filter it built at refresh, because
     * the channel notes move as tiles resolve and the screening batches judge
     * by those.
     */
    fun withRules(r: ScreeningRules): KidFilter = KidFilter(blocked, minSeconds, store, r)

    /** [withRules] with only the channel notes replaced (uploader name → the parent's note). */
    fun withNotes(n: Map<String, String>): KidFilter = withRules(rules.copy(channelNotes = n))

    companion object {
        /** Nothing ruled out and no screening: the state before a config has been read. */
        val NONE = KidFilter(emptySet(), 0, null, ScreeningRules())

        /**
         * The filter for [kidId] under [config]. [limits] is handed in rather
         * than read because a device resolves its rules FOR itself
         * (`SessionGuard.rulesFor`, guard 80) and the hub, which has no
         * device, asks `limitsFor`; only the minimum length is read from it.
         */
        fun of(
            config: Whitelist,
            kidId: String?,
            limits: Limits,
            store: ScreeningStore?,
            channelNotes: Map<String, String> = emptyMap()
        ): KidFilter = KidFilter(
            config.blockedIdsFor(kidId),
            (limits.minVideoMinutes ?: 0) * 60L,
            store,
            ScreeningRules(config.ai, config.allowedIdsFor(kidId), channelNotes, kidId)
        )

        /**
         * The parent's view, for a channel page's [tally]: the family's own
         * blocks and allow-overrides (not one kid's), no length rule (that is
         * per kid, and a parent's page lists the channel, not a shelf), and
         * the strictest kid's verdict (no active kid reads Entry.verdict), so
         * "held" means held for someone. Never a child's shelf: a per-kid
         * block or allow is not in it, and a child's filter is [of].
         */
        fun forParent(
            config: Whitelist,
            store: ScreeningStore?,
            channelNotes: Map<String, String> = emptyMap()
        ): KidFilter = KidFilter(
            config.blockedIdsFor(null),
            0L,
            store,
            ScreeningRules(config.ai, config.allowedIdsFor(null), channelNotes, null)
        )

        /**
         * The family's channel notes, keyed by uploader name: the one rule
         * both screening faces judge a verdict's note by, the hub's policy
         * and catalogue queue and the phone's screener (DeepCheck.notesByChannelName).
         *
         * A note covers what a CHANNEL entry uploaded wherever it is shown,
         * keyed by the uploader names on the rows the face holds for it
         * ([uploadersOf]), and a playlist's note covers nothing. The first
         * noted channel in the parent's order wins a shared uploader name.
         *
         * One note per uploader is what lets a verdict be current or stale
         * whichever shelf draws the video: the hub used to apply each entry's
         * note to its own rows, so a video on a noted channel and on a
         * parent's playlist had two current notes at once. And one rule for
         * both faces is what lets a verdict minted on one be current on the
         * other: the phone used to key by a tile's name, which is a parent's
         * label when there is one (a channel renamed on YouTube after it was
         * added keeps its old one), with the last entry winning, so its
         * verdicts read stale on the hub and the browser hid what phones
         * showed. The faces can still differ by which rows each holds, never
         * by the rule.
         */
        fun familyNotes(
            entries: List<WhitelistEntry>,
            uploadersOf: (WhitelistEntry) -> Iterable<String>
        ): Map<String, String> {
            val notes = LinkedHashMap<String, String>()
            for (entry in entries) {
                if (entry.kind != SourceKind.CHANNEL) continue
                val note = entry.aiNote?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                for (name in uploadersOf(entry)) {
                    if (name.isNotBlank()) notes.putIfAbsent(name, note)
                }
            }
            return notes
        }

        /** [familyNotes] for a face that holds index rows by source id: the hub. */
        fun familyNotes(
            config: Whitelist,
            rowsOf: (String) -> List<ChannelIndex.IndexedVideo>
        ): Map<String, String> = familyNotes(config.sources) { e -> rowsOf(e.id).map { it.channelName } }
    }
}

/**
 * Which of the family's tiles, playlist rows and downloads a kid can reach.
 * The tile cache is the whole family's — every refresh saves every entry's
 * tile — so a reader that takes it whole reaches a sibling's channels: the
 * player's Similar row did, and it found autoplay's source by uploader name
 * across the same list.
 *
 * An instance answers one narrower question, for a channel's OWN playlist
 * (one opened from a channel's page or made a home row, never one the
 * parent added as a source): a channel curates whatever it likes into its
 * playlists, a stranger's videos included, and the kid's rows must not reach
 * past their own channels through it. [keeps] a row whose uploader is one
 * of this kid's channels, or that already sits on one of their sources. The
 * browser gets the same answer another way — it only ever draws a playlist's
 * indexed rows that are in the kid's catalogue. The uploader half exists
 * because a phone's caches are shallow: catalogue membership alone would
 * empty a channel's playlist of its own back catalogue.
 */
class KidReach(
    /** Uploader names of this kid's CHANNEL sources, from their cached rows (never the tile name, which a label renames). */
    private val uploaders: Set<String>,
    /** Every video id on any of this kid's sources. */
    private val videoIds: Set<String>
) {

    fun keeps(v: Video): Boolean {
        val id = v.videoId
        return (v.channelName.isNotBlank() && v.channelName in uploaders) || (id != null && id in videoIds)
    }

    companion object {

        /**
         * The tiles of entries visible to [kidId], in [tiles]' order. Joined by
         * URL, never by id or name: resolution canonicalizes `@handle` and
         * `user/` ids to their UC… form, and a parent's label renames a tile.
         */
        fun tilesFor(config: Whitelist, kidId: String?, tiles: List<Source>): List<Source> {
            val mine = config.sources.filter { it.visibleTo(kidId) }.mapTo(HashSet()) { it.url }
            return tiles.filter { it.url in mine }
        }

        /**
         * The reach of a kid whose sources and their cached rows are [mine].
         * Only a CHANNEL source vouches for its uploader: a playlist source's
         * rows can be anyone's, so they count by id alone.
         */
        fun of(mine: List<Pair<Source, List<Video>>>): KidReach {
            val uploaders = HashSet<String>()
            val ids = HashSet<String>()
            for ((source, rows) in mine) {
                for (v in rows) {
                    if (source.kind == SourceKind.CHANNEL && v.channelName.isNotBlank()) uploaders += v.channelName
                    v.videoId?.let { ids += it }
                }
            }
            return KidReach(uploaders, ids)
        }

        /**
         * The tiles of entries [kidId] may NOT see — what [tilesFor] leaves
         * out, minus any URL that a visible entry also names (two entries for
         * one channel, one of them restricted, is still a channel they have).
         */
        fun siblingTiles(config: Whitelist, kidId: String?, tiles: List<Source>): List<Source> {
            val (mine, theirs) = config.sources.partition { it.visibleTo(kidId) }
            val mineUrls = mine.mapTo(HashSet()) { it.url }
            val theirUrls = theirs.mapTo(HashSet()) { it.url }.apply { removeAll(mineUrls) }
            return tiles.filter { it.url in theirUrls }
        }

        /**
         * Which of the downloads [want] (video ids) belong to a sibling: held
         * by a source only they may see ([theirs]) and by none of this kid's
         * ([mine]). A download records its video and uploader name, never its
         * source, so the video id is the only join every cache row, index row
         * and download shares — and a parent's label renames a channel, which
         * is how a name join let a restricted channel's downloads through.
         * A download no source holds stays: the parent approved it for this
         * device, as they did a sideloaded file. Neither sequence is read
         * when there is nothing to place, and [mine] only when [theirs]
         * placed something.
         */
        fun siblingsOnly(want: Set<String>, theirs: Sequence<String>, mine: Sequence<String>): Set<String> {
            if (want.isEmpty()) return emptySet()
            val placed = theirs.filterTo(HashSet()) { it in want }
            if (placed.isEmpty()) return emptySet()
            val alsoMine = HashSet<String>()
            for (id in mine) {
                if (id in placed && alsoMine.add(id) && alsoMine.size == placed.size) break
            }
            return placed - alsoMine
        }
    }
}
