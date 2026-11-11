package io.yosemitekids.hub

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.KidHome
import io.yosemitekids.app.data.LimitKind
import io.yosemitekids.app.data.bindingRemaining
import io.yosemitekids.app.data.CHANNEL_ORDER_ALPHA
import io.yosemitekids.app.data.CHANNEL_ORDER_ALPHA_DESC
import io.yosemitekids.app.data.CHANNEL_ORDER_RANDOM
import io.yosemitekids.app.data.SearchRank
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.ui.HOME_SHELVES
import io.yosemitekids.app.ui.HomeShelf
import io.yosemitekids.app.ui.KID_DARK
import io.yosemitekids.app.ui.KidState
import io.yosemitekids.app.ui.KidSurface
import io.yosemitekids.app.ui.KidWords
import io.yosemitekids.app.ui.PinnableSource
import io.yosemitekids.app.ui.VideoItem
import io.yosemitekids.app.ui.channelInitial
import io.yosemitekids.app.ui.defaultFilterFor
import io.yosemitekids.app.ui.filterVideos
import io.yosemitekids.app.ui.homeSections
import io.yosemitekids.app.ui.homeShelfTitle
import io.yosemitekids.app.ui.orderChannels
import io.yosemitekids.app.ui.surpriseMix
import io.yosemitekids.app.ui.kidTinted
import io.yosemitekids.app.ui.kidTokenRoles
import io.yosemitekids.app.ui.resolvePins
import org.json.JSONArray
import org.json.JSONObject

/** Playlists on a channel page before "See all"; the page for all of them has no cap. */
private const val STRIP_MAX = 12
/** Rows above a channel's grid, and how long each is: the phone's PLAYLIST_SHELVES_MAX and a shelf's worth. */
private const val PLAYLIST_ROWS_MAX = 3
private const val PLAYLIST_ROW_VIDEOS = 12

/**
 * The family channel orders this box can produce: every one but Most watched,
 * which needs the per-channel open counts only a device keeps. Latest video
 * reads the index's `publishedAt` (since 1.9.0).
 */
private val WEB_SORTS = setOf(
    CHANNEL_ORDER_ALPHA, CHANNEL_ORDER_ALPHA_DESC, CHANNEL_ORDER_RANDOM,
    io.yosemitekids.app.data.CHANNEL_ORDER_LATEST
)

/**
 * What a child's browser is shown — assembled here, decided everywhere else.
 *
 * ### The anti-drift rule this file exists to keep
 *
 * Not one rule about *what goes on the home screen* is written here. The shelf
 * order is [homeSections]; the shelves' contents are [KidHome]; the hero is
 * [resolvePins]; search order is [SearchRank]; what a kid may see at all is
 * [HubPolicy.catalogueFor]; the colours are [kidTinted]. Every one of those is
 * the identical function the Android app calls, in `:core` or `:crawl`.
 *
 * What is left — and it is all this class is — is **shape**: turning those
 * answers into JSON a page can draw. There are `filter`s below, and each one
 * is a *join* rather than a rule — "the rows of the channel that was asked
 * for", "the ones not already watched, for the suggester to score". A `filter`
 * here that decided what a child may see, or a `sortedBy` that decided an
 * order, would be the browser drifting from the television by exactly that
 * much; that belongs in `:core` or `:crawl` with the others.
 *
 * The page below this is held to the stricter version of the same rule, and
 * that one *is* greppable: guard 61 fails if `kid.html` grows a filter, a sort
 * or a cap of its own, or a colour.
 *
 * ### Why the payload is fat and the page is thin
 *
 * One request paints the whole home. The alternative — a call per shelf — is
 * six round trips on a tablet over house wifi before a five-year-old sees
 * anything, and six chances for one of them to fail into a half-drawn page.
 * The lists are capped by the shared rules ([KidHome.FEED_MAX] and friends), so
 * "fat" is bounded at about a hundred rows whatever the family's catalogue
 * looks like.
 */
class HubKidHome(
    private val policy: HubPolicy,
    private val store: HubStore,
    private val history: HubKidHistory,
    private val lists: HubSavedLists,
    private val searches: HubKidSearches? = null,
    /**
     * Only for the countdown's seconds: the meter knows about up to 59
     * seconds of watching the ledger has not recorded yet, and a countdown
     * that ignores them rounds. Null in the tests that have no meter, which
     * then get the whole-minute figure the ledger holds.
     */
    private val meter: HubWatchMeter? = null,
    private val now: () -> Long = System::currentTimeMillis
) {

    /**
     * One of this kid's channels shaped like a video, for the favourite-channels
     * list: the url is the channel's, the title its name, the thumbnail its
     * picture. Null for a channel that is not the kid's, so a heart cannot
     * name a sibling's channel any more than a saved video can.
     */
    fun channelRow(kidId: String, sourceId: String): Video? {
        val source = policy.catalogueFor(kidId).firstOrNull { it.entry.id == sourceId } ?: return null
        val art = policy.index.state(sourceId)?.avatarUrl ?: source.videos.firstOrNull()?.thumbnailUrl
        return Video(source.entry.url, nameOf(source), nameOf(source), art, 0L)
    }

    /**
     * One video as the family's own index holds it, **if this child may see
     * it** — null otherwise.
     *
     * The gate `/list` writes behind. It walks the same catalogue
     * `HubPolicy.mayPlay` does, so "may be saved" and "may be played" answer
     * the same question: a blocked video, a sibling's channel, or a video this
     * hub has never indexed is refused either way. The row comes from the
     * index rather than from the request, which is what stops a saved shelf
     * becoming a place to write text a child then reads.
     */
    fun rowFor(kidId: String, videoId: String): Video? =
        policy.catalogueFor(kidId)
            .asSequence()
            .flatMap { it.videos.asSequence() }
            .firstOrNull { it.videoId == videoId }
            ?.toVideo()

    /**
     * The head of this kid's Up next, as a row the page can play — or null.
     *
     * Intersected with the catalogue like every other shelf: a video queued
     * last night and blocked by a parent this morning is not what plays next.
     * The queue is in **play order**, so "the head" is genuinely the next one
     * rather than the newest.
     */
    fun nextInQueue(kidId: String): JSONObject? {
        val maySee = policy.catalogueFor(kidId).flatMap { it.videos }.map { it.toVideo() }
            .associateBy { it.url }
        val head = lists.videos(kidId, HubSavedLists.Which.QUEUE)
            .firstOrNull { it.url in maySee } ?: return null
        val watched = history.pointsFor(kidId)
        return videosJson(listOf(head to (watched[head.url]?.fraction ?: 0f)), watched, savedFor(kidId))
            .optJSONObject(0)
    }

    /**
     * What plays when [finishedId] ends - the hub's answer, because "which
     * video is next" is a decision and the page makes none (guard 61).
     *
     * Up next's head first, whatever the switch says and whatever video
     * ended: the browser's own reading, kept. The phone and the television
     * advance Up next only inside a lineup started from it (`KidSurface`'s
     * player records the difference). Then, only with the
     * parent's "Autoplay the next video" on (`autoplayNext`), the channel's
     * next unwatched video by [KidHome.channelAfter] - the rule the phone's
     * player follows - over the rows this kid may see. Never a suggestion:
     * no face autoplays into "More like what you watch". Null for nothing.
     *
     * Chosen from index rows alone. Nothing here resolves a stream: the next
     * video is fetched only when the page plays it after the card, as for
     * any press, so autoplay asks YouTube for nothing a child did not then
     * watch. The clock is not consulted here either; the route asks it first
     * (`HubKidServer.list`), so a bedtime or a break answers with its own
     * sentence and no countdown.
     *
     * The channel is the first of this kid's CHANNEL sources the finished
     * video is indexed under - never a playlist a parent added, which holds
     * anyone's videos and is not "More from", as on the phone (PlayerActivity
     * falls back to a CHANNEL tile only). A video from a playlist whose
     * uploader is not on the list autoplays nothing. The phone first tries a
     * tile named as the uploader, which differs from this only for a playlist
     * tile named exactly as its uploader.
     */
    fun nextAfter(kidId: String, finishedId: String): JSONObject? {
        nextInQueue(kidId)?.let { return it }
        val config = runCatching { store.load() }.getOrNull() ?: return null
        if (!config.autoplayNext) return null
        val source = policy.catalogueFor(kidId)
            .filter { it.entry.kind == SourceKind.CHANNEL }
            .firstOrNull { s -> s.videos.any { it.videoId == finishedId } }
            ?: return null
        val rows = source.videos.map { it.toVideo() }
        val finishedUrl = rows.firstOrNull { it.videoId == finishedId }?.url ?: return null
        val queued = lists.urls(kidId, HubSavedLists.Which.QUEUE)
        val watched = history.pointsFor(kidId)
        val next = KidHome.channelAfter(rows, finishedUrl, { it.url }) { v ->
            v.url !in queued && watched[v.url]?.isFinished != true
        }.firstOrNull() ?: return null
        return videosJson(listOf(next to (watched[next.url]?.fraction ?: 0f)), watched, savedFor(kidId))
            .optJSONObject(0)
    }

    /**
     * The card's words, from [KidWords], with one countdown line per second
     * ([KidHome.UP_NEXT_SECONDS] of them, first second first), so the page
     * counts down without composing a sentence of its own.
     */
    fun upNextWords(): JSONObject = JSONObject()
        .put("upNext", KidWords.UP_NEXT)
        .put("playNow", KidWords.PLAY_NOW)
        .put("notNow", KidWords.NOT_NOW)
        .put("playingIn", JSONArray().also { a -> for (s in 1..KidHome.UP_NEXT_SECONDS) a.put(KidWords.playingIn(s)) })

    /** A whitelist entry in the shape [resolvePins] joins against. */
    private data class PinnableEntry(override val id: String) : PinnableSource

    /**
     * Which of a kid's lists hold which urls — read **once** per payload.
     *
     * A home screen is about a hundred cards and three lists. Asking the store
     * per card would be three hundred file reads to answer a question three
     * reads can: on a NAS that is the difference between a page that paints
     * and a page that thinks about it.
     */
    private data class Saved(
        val favorites: Set<String>,
        val watchLater: Set<String>,
        val queue: Set<String>
    ) {
        companion object {
            /** For payloads that draw no hold menu, so no card claims membership. */
            val NONE = Saved(emptySet(), emptySet(), emptySet())
        }
    }

    private fun savedFor(kidId: String) = Saved(
        favorites = lists.urls(kidId, HubSavedLists.Which.FAVORITES),
        watchLater = lists.urls(kidId, HubSavedLists.Which.WATCH_LATER),
        queue = lists.urls(kidId, HubSavedLists.Which.QUEUE)
    )

    /**
     * The whole home screen for one kid.
     *
     * [viewer] is the ledger id the caller derived from its own credential —
     * never from a request — and reaches [HubPolicy.timeFor] for the countdown,
     * the block a play press would meet and the next stop ([clockJson]); [h24]
     * is how this browser's household reads a clock, for the times those
     * sentences and the blocked-times list name.
     */
    fun home(kidId: String, viewer: String?, h24: Boolean = false): JSONObject {
        val config = runCatching { store.load() }.getOrNull()
        val catalogue = policy.catalogueFor(kidId)
        val watched = history.pointsFor(kidId)
        val saved = savedFor(kidId)

        // Every video this kid may see, once, newest-first within a channel —
        // the list every shelf below is a view of.
        val everything = catalogue.flatMap { it.videos }
        val videos = everything.map { it.toVideo() }

        val out = JSONObject()
        out.put("kid", kidJson(kidId))
        out.put("theme", themeJson(kidId))
        val clock = clockJson(kidId, viewer, h24)
        out.put("time", clock.time)
        out.put("block", clock.block)
        out.put("stop", clock.stop)
        out.put("pill", clock.pill)
        out.put("windows", windowsJson(kidId, h24))
        // The You tab's schedule card heading, KidSurface's own, so the page
        // names the card as the phone does without a word of its own.
        out.put("windowsTitle", KidSurface.surface("time-block").title)
        // The kid's corner (KidSurface "kid-corner"): the heading and the three
        // looks with their chip labels, KidWords.THEMES, the list the phone's
        // sheet draws. Which one is on stays in the browser, as KidPrefs keeps
        // it on a device: a look is a viewer's, not the family's.
        out.put(
            "looks",
            JSONObject()
                .put("heading", KidWords.THEME_HEADING)
                .put(
                    "options",
                    JSONArray().also { arr ->
                        KidWords.THEMES.forEach { (id, label) -> arr.put(JSONObject().put("id", id).put("label", label)) }
                    }
                )
        )
        // How often the page says "still watching". The page times its beat
        // with this, so the cadence the watch meter's arithmetic assumes and
        // the one a browser keeps are one number (guard 61(d)).
        out.put("beatMs", HubKidServer.BEAT_SECONDS * 1000L)
        // The rows a parent added by hand (HomeRowKind: a playlist or a channel
        // as a home row), each resolved to a name and its first videos this kid
        // may see; the section list borrows the name so the page draws it. A
        // custom row with no answer leaves the list too: it would draw nothing
        // anyway, and its id may name a sibling's channel, which a kid route
        // never tells this kid (the 404 rule every other route keeps).
        val custom = customRowsJson(kidId, catalogue, watched, saved)
        val all = sectionsJson(kidId)
        val sections = JSONArray()
        for (i in 0 until all.length()) {
            val s = all.getJSONObject(i)
            val id = s.getString("id")
            if (io.yosemitekids.app.ui.HomeRowKind.isCustom(id)) {
                val row = custom.optJSONObject(id) ?: continue
                s.put("title", row.getString("title"))
            }
            sections.put(s)
        }
        out.put("sections", sections)
        out.put("custom", custom)

        // --- the hero ---------------------------------------------------
        // A pin stands as a door while its channel is shown or not crawled
        // yet (a cold channel must appear), never while its whole feed waits
        // on screening or is ruled out: Standing.reachable, the phone's rule.
        val pinnedIds = config?.pinsFor(kidId)?.map { it.sourceId }.orEmpty()
        val doors = catalogue.filter { it.standing.reachable }
        val visible = doors.map { PinnableEntry(it.entry.id) }
        val byId = doors.associateBy { it.entry.id }
        val pins = JSONArray()
        for (item in resolvePins(
            pinned = pinnedIds,
            visible = visible,
            // Nothing here knows what the kid has already seen of a channel —
            // the "new since you looked" badge is a per-device fact and the
            // browser is a device with no such memory yet. Passing the count it
            // does have keeps the line honest ("12 videos") rather than
            // inventing a freshness it cannot know.
            videoCount = { byId[it.id]?.videos?.size ?: 0 }
        )) {
            val source = byId[item.source.id] ?: continue
            val art = policy.index.state(source.entry.id)
            // What the card's play disc plays: the channel's newest video this
            // kid has not finished, else its newest - KidHome.newestToPlay, the
            // rule the phone's circle and the television's OK ask too - from
            // the rows this kid may see, as one card the page plays whole.
            val newest = KidHome.newestToPlay(
                source.videos.map { it.toVideo() },
                { it.publishedAt },
                { watched[it.url]?.isFinished == true }
            )
            pins.put(
                JSONObject()
                    .put("id", source.entry.id)
                    .put("name", nameOf(source))
                    // The letter a pictureless channel wears, decided once in :core
                    // (channelInitial), so the tablet's square says what the phone's does.
                    .put("initial", channelInitial(nameOf(source)))
                    .put("meta", item.meta)
                    // The channel's own picture, and its banner for the hero, from
                    // the crawl (ChannelIndex.setArt); a video thumbnail only for a
                    // channel crawled before the index kept them.
                    .put("thumb", art?.avatarUrl ?: source.videos.firstOrNull()?.thumbnailUrl.orEmpty())
                    .put("banner", art?.bannerUrl.orEmpty())
                    .put(
                        "play",
                        newest?.let { v ->
                            videosJson(listOf(v to (watched[v.url]?.fraction ?: 0f)), watched, saved).getJSONObject(0)
                        } ?: JSONObject.NULL
                    )
            )
        }
        out.put("pinned", pins)

        // --- the channels rail ------------------------------------------
        // The Channels tab's own order ([ordered]), hearts first, as the
        // phone's rail. No sort, because /kid/home takes none: the family's
        // order, or A to Z where this box cannot produce it. The seed is this
        // kid's and never moves, so a family order of Random is one shuffle
        // that holds across every return from a video - a rail that reorders
        // under a thumb is a bug - and the Channels tab still mixes on demand.
        // Each row says `fav`, so the hold menu opened here can take a heart
        // away as well as give one.
        // Only the channels that have settled as shown; the rest are said as
        // "N more loading…" in channelCount, as the phone's rail ends.
        val rail = ordered(kidId, catalogue.filter { it.standing == KidHome.Standing.SHOWN }, sort = null, seed = kidId.hashCode().toLong())
        val channels = JSONArray()
        for (source in rail.rows) {
            channels.put(
                JSONObject()
                    .put("id", source.entry.id)
                    .put("name", nameOf(source))
                    .put("initial", channelInitial(nameOf(source)))
                    .put("count", source.videos.size)
                    .put("fav", source.entry.url in rail.favourites)
                    // The channel's picture since 1.11.0 (the crawl keeps it); its
                    // newest video only for a channel indexed before that.
                    .put("thumb", policy.index.state(source.entry.id)?.avatarUrl ?: source.videos.firstOrNull()?.thumbnailUrl.orEmpty())
            )
        }
        out.put("channels", channels)
        out.put("channelCount", countJson(KidHome.tally(catalogue) { it.standing }))

        // --- the shelves ------------------------------------------------
        out.put(
            "keepWatching",
            videosJson(KidHome.keepWatching(videos, { watched[it] }) { v, f -> v to f }, watched, saved)
        )

        out.put(
            "videos",
            videosJson(
                // Newest first, across every channel — the same answer the
                // phone's home gives under its default chip. Interleaving
                // caps what any one channel contributes; it does not order
                // what survives, and before this the shelf opened on the
                // newest video of whichever channel came first in the list.
                io.yosemitekids.app.ui.byNewest(
                    KidHome.interleave(
                        catalogue.map { it.videos.map { row -> row.toVideo() }.take(KidHome.FEED_PER_CHANNEL) },
                        KidHome.FEED_MAX
                    ) { it.url }
                ) { it.publishedAt }
                    // A finished video leaves the feed, exactly as it does on
                    // the phone; a half-watched one keeps its bar.
                    .mapNotNull { v ->
                        val point = watched[v.url]
                        if (point?.isFinished == true) null else v to (point?.fraction ?: 0f)
                    },
                watched,
                saved
            )
        )

        // "More like what you watch" is the parent's switch (suggestSimilar).
        // Off is an EMPTY row, not a missing key: the phone's suggestionsRow
        // answers emptyList() the same way, the page draws no shelf for an
        // empty list, and a page reading `suggested` never meets undefined.
        // An unreadable config shows none - suggestions are the one shelf
        // nobody asked for.
        out.put(
            "suggested",
            if (config?.suggestSimilar != true) JSONArray() else {
                val recent = watched.entries.sortedByDescending { it.value.lastWatchedAt }
                val byUrl = videos.associateBy { it.url }
                videosJson(
                    KidHome.suggestions(
                        watchedTitles = recent.mapNotNull { byUrl[it.key]?.title },
                        candidates = videos.filter { it.url !in watched }.distinctBy { it.url },
                        video = { it },
                        channelAffinity = KidHome.channelAffinity(watched, videos),
                        limit = KidHome.SUGGEST_ROW_MAX
                    ).map { it to 0f },
                    watched,
                    saved
                )
            }
        )

        out.put(
            "history",
            videosJson(
                KidHome.history(watched, videos, KidHome.HISTORY_ROW_MAX) { v, f -> v to f },
                watched,
                saved
            )
        )
        return out
    }

    /**
     * The You tab: this kid's own shelves, in `:core`'s order, each already
     * capped and already filtered to what they may see.
     *
     * **Every shelf is declared even when it is empty**, and that is the app's
     * shape rather than an oversight: the page has one form, and an empty row
     * says what would fill it. A shelf that appeared only once it had something
     * in it would leave a child with no way to learn the gesture that fills it.
     *
     * The words come from [KidSurface], so this hub cannot describe a shelf
     * differently from the phone — which the two Compose screens managed to do
     * to "Watch later" before the manifest existed.
     */
    fun you(kidId: String, viewer: String?): JSONObject {
        val watched = history.pointsFor(kidId)
        val saved = savedFor(kidId)
        val videos = policy.catalogueFor(kidId).flatMap { it.videos }.map { it.toVideo() }

        val shelves = JSONArray()
        for (id in KidSurface.YOU_SHELVES) {
            val surface = KidSurface.surface(id)
            // Each shelf from its own store, and every one of them intersected
            // with what this kid may see RIGHT NOW. A video hearted last month
            // and blocked by a parent yesterday must not still be on her
            // Favorites shelf: the catalogue is re-consulted on every read, so
            // a block takes a shelf away the moment it is set rather than the
            // next time something is written.
            val maySee = videos.associateBy { it.url }
            val rows = when (id) {
                "history" -> KidHome.history(
                    watched, videos, KidSurface.YOU_PAGE_MAX.value
                ) { v, f -> v to f }
                "favorites" -> savedRows(kidId, HubSavedLists.Which.FAVORITES, maySee, watched)
                "watch-later" -> savedRows(kidId, HubSavedLists.Which.WATCH_LATER, maySee, watched)
                "up-next" -> savedRows(kidId, HubSavedLists.Which.QUEUE, maySee, watched)
                else -> emptyList()
            }
            // Both lists, and the cap applied HERE. The page may not slice
            // (guard 61), so "the first twelve" has to arrive already decided —
            // which is also what keeps the browser's glance the same length as
            // the phone's rather than whatever a stylesheet happened to fit.
            shelves.put(
                JSONObject()
                    .put("id", surface.id)
                    .put("title", surface.title)
                    .put("icon", surface.icon)
                    .put("emptyText", surface.emptyText)
                    .put("count", rows.size)
                    .put("preview", videosJson(rows.take(KidSurface.ROW_PREVIEW.value), watched, saved))
                    .put("videos", videosJson(rows, watched, saved))
            )
        }

        return JSONObject()
            .put("kid", kidJson(kidId))
            .put("theme", themeJson(kidId))
            .put("time", clockJson(kidId, viewer, h24 = false).time)
            .put("shelves", shelves)
    }

    /**
     * One saved list, filtered to what this kid may see and capped by the
     * shared rule.
     *
     * The [maySee] intersection is the load-bearing line. A saved list is the
     * one surface whose contents a *child* chose, so it is the one that can
     * still be holding a video a parent has since blocked, a channel they have
     * since taken off her list, or a row screening has since pulled. Filtering
     * on read rather than on write means a parent's block empties the shelf
     * immediately, instead of the next time she happens to heart something.
     *
     * And the row drawn is the catalogue's, not the one stored. Devices write
     * these lists now (`/watchstate`), so a stored title is a device's text;
     * the row a child reads comes from the family's own index, as `/kid/list`
     * already insists for a browser's own writes.
     */
    private fun savedRows(
        kidId: String,
        which: HubSavedLists.Which,
        maySee: Map<String, Video>,
        watched: Map<String, KidHome.WatchPoint>
    ): List<Pair<Video, Float>> =
        lists.videos(kidId, which)
            .mapNotNull { maySee[it.url] }
            .take(KidSurface.YOU_PAGE_MAX.value)
            .map { it to (watched[it.url]?.fraction ?: 0f) }

    /**
     * Every channel this kid may see, in the order they asked for.
     *
     * The order is [orderChannels] from `:crawl` — the app's own function, so
     * "A to Z" means the same thing on a television and a tablet, and Random
     * is the *same* random when both are given the same seed.
     *
     * Two of the app's six sorts are honestly absent, and `KidSurface`
     * records why rather than drawing controls that do nothing: Most watched
     * needs per-channel open counts the hub does not keep, and Just added
     * needs the phone's first-seen ledger. Latest video arrived with 1.9.0,
     * when the index started keeping `publishedAt` (roadmap §2M) - read here
     * the way the phone reads its cache, the newest ten rows of each channel.
     */
    fun channels(kidId: String, sort: String?, seed: Long): JSONObject {
        val catalogue = policy.catalogueFor(kidId)
        val ordered = ordered(kidId, catalogue.filter { it.standing == KidHome.Standing.SHOWN }, sort, seed)
        val arr = JSONArray()
        for (row in ordered.rows) {
            arr.put(
                JSONObject()
                    .put("id", row.entry.id)
                    .put("name", nameOf(row))
                    .put("initial", channelInitial(nameOf(row)))
                    .put("count", row.videos.size)
                    .put("fav", row.entry.url in ordered.favourites)
                    .put("thumb", policy.index.state(row.entry.id)?.avatarUrl ?: row.videos.firstOrNull()?.thumbnailUrl.orEmpty())
            )
        }
        return JSONObject()
            .put("sort", ordered.sort)
            .put("seed", seed)
            .put("channels", arr)
            // The page's heading and its count line, the phone's Channels tab title and subtitle.
            .put("title", KidSurface.surface("channels").title)
            .put("channelCount", countJson(KidHome.tally(catalogue) { it.standing }))
            // The card that leads the tab, as on the phone: the surface's title,
            // its line and its icon, so the page words none of it. The browser
            // had no way to reach Surprise at all before this card.
            .put(
                "surprise",
                JSONObject()
                    .put("title", KidSurface.surface("surprise").title)
                    .put("line", KidWords.SURPRISE_LINE)
                    .put("icon", "dice")
            )
            .put("sorts", JSONArray().put(sortJson(CHANNEL_ORDER_ALPHA, "A to Z"))
                .put(sortJson(CHANNEL_ORDER_ALPHA_DESC, "Z to A"))
                .put(sortJson(CHANNEL_ORDER_RANDOM, "Random"))
                .put(sortJson(io.yosemitekids.app.data.CHANNEL_ORDER_LATEST, "Latest video")))
    }

    /**
     * How many channels this kid has, as the page draws it: [KidHome.tally]
     * over every channel they may see. `count` is null until nothing is still
     * settling, so the page never draws a number that then moves; `more` is
     * the rail's "N more loading…" end; `line` is the Channels page's
     * subtitle, the phone's own words (the browser keeps no NEW count, so it
     * names none).
     */
    private fun countJson(t: KidHome.ChannelTally): JSONObject = JSONObject()
        .put("shown", t.shown)
        .put("waiting", t.waiting)
        .put("count", t.count ?: JSONObject.NULL)
        .put("more", if (t.waiting > 0) KidWords.moreLoading(t.waiting) else JSONObject.NULL)
        .put("line", KidWords.channelsLine(t.shown, t.waiting, fresh = 0))

    /** This kid's channels in order: the sort actually used, the rows, and the hearts that floated. */
    private class Ordered(val sort: String, val rows: List<HubPolicy.VisibleSource>, val favourites: Set<String>)

    /**
     * The hub's one channel order, [orderChannels] from `:crawl` with this
     * kid's hearts. The home rail and the Channels tab both ask here: the
     * rail used to walk the catalogue in config order, so a heart never
     * moved it and the family's order never reached it.
     */
    private fun ordered(kidId: String, catalogue: List<HubPolicy.VisibleSource>, sort: String?, seed: Long): Ordered {
        // No sort asked for is the parent's "Channel row order" - the same
        // family default the phone and the television open on (honouredBy in
        // SettingsSurface). Where the parent chose an order this box cannot
        // produce - Most watched needs open counts - A to Z is the honest
        // fallback, and the reply says
        // which order it actually used so the chips agree with the grid.
        val familyOrder = runCatching { store.load().channelOrder }.getOrDefault("")
        val favourites = lists.urls(kidId, HubSavedLists.Which.CHANNELS)
        val effective = sort?.takeIf { it.isNotBlank() }
            ?: familyOrder.takeIf { it in WEB_SORTS }
            ?: CHANNEL_ORDER_ALPHA
        val sources = catalogue.map { source ->
            Source(
                id = source.entry.id,
                url = source.entry.url,
                name = nameOf(source),
                avatarUrl = null,
                kind = source.entry.kind
            )
        }
        val byId = catalogue.associateBy { it.entry.id }
        val ordered = orderChannels(
            channels = sources,
            sort = effective,
            // Open counts are not kept on this box, so Most watched is not
            // offered here; zero makes it a stable no-op if asked for anyway.
            opens = { 0 },
            latestUpload = { id -> byId[id]?.videos?.take(10)?.mapNotNull { it.publishedAt }?.maxOrNull() },
            seed = seed,
            favourites = favourites
        )
        return Ordered(effective, ordered.mapNotNull { byId[it.id] }, favourites)
    }

    private fun sortJson(id: String, label: String) =
        JSONObject().put("id", id).put("label", label)

    /**
     * One page of a grid: the parent's "Videos before Show more" (`pageSize`)
     * applied here, because the page may cap nothing (guard 61). Null means
     * the family never set one and the whole list goes, as on the phone.
     * The reply's `from`, `more` and `total` are what the page draws the
     * button from; it asks for the next page with `from=` and appends.
     */
    private fun page(items: List<Pair<Video, Float>>, from: Int): Triple<List<Pair<Video, Float>>, Boolean, Int> {
        val size = runCatching { store.load().pageSize }.getOrNull()
        val start = from.coerceIn(0, items.size)
        val slice = if (size == null) items.drop(start) else items.drop(start).take(size)
        return Triple(slice, start + slice.size < items.size, items.size)
    }

    /**
     * A random mix across every channel this kid may see — [surpriseMix].
     *
     * Seeded, so a mix holds still for a sitting: the page sends the seed back
     * on a reload and omits it to ask for a new one. It is not the phone's
     * mix and cannot be - this pool is the whole crawled index, a device's is
     * its own cached pages, and every sitting on either face mints its own
     * seed. What the faces share is the rule: deduplicated, seeded, capped.
     */
    fun surprise(kidId: String, seed: Long): JSONObject {
        val watched = history.pointsFor(kidId)
        val saved = savedFor(kidId)
        val pool = policy.catalogueFor(kidId)
            .filter { it.entry.kind == SourceKind.CHANNEL }
            .flatMap { it.videos }
            .map { it.toVideo() }
        val mix = surpriseMix(pool, seed)
            // A finished video leaves a Surprise for the same reason it leaves
            // the feed: the point is something new.
            .filter { watched[it.url]?.isFinished != true }
        return JSONObject()
            .put("seed", seed)
            .put("videos", videosJson(mix.map { it to (watched[it.url]?.fraction ?: 0f) }, watched, saved))
    }

    /**
     * One channel's page: its name, what the parent let through of its
     * description, its videos — in the order the parent's "Channel page
     * layout" asks for, one `pageSize` at a time.
     *
     * The order is [defaultFilterFor] over [filterVideos], the same two
     * functions the phone's channel page opens with, so "Popular first" is
     * the television's order to the row: the index keeps the view count
     * since 1.9.0 (roadmap §2M). The page size is honoured the same way,
     * here and on search; guard 69 holds this file to reading what the
     * manifest says the browser honours.
     */
    fun channel(kidId: String, sourceId: String, from: Int = 0, onlyWatched: Boolean = false): JSONObject? {
        val catalogue = policy.catalogueFor(kidId)
        val source = catalogue.firstOrNull { it.entry.id == sourceId } ?: return null
        val watched = history.pointsFor(kidId)
        val saved = savedFor(kidId)
        val layout = runCatching { store.load().channelLayout }.getOrDefault("")
        // The strip: the channel's playlists the crawl has indexed, each with
        // how many of its videos THIS kid may see - the same rows the grid is
        // drawn from, so a chip never opens onto less than it promised.
        val playlists = playlistsFor(rowsById(catalogue), sourceId)
        // The rows above the grid, the phone's playlistShelves: the parent's
        // picks first, then the channel's own first playlists to make three,
        // each row the playlist's unfinished videos with Shorts dropped - the
        // same three rules the phone applies, in the same order.
        val rowIds = (source.entry.playlistIds + playlists.map { it.playlist.id }).distinct().take(PLAYLIST_ROWS_MAX)
        val playlistRows = rowIds.mapNotNull { id -> playlists.firstOrNull { it.playlist.id == id } }.mapNotNull { v ->
            val items = v.rows.map { it.toVideo() }
                .filter { it.durationSeconds !in 1..60 }
                .filter { watched[it.url]?.isFinished != true }
                .take(PLAYLIST_ROW_VIDEOS)
                .map { it to (watched[it.url]?.fraction ?: 0f) }
            if (items.isEmpty()) null
            else JSONObject().put("id", v.playlist.id).put("name", v.playlist.name).put("videos", videosJson(items, watched, saved))
        }
        val items = source.videos.map { it.toVideo() }.map { VideoItem(it, watched[it.url]?.fraction) }
        // The channel's finished videos - the phone's Watched screen, its only
        // two-level one - newest-watched first through the phone's own
        // orderByWatched. "Finished" is the hub's verdict per row, never the
        // page's (guard 61).
        val finished = items.filter { watched[it.video.url]?.isFinished == true }
        // Seeded from the channel, so "random" would hold still for a sitting;
        // the two layouts a parent can pick never reach that branch.
        val ordered = (
            if (onlyWatched) io.yosemitekids.app.ui.orderByWatched(finished) { url -> watched[url]?.lastWatchedAt ?: 0L }
            else filterVideos(items, defaultFilterFor(layout), sourceId.hashCode().toLong())
        ).map { it.video to (it.progress ?: 0f) }
        val (slice, more, total) = page(ordered, from)
        return JSONObject()
            .put("id", source.entry.id)
            .put("name", nameOf(source))
            .put("count", total)
            .put("from", from.coerceIn(0, total))
            .put("more", more)
            .put("watched", onlyWatched)
            .put("watchedCount", finished.size)
            .put("playlistCount", playlists.size)
            .put("playlists", playlistsJson(playlists.take(STRIP_MAX)))
            .put("playlistRows", JSONArray(playlistRows))
            .put("videos", videosJson(slice, watched, saved))
    }

    /** A playlist with the rows of it this kid may see, in playlist order. */
    private class VisiblePlaylist(val playlist: ChannelIndex.IndexedPlaylist, val rows: List<ChannelIndex.IndexedVideo>)

    /** Every row this kid may see, by video id: what [playlistsFor] matches a playlist's ids against. */
    private fun rowsById(catalogue: List<HubPolicy.VisibleSource>): Map<String, ChannelIndex.IndexedVideo> =
        catalogue.flatMap { it.videos }.associateBy { it.videoId }

    /**
     * The channel's indexed playlists that hold at least one video this kid
     * may see, in the channel's own order. Videos are matched across the
     * whole catalogue, not just this channel: a playlist may hold a sibling
     * channel's video, and the rule is the same as everywhere else - if it is
     * on a shelf the kid can browse, it is in the playlist too.
     *
     * [byId] is [rowsById] over the kid's catalogue, built once per request
     * by the caller. It used to be rebuilt here, inside the loops that ask
     * for one source after another: a whole-catalogue map per source.
     */
    private fun playlistsFor(byId: Map<String, ChannelIndex.IndexedVideo>, sourceId: String): List<VisiblePlaylist> {
        val listing = policy.index.loadPlaylists(sourceId) ?: return emptyList()
        return listing.playlists.mapNotNull { p ->
            val rows = p.videoIds?.mapNotNull { byId[it] } ?: return@mapNotNull null
            if (rows.isEmpty()) null else VisiblePlaylist(p, rows)
        }
    }

    private fun playlistsJson(playlists: List<VisiblePlaylist>): JSONArray {
        val arr = JSONArray()
        playlists.forEach { v ->
            arr.put(
                JSONObject()
                    .put("id", v.playlist.id)
                    .put("name", v.playlist.name)
                    .put("thumb", v.playlist.thumbnailUrl ?: v.rows.first().thumbnailUrl.orEmpty())
                    .put("count", v.rows.size)
            )
        }
        return arr
    }

    /** Every playlist of one channel, for the See-all page; null when the channel is not this kid's. */
    fun playlists(kidId: String, sourceId: String): JSONObject? {
        val catalogue = policy.catalogueFor(kidId)
        val source = catalogue.firstOrNull { it.entry.id == sourceId } ?: return null
        val playlists = playlistsFor(rowsById(catalogue), sourceId)
        return JSONObject()
            .put("id", source.entry.id)
            .put("name", nameOf(source))
            .put("count", playlists.size)
            .put("playlists", playlistsJson(playlists))
    }

    /**
     * One playlist as a page: its videos this kid may see, in playlist order,
     * paged like a channel. Found by walking the kid's own channels, so a
     * playlist of a channel they may not see is the same 404 as one that does
     * not exist - the rule every kid route keeps.
     */
    fun playlist(kidId: String, playlistId: String, from: Int = 0): JSONObject? {
        val catalogue = policy.catalogueFor(kidId)
        val byId = rowsById(catalogue)
        val (source, found) = catalogue.firstNotNullOfOrNull { src ->
            playlistsFor(byId, src.entry.id).firstOrNull { it.playlist.id == playlistId }?.let { src to it }
        } ?: return null
        val watched = history.pointsFor(kidId)
        val saved = savedFor(kidId)
        val ordered = found.rows.map { it.toVideo() }.map { it to (watched[it.url]?.fraction ?: 0f) }
        val (slice, more, total) = page(ordered, from)
        return JSONObject()
            .put("id", found.playlist.id)
            .put("name", found.playlist.name)
            .put("channel", nameOf(source))
            .put("channelId", source.entry.id)
            .put("count", total)
            .put("from", from.coerceIn(0, total))
            .put("more", more)
            .put("videos", videosJson(slice, watched, saved))
    }

    /**
     * Search, ranked by [SearchRank] — the same order the phone's search page
     * puts things in, for the reason that page was reordered: a child looking
     * for Mario should not have to scroll past seventy videos of everything
     * else to find one.
     */
    fun search(
        kidId: String,
        query: String,
        from: Int = 0,
        order: String = io.yosemitekids.app.data.SearchOrder.BEST,
        remember: Boolean = false
    ): JSONObject {
        val terms = SearchRank.terms(query)
        // Remembered only when the page says the child meant it (Enter, a chip),
        // never on the keystrokes a search-as-you-type page sends.
        if (remember && terms.isNotEmpty() && from == 0) searches?.add(kidId, query)
        val catalogue = policy.catalogueFor(kidId)
        val watched = history.pointsFor(kidId)
        val saved = savedFor(kidId)
        val rows = catalogue.flatMap { it.videos }
        val videos = rows.map { it.toVideo() }.distinctBy { it.url }
        // The phone's two functions over the rows catalogueFor let through:
        // ChannelIndex.search is the match (this file had its own copy of
        // the rule) and KidHome.channelAffinity the weight, so one query
        // ranks the same on a tablet and here.
        val hits = ChannelIndex.search(query, rows).map { it.toVideo() }.distinctBy { it.url }
        val signals = SearchRank.Signals(
            channelAffinity = KidHome.channelAffinity(watched, videos),
            // A hearted video ranks higher here as it does on the phone; the
            // page used to send an empty set (roadmap 2N).
            favourites = saved.favorites,
            watched = watched.keys
        )
        val ranked = SearchRank.rank(hits, terms, query, signals) {
            SearchRank.Key(it.title, it.channelName, it.url)
        }
        // The kid's chip, through the phone's own SearchOrder. Seeded from the
        // query so "Mix it up" holds still from one page to the next.
        val effective = order.takeIf { it in io.yosemitekids.app.data.SearchOrder.ALL }
            ?: io.yosemitekids.app.data.SearchOrder.BEST
        val arranged = io.yosemitekids.app.data.SearchOrder.order(
            ranked, effective, query.lowercase().hashCode().toLong(), publishedAt = { it.publishedAt }
        ) { it.durationSeconds }
        // Paged like a channel: the same "Videos before Show more" the phone's
        // grid honours on its search results.
        val (slice, more, total) = page(arranged.map { it to (watched[it.url]?.fraction ?: 0f) }, from)
        // The words an empty result says, KidSurface's, split here so the
        // page sets them without cutting a string. On every reply, so the
        // page decides nothing about when.
        val emptyLine = KidSurface.surface("search-results")
        return JSONObject()
            .put("query", query)
            .put("empty", JSONObject().put("headline", emptyLine.emptyHeadline).put("hint", emptyLine.emptyHint))
            .put("count", total)
            .put("from", from.coerceIn(0, total))
            .put("more", more)
            .put("order", effective)
            .put("orders", JSONArray().also { arr ->
                io.yosemitekids.app.data.SearchOrder.ALL.forEach { arr.put(sortJson(it, io.yosemitekids.app.data.SearchOrder.label(it))) }
            })
            .put("recent", JSONArray(searches?.recent(kidId) ?: emptyList<String>()))
            .put("videos", videosJson(slice, watched, saved))
    }

    /** The × on a recent-search chip: one term gone, the list that is left. */
    fun forgetSearch(kidId: String, query: String): List<String> = searches?.remove(kidId, query) ?: emptyList()

    fun clearSearches(kidId: String): List<String> = searches?.clear(kidId) ?: emptyList()

    // --- shape ----------------------------------------------------------

    private fun nameOf(source: HubPolicy.VisibleSource): String =
        source.entry.label?.takeIf { it.isNotBlank() }
            ?: source.videos.firstOrNull()?.channelName
            ?: source.entry.url

    /**
     * One row on a shelf, as the page needs it.
     *
     * [finished] and [resumeMs] are carried rather than derived in the browser,
     * and that is the point: "past 98% counts as done" and "start from where
     * they were" are rules, and the page is not allowed to hold one
     * ([KidHome.FINISHED_FRACTION], guard 61). It used to spell 0.98 and 0.02
     * itself, which made it the eighth and ninth copy of a threshold.
     */
    private fun videosJson(
        items: List<Pair<Video, Float>>,
        watched: Map<String, KidHome.WatchPoint>,
        saved: Saved = Saved.NONE
    ): JSONArray {
        val arr = JSONArray()
        // "Channel · 3 days ago" is composed HERE, with the phone's own metaLine
        // and relativeAge from :core, so the page draws it verbatim (guard 61)
        // and the parent's switch is read once per payload, not once per card.
        val showAge = runCatching { store.load().showVideoAge }.getOrDefault(false)
        for ((video, progress) in items) {
            val point = watched[video.url]
            arr.put(
                JSONObject()
                    .put("id", video.videoId.orEmpty())
                    .put("title", video.title)
                    .put("channel", video.channelName)
                    .put(
                        "meta",
                        io.yosemitekids.app.ui.metaLine(
                            video.channelName,
                            if (showAge) io.yosemitekids.app.ui.relativeAge(video.publishedAt, now()) else null
                        )
                    )
                    .put("thumb", video.thumbnailUrl.orEmpty())
                    .put("seconds", video.durationSeconds)
                    .put("progress", progress)
                    .put("finished", point?.isFinished ?: false)
                    // Where to start. Zero for a video never watched, and zero
                    // for a finished one — starting a finished video four
                    // seconds from its end is the resume nobody wants.
                    .put(
                        "resumeMs",
                        if (point == null || point.isFinished) 0L
                        else (point.fraction.toDouble() * video.durationSeconds * 1000).toLong()
                    )
                    // Which of the kid's lists this row is already in, so the
                    // hold menu can offer "Remove from Favorites" rather than
                    // adding a second copy. Computed once per payload from
                    // three sets, not once per card from three file reads.
                    .put("fav", video.url in saved.favorites)
                    .put("later", video.url in saved.watchLater)
                    .put("queued", video.url in saved.queue)
            )
        }
        return arr
    }

    private fun kidJson(kidId: String): JSONObject {
        val profile = runCatching { store.load().profile(kidId) }.getOrNull()
        return JSONObject()
            .put("id", kidId)
            .put("name", profile?.name.orEmpty())
            .put("avatar", profile?.avatar.orEmpty())
            // The face keeps the kid's colour in every look, as ProfileAvatar
            // draws it on the phone; the theme below is the room, not the face.
            .apply { if (profile != null) put("tint", io.yosemitekids.app.ui.Argb.css(profile.colorArgb.toInt())) }
    }

    /**
     * This kid's own colours, as CSS custom properties the page sets on `<html>`
     * over the generated stylesheet.
     *
     * The "My colour" theme tints the ground toward the colour the child picked,
     * and no build-time stylesheet can enumerate a runtime choice — `KidTokensCss`
     * says exactly this in its own KDoc, and names [kidTinted] as the way to do
     * it without a second table. This is that call. The four signal hues are then
     * re-derived for the tinted ground with [kidTokenRoles], because a coral that
     * carried text on the neutral dark does not necessarily carry it on a pink
     * one, and the whole point of that function is to move it until it does.
     */
    private fun themeJson(kidId: String): JSONObject {
        val profile = runCatching { store.load().profile(kidId) }.getOrNull()
            ?: return JSONObject()
        val tinted = kidTinted(KID_DARK, profile.colorArgb.toInt())
        val out = JSONObject()
        for ((role, argb) in tinted.roles()) out.put("--yk-$role", io.yosemitekids.app.ui.Argb.css(argb))
        for ((role, argb) in kidTokenRoles(tinted.background)) {
            out.put("--yk-$role", io.yosemitekids.app.ui.Argb.css(argb))
        }
        // The light in the room, at the phone's strength (KidWash). Only this
        // theme carries it, so on Dark and Light the page's fallback leaves the
        // wash off, as a transparent surfaceTint does on the app.
        for ((role, argb) in io.yosemitekids.app.ui.KidWash.layers(profile.colorArgb.toInt())) {
            out.put("--yk-$role", io.yosemitekids.app.ui.Argb.css(argb))
        }
        return out
    }

    /**
     * The countdown, or null when this kid has no daily budget.
     *
     * Straight from [HubPolicy.timeFor] — the same numbers the play route will
     * refuse on, so the page cannot promise minutes the hub will not honour.
     *
     * The countdown block, for /kid/home and for every beat on /kid/progress.
     *
     * Internal rather than private because the progress route built its own
     * copy of these six fields, three lines under a comment saying "two shapes
     * for one pill is how a countdown comes to say different things on the
     * same screen a minute apart". There were two shapes, and when the seconds
     * arrived only one of them got them.
     */
    internal fun timeJson(kidId: String, viewer: String?): Any = clockJson(kidId, viewer, h24 = false).time

    /**
     * [timeJson]'s block from a verdict already taken, and the meter's
     * unsettled remainder ([clockJson] reads both once for all three blocks).
     */
    private fun dayJson(verdict: HubPolicy.Decision, unsettled: Long): Any {
        val ledgered = verdict.today ?: return JSONObject.NULL
        // Folded into `spent` rather than subtracted from `left` afterwards,
        // which is the whole repair here. It used to come off `leftSeconds`
        // alone, so the seconds and the sentence beside them in the same
        // payload were computed from two different numbers — a countdown
        // saying two things on one screen, which is the exact failure this
        // function was made `internal` to stop.
        val today = ledgered.copy(spentMs = ledgered.spentMs + unsettled)
        val leftSeconds = today.leftMs / 1000L
        return JSONObject()
            // Base and bonus apart, because "forty minutes, and fifteen of
            // them a grown-up gave you" is a different sentence from "fifty
            // five minutes", and only one of them is true about a day.
            .put("baseMinutes", (today.baseMs / 60_000L).toInt())
            .put("bonusMinutes", (today.bonusMs / 60_000L).toInt())
            .put("budgetMinutes", (today.budgetMs / 60_000L).toInt())
            .put("spentMinutes", (today.spentMs / 60_000L).toInt())
            .put("leftMinutes", (today.leftMs / 60_000L).toInt())
            .put("leftSeconds", leftSeconds)
            // The fractions come from :core too. A page that divided for
            // itself would round differently from the hub's own cut-off and
            // draw a full bar while the video was still playing.
            .put("spentFraction", today.spentFraction)
            .put("bonusFraction", today.bonusFraction)
            // The sentence, from :core, so the tablet and the television count
            // down in the same words — and from the SAME seconds as the
            // numbers above it.
            .put("say", KidWords.timeLeft(leftSeconds).sentence)
            .put("low", leftSeconds <= KidWords.LOW_SECONDS)
            .put("allowed", verdict.allowed)
            .put("reason", verdict.reason)
    }

    /**
     * The clock blocks one payload carries — the day, the block a play press
     * would meet, the next stop, and the pill — from ONE verdict, so they
     * cannot describe two different moments.
     */
    internal data class ClockJson(val time: Any, val block: Any, val stop: Any, val pill: Any)

    /**
     * Everything the page draws about time, for /kid/home and every beat on
     * /kid/progress: [ClockJson.time] is the day's countdown ([timeJson]'s
     * block), [ClockJson.block] the hub's sentence for what a play press
     * would meet right now (null when nothing would), and [ClockJson.stop]
     * the first rule that will end watching — a sitting, a bedtime or the
     * day, whichever comes first (null when none applies).
     *
     * `stop` is apart from `time` on purpose. The time block is one
     * consistent day — its minutes, seconds and sentence agree with each
     * other and with the parent's bar — and a bedtime ten minutes away does
     * not make the day ten minutes long. A page that warns before a stop
     * warns from `stop`; one that draws the day draws `time`. [h24] spells
     * the reopening time the way this browser's household reads a clock.
     *
     * [ClockJson.pill] is what the header's pill draws: the stop's words,
     * whole (figure, unit, clock, sentence, spoken), because the pill names
     * the clock that binds — "15 min this sitting" — exactly as the phone's
     * does from the same `bindingRemaining`. The page used to choose between
     * `stop` and `time` for itself, which is the page deciding (guard 61).
     * Null while a rule refuses, as the phone hides its pill under the
     * banner: a refusal is said in words, not counted.
     */
    internal fun clockJson(kidId: String, viewer: String?, h24: Boolean): ClockJson {
        val verdict = policy.timeFor(kidId, viewer)
        // The seconds the ledger has not written down yet. Without them the
        // last minute is a lie: a child reads "1 minute left" for sixty
        // seconds and then stops mid-sentence.
        val unsettled = viewer?.let { meter?.unsettledMs(it, kidId) } ?: 0L
        // The page's state, from the verdict's refusal code by the one
        // constructor the device calls too (guard 96), so the browser rests
        // when and as the television does: its sentence, its icon, and when
        // it lifts, in seconds from now for the page's own wake-up timer.
        val state = stateOf(verdict, h24)
        val block: Any =
            if (!state.resting) JSONObject.NULL
            else JSONObject()
                .put("reason", verdict.reason)
                .put("say", state.say)
                // The banner's words, beside the icon (KidState.banner).
                .put("banner", state.banner)
                .put("icon", state.icon)
                .put("untilSeconds", state.untilMillis?.let { ((it - now()) / 1000L).coerceAtLeast(0L) } ?: JSONObject.NULL)
        // The meter's sitting is current to the last beat; only the day's
        // minutes have an unwritten remainder, so only the budget loses it.
        val adjusted = verdict.remaining.map {
            if (it.kind == LimitKind.BUDGET) it.copy(ms = (it.ms - unsettled).coerceAtLeast(0L)) else it
        }
        // The rule that binds, by the tie-break every face uses, so the
        // browser names the same clock the television does.
        val binding = bindingRemaining(adjusted)
        val stop: Any = binding?.let(::clockWordsJson) ?: JSONObject.NULL
        val pill: Any = if (!verdict.allowed) JSONObject.NULL else binding?.let(::clockWordsJson) ?: JSONObject.NULL
        return ClockJson(dayJson(verdict, unsettled), block, stop, pill)
    }

    /**
     * One rule's time left in KidWords' pieces, for `stop` and `pill`: the
     * seconds, the words the phone's pill stacks (`amount` over `clock`, and
     * `figure` and `unit` apart for a face that stacks those), the sentence
     * (`say`) and what a screen reader reads (`spoken`), whether it is inside
     * the warning (`low`, at KidWords.LOW_SECONDS), and which kind of clock
     * it is. Every string is :core's, so the page joins nothing.
     */
    private fun clockWordsJson(r: io.yosemitekids.app.data.Remaining): JSONObject {
        val seconds = r.ms / 1000L
        val words = KidWords.timeLeft(seconds, r.kind, r.label)
        return JSONObject()
            .put("seconds", seconds)
            .put("amount", words.amount)
            .put("figure", words.figure)
            .put("unit", words.unit)
            .put("clock", words.clock)
            .put("say", words.sentence)
            .put("spoken", words.spoken)
            .put("low", seconds <= KidWords.LOW_SECONDS)
            .put("kind", r.kind.name.lowercase(java.util.Locale.ROOT))
    }

    /**
     * What a CHILD reads about a refusal: KidWords.refusal over the verdict's
     * code, the window's name and the reopening time — the call a device
     * makes with the same three arguments, so a bedtime is one sentence on
     * the television and in the browser.
     */
    internal fun say(v: HubPolicy.Decision, h24: Boolean): String =
        stateOf(v, h24).say ?: KidWords.refusal(v.sayKey)

    /**
     * The page's [KidState] for a verdict: watching when it allows, else
     * [KidState.of] over the code the child's words are keyed by, the
     * window's name, and the reopening spelled in this household's clock and
     * as an instant — the four arguments `SessionGuard.kidState` passes.
     */
    private fun stateOf(v: HubPolicy.Decision, h24: Boolean): KidState =
        if (v.allowed) KidState.Watching
        else KidState.of(v.sayKey, v.windowLabel, v.reopensAtMinute?.let { KidWords.clock(it, h24) }, v.reopensAt)

    /**
     * This kid's blocked windows as the phone's You card lists them: every
     * window the rules hold, named and spanned in KidWords' words, whether
     * or not one is skipped tonight — the card says when watching stops on
     * an ordinary day, and the banner says what is true now.
     */
    private fun windowsJson(kidId: String, h24: Boolean): JSONArray {
        val out = JSONArray()
        val windows = runCatching { store.load().limitsFor(kidId).windows }.getOrNull().orEmpty()
        for (w in windows) {
            out.put(
                JSONObject()
                    .put("label", KidWords.windowLabel(w.label))
                    .put("span", KidWords.windowSpan(w.startMin, w.endMin, h24))
            )
        }
        return out
    }

    /**
     * A parent-added row per custom section: `playlist:<id>` is that playlist's
     * rows this kid may see (the same rows the playlist page draws), and
     * `channel:<id>` that channel's newest. Finished videos leave the row and
     * the row is capped like a shelf; a row with nothing left is absent, and
     * the page then draws nothing for it - the same rule every shelf keeps.
     *
     * Which source a row draws is HomeRows.rowSource over this kid's
     * catalogue, the join the phone makes over its tiles: a row for a
     * channel this kid cannot see, or a playlist none of their channels is
     * known to own, has no answer here on either face.
     */
    private fun customRowsJson(
        kidId: String,
        catalogue: List<HubPolicy.VisibleSource>,
        watched: Map<String, KidHome.WatchPoint>,
        saved: Saved
    ): JSONObject {
        val obj = JSONObject()
        val sections = runCatching { store.load().homeRowsFor(kidId) }.getOrDefault(emptyList())
        val visible = catalogue.map { it.entry }
        // Built on the first playlist row, never for a home with none.
        val byId by lazy { rowsById(catalogue) }
        for (section in sections) {
            if (!section.enabled || !io.yosemitekids.app.ui.HomeRowKind.isCustom(section.id)) continue
            val hit = io.yosemitekids.app.data.HomeRows.rowSource(section.id, visible) { e ->
                policy.index.loadPlaylists(e.id)?.playlists?.map { it.id }.orEmpty()
            } ?: continue
            val src = catalogue.first { it.entry.id == hit.entry.id }
            val playlistId = hit.playlistId
            val found: Pair<String, List<ChannelIndex.IndexedVideo>>? =
                if (playlistId == null) nameOf(src) to src.videos
                else playlistsFor(byId, src.entry.id).firstOrNull { it.playlist.id == playlistId }
                    ?.let { it.playlist.name to it.rows }
            val (title, rows) = found ?: continue
            val items = rows.map { it.toVideo() }
                .filter { watched[it.url]?.isFinished != true }
                .take(PLAYLIST_ROW_VIDEOS)
                .map { it to (watched[it.url]?.fraction ?: 0f) }
            if (items.isEmpty()) continue
            obj.put(section.id, JSONObject().put("title", title).put("videos", videosJson(items, watched, saved)))
        }
        return obj
    }

    /**
     * The shelves, in order, with their enabled flags: the parent's
     * arrangement of this kid's home (`Whitelist.homeRowsFor`, the same
     * call the phone makes) reconciled against this build's catalogue by
     * [homeSections] in `:core`. The ordering rule was never written here,
     * which is why the row editor reached the browser the day the field did.
     */
    private fun sectionsJson(kidId: String): JSONArray {
        val arr = JSONArray()
        val saved = runCatching { store.load().homeRowsFor(kidId) }.getOrDefault(homeSections(emptyList()))
        for (section in saved) {
            arr.put(
                JSONObject()
                    .put("id", section.id)
                    .put("enabled", section.enabled)
                    .put("title", titleOf(section.id))
            )
        }
        return arr
    }

    /** One spelling for every face: `homeShelfTitle` in `:core`, never words of this page's own. */
    private fun titleOf(id: String): String = homeShelfTitle(id)

}
