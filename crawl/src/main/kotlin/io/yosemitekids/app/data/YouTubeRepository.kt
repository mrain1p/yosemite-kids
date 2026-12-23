package io.yosemitekids.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/**
 * A tile on the home screen: a whitelisted channel or playlist.
 *
 * It is a [PinnableSource] because that is all the shared hero row in `:core`
 * asks of a thing a parent can pin — an id to match against. The phone, the
 * television and the hub therefore resolve a pinned row with one fail-closed
 * join rather than one each.
 */
data class Source(
    override val id: String,
    /** Canonical YouTube URL — may be a /user/, /c/ or /@handle form, not just /channel/. */
    val url: String,
    val name: String,
    val avatarUrl: String?,
    val kind: SourceKind,
    /** Screen-time drain rate in percent (100 = normal, 0 = FREE), from the whitelist entry. */
    val timeMultiplierPercent: Int = 100,
    /**
     * The channel's own description, **already through [SafeText.forKids]** —
     * the raw one is a list of ways to leave the app and never enters the
     * model. Null when the channel wrote none, or wrote nothing but links.
     * Stripped here, at the boundary, rather than where it is drawn, so no
     * future screen can render it by accident (guard 52).
     */
    val about: String? = null,
    /** The channel's banner, for a hero; null for a playlist and for a cache row from before 1.11.0. */
    val bannerUrl: String? = null
) : io.yosemitekids.app.ui.PinnableSource

data class Video(
    val url: String,
    val title: String,
    val channelName: String,
    val thumbnailUrl: String?,
    val durationSeconds: Long,
    /**
     * YouTube's lifetime view count, when the extractor had it. Only ever
     * used to *order* a channel's videos ("Popular first"); no screen shows a
     * number — popularity contests are the part of YouTube this app leaves out.
     */
    val viewCount: Long? = null,
    /**
     * Upload time, epoch ms, when the extractor had a date for it. Orders the
     * channel row by "latest video" and nothing else; a null keeps the feed's
     * own (newest-first) order, so no build ever needs a re-crawl for it.
     */
    val publishedAt: Long? = null
) {
    val videoId: String?
        // Sideloaded files carry a synthetic yosemitekids://local/<hash> URL; the
        // hash is 16 hex chars so it can't collide with an 11-char YouTube id.
        get() = if (LocalUrls.isLocal(url)) url.removePrefix(LocalUrls.PREFIX)
        else VIDEO_ID.find(url)?.groupValues?.get(1)

    companion object {
        // Compiled once: videoId runs per-video in every screening/filter pass.
        private val VIDEO_ID = Regex("[?&]v=([A-Za-z0-9_-]{11})")

        /**
         * The watch-page URL for an id — the inverse of [videoId], and here
         * rather than at the call sites because the whole project keys watch
         * history, favourites and the queue by this string. A second spelling
         * (`youtu.be/…`, or the same URL with `&t=0`) is not a bug that throws;
         * it is a resume position that silently never matches the video it
         * belongs to.
         */
        fun watchUrl(videoId: String): String = "https://www.youtube.com/watch?v=$videoId"
    }
}

/** All YouTube access goes through NewPipeExtractor — no API key, no quota, no ads. */
class YouTubeRepository {

    private val youtube = ServiceList.YouTube

    companion object {
        /**
         * How long a channel's or playlist's info is answered from memory.
         * Internal because `WarmPace.PULL_FRESH_MS` is this number: a pull
         * asking sooner would be answered from here anyway (guard 106).
         */
        internal const val INFO_TTL_MS = 10 * 60 * 1000L
        // Shared across instances so MainActivity and PlayerActivity reuse fetches.
        // A ChannelInfo keeps its whole parsed channel page reachable, several
        // MB each, and a warm walk or a crawl visits every channel the family
        // has: upstream measured 47 of them holding 165 MB on a television
        // with a 192 MB heap. Each walk finishes a channel before it starts
        // the next, so a handful is all a page ever finds waiting here.
        private val channelInfoCache = BoundedCache<ChannelInfo>(6)
        private val playlistInfoCache = BoundedCache<PlaylistInfo>(12)
        private val channelTabCache = BoundedCache<ChannelTabInfo>(12)

        /**
         * Two priority lanes: user taps never queue behind background warming.
         * YouTube throttles bursts, so both lanes are narrow.
         */
        private val interactiveFetches = Semaphore(3)
        private val backgroundFetches = Semaphore(1)

        /** Per-key locks so concurrent callers join one in-flight fetch, not duplicate it. */
        private val fetchLocks = ConcurrentHashMap<String, Mutex>()

        /** Resolved streams, shared like the caches above so the player and the checker reuse one. */
        private val playbackCache = PlaybackCache()

        /**
         * Whether a first page is the source's whole list ([UploadsPage.whole]).
         * A playlist's first page carries a continuation whenever there is more.
         * A channel's Videos tab sometimes does not - the quirk
         * [IndexCrawler.FULL_PAGE] names - so there a missing continuation
         * counts only on a short page. Read as whole, a full first page would
         * cut a channel a kid had scrolled through back to thirty rows.
         */
        internal fun wholeFirstPage(channelTab: Boolean, nextPage: Page?, rows: Int): Boolean =
            nextPage == null && (!channelTab || rows < IndexCrawler.FULL_PAGE)

        /**
         * Delay before each retry, chosen by failure class; empty = permanent, fail fast.
         * ContentNotAvailable covers geo-blocked, paid, private, age-restricted and
         * terminated-account errors — retrying those only wastes a fetch lane and delays
         * the player's skip-to-next. A ReCaptcha (429) gets one long pause: hammering a
         * rate limit makes it worse.
         */
        internal fun retryDelaysFor(e: Throwable): LongArray = when (e) {
            is ContentNotAvailableException -> longArrayOf()
            is ReCaptchaException -> longArrayOf(4_000)
            else -> longArrayOf(800, 2_500)
        }

        /**
         * A plain copy of a tab's link handler. The extractor's own one
         * captures the whole parsed channel page, and a feed's handle lives as
         * long as the screen or the crawl cursor holding it. Paging needs only
         * these fields, which is also how a stored cursor is rebuilt.
         */
        internal fun detached(tab: ListLinkHandler): ListLinkHandler =
            ListLinkHandler(tab.originalUrl, tab.url, tab.id, tab.contentFilters, tab.sortFilter)

        /** Escalating backoff with ±20% jitter: most extractor failures are transient. */
        internal suspend fun <T> retrying(
            what: String,
            sleep: suspend (Long) -> Unit = { delay(it) },
            block: () -> T
        ): T {
            var attempt = 1
            while (true) {
                try {
                    return block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val delays = retryDelaysFor(e)
                    if (attempt > delays.size) throw e
                    val backoff = (delays[attempt - 1] * (0.8 + Math.random() * 0.4)).toLong()
                    println(
                        "Yosemite Kids: $what failed on attempt $attempt " +
                            "(${e.javaClass.simpleName}: ${e.message}) — retrying in ${backoff}ms"
                    )
                    sleep(backoff)
                    attempt++
                }
            }
        }
    }

    /** TTL memo + in-flight dedup + rate limiting, shared by all info fetches. */
    private suspend fun <T> memoized(
        key: String,
        cache: BoundedCache<T>,
        limiter: Semaphore,
        what: String,
        fetch: () -> T
    ): T {
        fun fresh(): T? = cache[key]
            ?.let { (ts, v) -> if (System.currentTimeMillis() - ts < INFO_TTL_MS) v else null }

        fresh()?.let { return it }
        val lock = fetchLocks.computeIfAbsent(key) { Mutex() }
        lock.withLock {
            fresh()?.let { return it }
            val started = System.currentTimeMillis()
            return limiter.withPermit { retrying(what) { fetch() } }
                .also {
                    cache[key] = System.currentTimeMillis() to it
                    println("Yosemite Kids: $what fetched in ${System.currentTimeMillis() - started}ms")
                }
        }
    }

    private suspend fun channelInfo(id: String, url: String, limiter: Semaphore): ChannelInfo =
        memoized("c:$id", channelInfoCache, limiter, "channel $id") {
            ChannelInfo.getInfo(youtube, url)
        }

    private suspend fun playlistInfo(id: String, url: String, limiter: Semaphore): PlaylistInfo =
        memoized("p:$id", playlistInfoCache, limiter, "playlist $id") {
            PlaylistInfo.getInfo(youtube, url)
        }

    /**
     * The channel's own playlists — its Playlists tab, first page only, in
     * YouTube's order — for the "By playlist" channel layout. Background lane:
     * the channel's videos are what the kid is waiting on, the shelves can
     * follow. Channels without the tab (Topic channels) come back empty.
     */
    suspend fun channelPlaylists(source: Source, max: Int = 30): List<PlaylistRef> =
        withContext(Dispatchers.IO) {
            val info = channelInfo(source.id, source.url, backgroundFetches)
            val tab = info.tabs.firstOrNull { ChannelTabs.PLAYLISTS in it.contentFilters }
                ?: return@withContext emptyList()
            val page = memoized("pl:${source.id}", channelTabCache, backgroundFetches, "playlists of ${source.id}") {
                ChannelTabInfo.getInfo(youtube, tab)
            }
            page.relatedItems
                .filterIsInstance<org.schabi.newpipe.extractor.playlist.PlaylistInfoItem>()
                .mapNotNull { item ->
                    val id = PlaylistRefs.playlistIdFrom(item.url) ?: return@mapNotNull null
                    PlaylistRef(
                        id = id,
                        url = item.url,
                        name = item.name,
                        thumbnailUrl = item.thumbnails.pick(QualityTargets.videoThumbMinWidth),
                        videoCount = item.streamCount
                    )
                }
                .distinctBy { it.id }
                .take(max)
        }


    /** A hero is wide: the smallest banner still sharp across a phone's width, and never the 2560 one a TV would decode. */
    private val BANNER_MIN_WIDTH = 1060

    /**
     * The smallest image at least [minWidth] wide, else the largest known,
     * else the last — full-res thumbnails (1280×720) are needlessly slow to
     * fetch and decode on a TV.
     */
    private fun List<org.schabi.newpipe.extractor.Image>.pick(minWidth: Int): String? {
        val known = filter { it.width > 0 }.sortedBy { it.width }
        return known.firstOrNull { it.width >= minWidth }?.url
            ?: known.lastOrNull()?.url
            ?: lastOrNull()?.url
    }

    /** Opaque handle for fetching further pages of a source's videos. */
    sealed interface FeedHandle {
        data class ChannelTab(val tab: ListLinkHandler) : FeedHandle
        data class Playlist(val url: String) : FeedHandle
    }

    data class UploadsPage(
        val videos: List<Video>,
        val handle: FeedHandle?,
        val nextPage: Page?,
        /**
         * The channel's own picture and banner, when the page came from a
         * channel: the crawl keeps them in the index (ChannelIndex.setArt) so a
         * browser's channel card and hero wear the channel rather than its
         * newest video. Null for a playlist and for a page past the first.
         */
        val avatarUrl: String? = null,
        val bannerUrl: String? = null,
        /**
         * This first page is the source's whole list ([wholeFirstPage]), so
         * anything a cache holds beyond it has left the source - a video a
         * parent took out of a whitelisted playlist, say. False for a page
         * past the first, and whenever it cannot be told.
         */
        val whole: Boolean = false
    )

    suspend fun source(entry: WhitelistEntry, background: Boolean = false): Source =
        withContext(Dispatchers.IO) {
            val limiter = if (background) backgroundFetches else interactiveFetches
            when (entry.kind) {
                SourceKind.CHANNEL -> {
                    val info = channelInfo(entry.id, entry.url, limiter)
                    // Canonicalize /user/ and @handle entries to their UC id so the
                    // RSS fast-path and cache keys work uniformly. Seed the memo under
                    // the canonical key too, so the tap-path never refetches.
                    val id = info.id?.takeIf { it.startsWith("UC") } ?: entry.id
                    if (id != entry.id) {
                        channelInfoCache["c:$id"] = System.currentTimeMillis() to info
                    }
                    Source(id, entry.url, entry.label ?: info.name,
                        info.avatars.pick(QualityTargets.avatarMinWidth), entry.kind,
                        entry.timeMultiplierPercent,
                        about = SafeText.forKids(info.description),
                        bannerUrl = info.banners.pick(BANNER_MIN_WIDTH))
                }
                SourceKind.PLAYLIST -> {
                    val info = playlistInfo(entry.id, entry.url, limiter)
                    Source(entry.id, entry.url, entry.label ?: info.name,
                        info.thumbnails.pick(QualityTargets.videoThumbMinWidth), entry.kind,
                        entry.timeMultiplierPercent,
                        about = SafeText.forKids(info.description?.content))
                }
            }
        }

    suspend fun uploadsPage(source: Source, background: Boolean = false): UploadsPage =
        withContext(Dispatchers.IO) {
            val limiter = if (background) backgroundFetches else interactiveFetches
            when (source.kind) {
                SourceKind.CHANNEL -> {
                    val info = channelInfo(source.id, source.url, limiter)
                    val videosTab = info.tabs.firstOrNull { ChannelTabs.VIDEOS in it.contentFilters }
                    if (videosTab == null) {
                        // Auto-generated "Topic" channels have no Videos tab; their
                        // content lives in the auto uploads playlist (UC… → UU…).
                        val channelId = info.id?.takeIf { it.startsWith("UC") }
                            ?: return@withContext UploadsPage(emptyList(), null, null)
                        val uploadsId = "UU" + channelId.removePrefix("UC")
                        val url = "https://www.youtube.com/playlist?list=$uploadsId"
                        val pl = playlistInfo(uploadsId, url, limiter)
                        return@withContext UploadsPage(
                            videos = pl.relatedItems.filterIsInstance<StreamInfoItem>().map { it.toVideo() },
                            handle = FeedHandle.Playlist(url),
                            nextPage = pl.nextPage,
                            whole = wholeFirstPage(false, pl.nextPage, pl.relatedItems.size)
                        )
                    }
                    val tab = memoized("t:${source.id}", channelTabCache, limiter, "uploads of ${source.id}") {
                        ChannelTabInfo.getInfo(youtube, videosTab)
                    }
                    UploadsPage(
                        videos = tab.relatedItems.filterIsInstance<StreamInfoItem>().map { it.toVideo() },
                        handle = FeedHandle.ChannelTab(detached(videosTab)),
                        nextPage = tab.nextPage,
                        avatarUrl = info.avatars.pick(QualityTargets.avatarMinWidth),
                        bannerUrl = info.banners.pick(BANNER_MIN_WIDTH),
                        // Counted before the filter: a full quirk page that is
                        // half Shorts is still a full page.
                        whole = wholeFirstPage(true, tab.nextPage, tab.relatedItems.size)
                    )
                }
                SourceKind.PLAYLIST -> {
                    val info = playlistInfo(source.id, source.url, limiter)
                    UploadsPage(
                        videos = info.relatedItems.filterIsInstance<StreamInfoItem>().map { it.toVideo() },
                        handle = FeedHandle.Playlist(source.url),
                        nextPage = info.nextPage,
                        whole = wholeFirstPage(false, info.nextPage, info.relatedItems.size)
                    )
                }
            }
        }

    suspend fun moreUploads(handle: FeedHandle, page: Page, background: Boolean = false): UploadsPage =
        withContext(Dispatchers.IO) {
            val limiter = if (background) backgroundFetches else interactiveFetches
            val more = limiter.withPermit {
                retrying("more uploads") {
                    when (handle) {
                        is FeedHandle.ChannelTab -> ChannelTabInfo.getMoreItems(youtube, handle.tab, page)
                        is FeedHandle.Playlist -> PlaylistInfo.getMoreItems(youtube, handle.url, page)
                    }
                }
            }
            UploadsPage(
                videos = more.items.filterIsInstance<StreamInfoItem>().map { it.toVideo() },
                handle = handle,
                nextPage = more.nextPage
            )
        }

    /** A channel found via admin search, ready to be whitelisted. */
    data class ChannelResult(
        val name: String,
        val url: String,
        val avatarUrl: String?,
        val subscriberCount: Long,
        /** The listing's one-line blurb ("science for kids"); null when YouTube shows none. */
        val description: String?
    )

    /** Parent-facing channel search for the admin UI (no IDs, no URLs to paste). */
    suspend fun searchChannels(query: String): List<ChannelResult> =
        withContext(Dispatchers.IO) {
            val handler = youtube.searchQHFactory.fromQuery(query, listOf("channels"), "")
            val info = interactiveFetches.withPermit {
                retrying("channel search '$query'") { SearchInfo.getInfo(youtube, handler) }
            }
            info.relatedItems
                .filterIsInstance<ChannelInfoItem>()
                .map {
                    ChannelResult(
                        name = it.name,
                        url = it.url,
                        avatarUrl = it.thumbnails.pick(160),
                        subscriberCount = it.subscriberCount,
                        description = it.description?.trim()?.takeIf { d -> d.isNotEmpty() }
                    )
                }
        }

    /** A playlist found via search (AI discovery), ready to be whitelisted. */
    data class PlaylistResult(
        val name: String,
        val url: String,
        val thumbnailUrl: String?,
        val uploaderName: String?,
        val videoCount: Long
    )

    suspend fun searchPlaylists(query: String): List<PlaylistResult> =
        withContext(Dispatchers.IO) {
            val handler = youtube.searchQHFactory.fromQuery(query, listOf("playlists"), "")
            val info = interactiveFetches.withPermit {
                retrying("playlist search '$query'") { SearchInfo.getInfo(youtube, handler) }
            }
            info.relatedItems
                .filterIsInstance<org.schabi.newpipe.extractor.playlist.PlaylistInfoItem>()
                .map {
                    PlaylistResult(
                        name = it.name,
                        url = it.url,
                        thumbnailUrl = it.thumbnails.pick(160),
                        uploaderName = it.uploaderName?.takeIf { n -> n.isNotBlank() },
                        videoCount = it.streamCount
                    )
                }
        }

    /**
     * Fast first paint for a cold channel: YouTube's RSS feed is one tiny (~30KB)
     * request returning the latest 15 videos — seconds instead of the extractor's
     * heavyweight page chain. No durations; thumbnails derived from video IDs.
     */
    suspend fun quickFeed(channelId: String): List<Video> = withContext(Dispatchers.IO) {
        val request = okhttp3.Request.Builder()
            .url("https://www.youtube.com/feeds/videos.xml?channel_id=$channelId")
            .build()
        val xml = Http.client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext emptyList()
            resp.body?.string().orEmpty()
        }
        val entryRegex = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
        val idRegex = Regex("<yt:videoId>([A-Za-z0-9_-]{11})</yt:videoId>")
        val titleRegex = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL)
        val nameRegex = Regex("<name>(.*?)</name>", RegexOption.DOT_MATCHES_ALL)

        entryRegex.findAll(xml).mapNotNull { entry ->
            val body = entry.groupValues[1]
            val videoId = idRegex.find(body)?.groupValues?.get(1) ?: return@mapNotNull null
            Video(
                url = "https://www.youtube.com/watch?v=$videoId",
                title = titleRegex.find(body)?.groupValues?.get(1)?.unescapeXml() ?: return@mapNotNull null,
                channelName = nameRegex.find(body)?.groupValues?.get(1)?.unescapeXml().orEmpty(),
                thumbnailUrl = "https://i.ytimg.com/vi/$videoId/" +
                    (if (QualityTargets.videoThumbMinWidth >= 480) "hqdefault.jpg" else "mqdefault.jpg"),
                durationSeconds = 0
            )
        }.toList()
    }

    private fun String.unescapeXml(): String = this
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")

    /** A side-loadable subtitle track (URL + enough metadata to select one). */
    data class Subtitle(
        val url: String,
        val mimeType: String,
        val languageTag: String,
        val name: String,
        val autoGenerated: Boolean
    ) {
        /** What a picker calls it: one language often has a written track and an automatic one, named alike. */
        val label: String get() = if (autoGenerated) "$name (auto)" else name
    }

    data class AudioTrack(
        val url: String,
        val languageTag: String,
        val name: String,
        val original: Boolean
    )

    /** What the player should feed ExoPlayer. Separate audio → merge for HD. */
    data class Playback(
        val title: String,
        val videoUrl: String,
        val audioUrl: String?,
        val subtitles: List<Subtitle> = emptyList(),
        val audioTracks: List<AudioTrack> = emptyList(),
        /** Uploader-written page fields, carried for the pre-play deep check —
         *  the StreamInfo fetch already paid for them. Empty for local files. */
        val description: String = "",
        val tags: List<String> = emptyList()
    )

    /** Human-authored tracks first — auto-captions are a fallback, not a default. */
    private fun subtitlesOf(info: StreamInfo): List<Subtitle> =
        info.subtitles.mapNotNull { s ->
            val mime = when (s.format) {
                org.schabi.newpipe.extractor.MediaFormat.VTT -> "text/vtt"
                org.schabi.newpipe.extractor.MediaFormat.TTML -> "application/ttml+xml"
                org.schabi.newpipe.extractor.MediaFormat.SRT -> "application/x-subrip"
                else -> null
            } ?: return@mapNotNull null
            val url = s.content?.takeIf { s.isUrl } ?: return@mapNotNull null
            Subtitle(
                url = url,
                mimeType = mime,
                languageTag = s.languageTag.orEmpty(),
                name = s.displayLanguageName.orEmpty().ifEmpty { s.languageTag.orEmpty() },
                autoGenerated = s.isAutoGenerated
            )
        }.sortedBy { it.autoGenerated }

    /**
     * Resolve playback streams lazily (URLs expire). With [maxHeight] set, picks a
     * video-only stream up to that height plus the best audio (merged at playback —
     * this is how 720p+ is reached; muxed streams cap around 360p). Falls back to
     * muxed when separation isn't available. Age-restricted videos are refused.
     *
     * Answered from [PlaybackCache] while a resolve for the same page and
     * ceiling is fresh (twenty minutes): a replay, "Up next" back to a video
     * just watched, or a quality step back to a ceiling already resolved
     * costs no extraction. [cached] = false bypasses it both ways: a download
     * wants the freshest URLs it can get and must not seed a cache it never
     * reads. A failed playback calls [forgetPlayback].
     */
    suspend fun resolvePlayback(videoPageUrl: String, maxHeight: Int?, cached: Boolean = true): Playback {
        if (cached) playbackCache.get(videoPageUrl, maxHeight, System.currentTimeMillis())?.let { return it }
        val playback = extractPlayback(videoPageUrl, maxHeight)
        if (cached) playbackCache.put(videoPageUrl, maxHeight, playback, System.currentTimeMillis())
        return playback
    }

    /** The video's streams are bad (playback failed on them): resolve afresh next time, at any ceiling. */
    fun forgetPlayback(videoPageUrl: String) = playbackCache.forget(videoPageUrl)

    private suspend fun extractPlayback(videoPageUrl: String, maxHeight: Int?): Playback =
        withContext(Dispatchers.IO) {
            val info = interactiveFetches.withPermit {
                retrying("stream $videoPageUrl") { StreamInfo.getInfo(youtube, videoPageUrl) }
            }
            check(info.ageLimit == 0) { "This video is age-restricted and can't be played here." }

            if (maxHeight != null) {
                val videoOnly = info.videoOnlyStreams
                    .filter { it.content != null && it.height in 1..maxHeight }
                // Prefer mp4 at the best height; fall back to any container.
                val bestVideo = videoOnly
                    .filter { it.format == org.schabi.newpipe.extractor.MediaFormat.MPEG_4 }
                    .maxByOrNull { it.height }
                    ?: videoOnly.maxByOrNull { it.height }
                val audioTracks = info.audioStreams
                    .filter { it.content != null }
                    .groupBy { stream ->
                        listOf(
                            stream.audioTrackId ?: stream.audioLocale?.toLanguageTag() ?: "default",
                            stream.audioTrackType?.name.orEmpty(),
                            stream.audioTrackName.orEmpty()
                        ).joinToString(":")
                    }
                    .values
                    .mapNotNull { streams -> streams.maxByOrNull { it.averageBitrate } }
                    // Original first, then bitrate as a deterministic tiebreak:
                    // some multi-language videos flag no track ORIGINAL, and
                    // without the tiebreak the default (first) track — what a
                    // kid hears — would be whichever dub grouped first.
                    .sortedWith(
                        compareByDescending<org.schabi.newpipe.extractor.stream.AudioStream> {
                            it.audioTrackType ==
                                org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL
                        }.thenByDescending { it.averageBitrate }
                    )
                    .map { stream ->
                        val locale = stream.audioLocale
                        AudioTrack(
                            url = stream.content,
                            languageTag = locale?.toLanguageTag().orEmpty(),
                            name = stream.audioTrackName
                                ?: locale?.getDisplayLanguage(locale).orEmpty()
                                .ifBlank { "Original" },
                            original = stream.audioTrackType ==
                                org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL
                        )
                    }
                val bestAudio = audioTracks.firstOrNull()
                if (bestVideo != null && bestAudio != null) {
                    return@withContext Playback(
                        info.name, bestVideo.content, bestAudio.url, subtitlesOf(info), audioTracks,
                        description = info.description?.content.orEmpty(),
                        tags = info.tags.orEmpty()
                    )
                }
            }
            val muxed = info.videoStreams
                .filter { !it.isVideoOnly }
                .maxByOrNull { it.height }
                ?: error("No playable stream found")
            Playback(
                info.name, muxed.content, null, subtitlesOf(info),
                description = info.description?.content.orEmpty(),
                tags = info.tags.orEmpty()
            )
        }

    private fun StreamInfoItem.toVideo() = Video(
        url = url,
        title = name,
        channelName = uploaderName.orEmpty(),
        thumbnailUrl = thumbnails.pick(QualityTargets.videoThumbMinWidth),
        durationSeconds = duration,
        // -1 is the extractor's "unknown"; kept only for the popular-first
        // sort, never shown to anyone.
        viewCount = viewCount.takeIf { it >= 0 },
        // When the video came out. A channel tab carries it; search hits and
        // related items often don't, and an absent date is simply unknown —
        // never guessed, since "today" on a five-year-old video is worse
        // than saying nothing.
        publishedAt = runCatching { uploadDate?.offsetDateTime()?.toInstant()?.toEpochMilli() }
            .getOrNull()
    )

    /**
     * One rendition of a video as DASH needs it: a URL with the init and
     * index byte ranges that let a browser's media source play it a segment
     * at a time. Only streams YouTube serves that way qualify (progressive
     * DASH: init and index ranges present); everything else is left out.
     */
    data class DashStream(
        val itag: Int,
        val url: String,
        val mimeType: String,
        val codec: String,
        val bitrate: Int,
        val width: Int,
        val height: Int,
        val fps: Int,
        val initStart: Int,
        val initEnd: Int,
        val indexStart: Int,
        val indexEnd: Int,
        /** Bytes in the whole stream when the player response said; -1 otherwise (a HEAD tells). */
        val contentLength: Long
    )

    /** Every DASH-capable rendition of one video, video-only sorted best first and audio best first. */
    data class DashSet(val title: String, val durationSeconds: Long, val video: List<DashStream>, val audio: List<DashStream>)

    /**
     * The video-only and audio-only renditions of [videoPageUrl] a browser can
     * play through Media Source Extensions - the hub's HD path (HubDash).
     * Video renditions up to [maxHeight], mp4 first because Safari plays no
     * WebM; audio in the original language first. Age-restricted videos are
     * refused as they are for playback.
     */
    suspend fun dashStreams(videoPageUrl: String, maxHeight: Int): DashSet =
        withContext(Dispatchers.IO) {
            val info = interactiveFetches.withPermit {
                retrying("dash $videoPageUrl") { StreamInfo.getInfo(youtube, videoPageUrl) }
            }
            check(info.ageLimit == 0) { "This video is age-restricted and can't be played here." }
            fun mime(format: org.schabi.newpipe.extractor.MediaFormat?): String? = when (format) {
                org.schabi.newpipe.extractor.MediaFormat.MPEG_4 -> "video/mp4"
                org.schabi.newpipe.extractor.MediaFormat.M4A -> "audio/mp4"
                org.schabi.newpipe.extractor.MediaFormat.WEBM -> "video/webm"
                org.schabi.newpipe.extractor.MediaFormat.WEBMA -> "audio/webm"
                else -> null
            }
            val video = info.videoOnlyStreams.mapNotNull { s ->
                val item = s.itagItem ?: return@mapNotNull null
                val m = mime(s.format) ?: return@mapNotNull null
                if (s.content == null || s.height !in 1..maxHeight) return@mapNotNull null
                if (item.initStart < 0 || item.indexEnd <= 0) return@mapNotNull null
                DashStream(
                    itag = s.itag, url = s.content, mimeType = m, codec = s.codec.orEmpty(),
                    bitrate = if (s.bitrate > 0) s.bitrate else s.height * 2000,
                    width = s.width, height = s.height, fps = s.fps,
                    initStart = item.initStart, initEnd = item.initEnd,
                    indexStart = item.indexStart, indexEnd = item.indexEnd,
                    contentLength = item.contentLength
                )
            }.sortedWith(compareBy<DashStream> { it.mimeType != "video/mp4" }.thenByDescending { it.height }.thenByDescending { it.bitrate })
            val audio = info.audioStreams.mapNotNull { s ->
                val item = s.itagItem ?: return@mapNotNull null
                val m = mime(s.format) ?: return@mapNotNull null
                if (s.content == null || item.initStart < 0 || item.indexEnd <= 0) return@mapNotNull null
                DashStream(
                    itag = s.itag, url = s.content, mimeType = m, codec = s.codec.orEmpty(),
                    bitrate = if (s.averageBitrate > 0) s.averageBitrate * 1000 else 128_000,
                    width = 0, height = 0, fps = 0,
                    initStart = item.initStart, initEnd = item.initEnd,
                    indexStart = item.indexStart, indexEnd = item.indexEnd,
                    contentLength = item.contentLength
                ) to (s.audioTrackType == org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL)
            }.sortedWith(compareBy<Pair<DashStream, Boolean>> { it.first.mimeType != "audio/mp4" }.thenByDescending { it.second }.thenByDescending { it.first.bitrate })
                .map { it.first }
            DashSet(info.name, info.duration, video, audio)
        }
}
