package io.yosemitekids.hub

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.KidHome
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.PROFILE_COLORS
import io.yosemitekids.app.data.Pin
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.TimeWindow
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import io.yosemitekids.app.ui.HOME_SHELVES
import io.yosemitekids.app.ui.IconSet
import io.yosemitekids.app.ui.KidState
import io.yosemitekids.app.ui.KidSurface
import io.yosemitekids.app.ui.KidWords
import io.yosemitekids.app.ui.channelInitial
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * What a child's browser is shown.
 *
 * The load-bearing test here is [the browse filter is the play filter]: every
 * video that reaches a shelf is one the play route would allow, and every one
 * it would refuse on catalogue grounds is on no shelf at all. That equivalence
 * is the whole reason `HubKidHome` calls `HubPolicy.catalogueFor` instead of
 * assembling a list of its own — a shelf built from a looser filter is a child
 * tapping a card and being told no, which is the worst of both: they saw it,
 * and they cannot have it.
 *
 * Everything else here is the same claim in smaller pieces — a sibling's
 * channel, a blocked video, a clip under the minimum length — plus the two
 * things the payload carries that no other test would notice were missing: the
 * kid's own colours, and a countdown that agrees with the policy.
 */
class HubKidHomeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 2026-09-07T09:00:00Z — 21:00 Monday in Auckland, as HubPolicyTest uses. */
    private val clock = 1_788_771_600_000L

    private val leo = "aaaa1111"
    private val noa = "bbbb2222"

    private val science = WhitelistEntry("UC1", "https://youtube.com/channel/UC1", "SciShow Kids", SourceKind.CHANNEL)
    private val siblings = WhitelistEntry(
        "UC2", "https://youtube.com/channel/UC2", "Older Sibling TV", SourceKind.CHANNEL,
        profileIds = setOf(noa)
    )

    private lateinit var dir: File
    private lateinit var store: HubStore
    private lateinit var index: ChannelIndex
    private lateinit var history: HubKidHistory
    private lateinit var policy: HubPolicy
    private lateinit var lists: HubSavedLists
    private var at = clock

    /**
     * [more] adds rows to Leo's channel (UC1) for the tests that need a
     * second video like the first; [config] edits the family document after
     * it is built, for a parent's switch.
     */
    private fun setUp(
        limits: Limits = Limits(),
        blocked: Set<String> = emptySet(),
        pins: List<Pin> = emptyList(),
        colour: Long = PROFILE_COLORS.first(),
        more: List<ChannelIndex.IndexedVideo> = emptyList(),
        /** The home's own clock; the real one unless a test reads a time relative to [at]. */
        homeNow: (() -> Long)? = null,
        config: (Whitelist) -> Whitelist = { it }
    ): HubKidHome {
        dir = tmp.newFolder()
        store = HubStore(dir)
        index = ChannelIndex(File(dir, "search-index"))
        history = HubKidHistory(dir) { at }
        store.edit("test", at) {
            config(
                Whitelist(
                    sources = listOf(science, siblings),
                    blockedVideoIds = blocked,
                    homeZone = "Pacific/Auckland",
                    pins = pins,
                    profiles = listOf(
                        Profile(id = leo, name = "Leo", colorArgb = colour, limits = limits),
                        Profile(id = noa, name = "Noa")
                    )
                )
            )
        }
        index.addVideos(
            "UC1",
            listOf(
                video("mariokart01", "SciShow Kids", 600, "Mario Kart with dinosaurs"),
                video("volcanoes01", "SciShow Kids", 600, "How volcanoes work"),
                video("tinyclip001", "SciShow Kids", 20, "A very short clip")
            ) + more,
            complete = true
        )
        index.addVideos(
            "UC2",
            listOf(video("teenstuff01", "Older Sibling TV", 600, "Not for Leo")),
            complete = true
        )
        policy = HubPolicy(
            store,
            HubUsage(dir, homeZone = { runCatching { store.load().homeZone }.getOrNull() }, now = { at }),
            ScreeningStore(File(dir, "screening.json")),
            index
        ) { at }
        lists = HubSavedLists(dir)
        return if (homeNow == null) HubKidHome(policy, store, history, lists)
        else HubKidHome(policy, store, history, lists, now = homeNow)
    }

    private fun video(id: String, channel: String, seconds: Long, title: String) =
        ChannelIndex.IndexedVideo(
            id, title, channel, "https://i.ytimg.com/vi/$id/hq.jpg", seconds,
            if (channel == "SciShow Kids") "UC1" else "UC2"
        )

    // --- reading the payload ---------------------------------------------

    private fun ids(arr: JSONArray): List<String> =
        (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }

    /** Every video id on any shelf of this home, however it got there. */
    private fun everythingOn(home: JSONObject): Set<String> {
        val out = HashSet<String>()
        for (shelf in listOf("keepWatching", "suggested", "videos", "history")) {
            out += ids(home.getJSONArray(shelf))
        }
        return out
    }

    private fun watch(id: String, positionMs: Long, durationMs: Long, kid: String = leo) {
        history.save(kid, Video.watchUrl(id), positionMs, durationMs)
    }

    // --- the claim this file exists for ----------------------------------

    @Test
    fun `the browse filter is the play filter`() {
        val home = setUp(limits = Limits(minVideoMinutes = 1)).home(leo, null)
        val shown = everythingOn(home)
        // Everything the family's index holds, from both channels.
        val everyVideo = listOf("mariokart01", "volcanoes01", "tinyclip001", "teenstuff01")
        for (id in everyVideo) {
            val allowed = policy.mayPlay(leo, id).allowed
            assertEquals(
                "$id: the home ${if (id in shown) "shows" else "hides"} it and " +
                    "mayPlay ${if (allowed) "allows" else "refuses"} it. A shelf and " +
                    "the play route disagreeing is a child tapping a card and being told no.",
                allowed,
                id in shown
            )
        }
    }

    @Test
    fun `a sibling's channel is on no rail and no shelf`() {
        val home = setUp().home(leo, null)
        assertFalse("Noa's channel is a channel Leo may not see", "UC2" in ids(home.getJSONArray("channels")))
        assertFalse("nor its videos", "teenstuff01" in everythingOn(home))
        // And asking for it directly is the same 404 a missing channel gets.
        assertEquals(null, setUp().channel(leo, "UC2"))
    }

    @Test
    fun `a blocked video leaves every shelf at once`() {
        val home = setUp(blocked = setOf("volcanoes01")).home(leo, null)
        assertFalse("volcanoes01" in everythingOn(home))
        assertTrue("the rest of the channel stays", "mariokart01" in everythingOn(home))
    }

    @Test
    fun `a clip under the kid's minimum length is not offered`() {
        val home = setUp(limits = Limits(minVideoMinutes = 1)).home(leo, null)
        assertFalse("tinyclip001" in everythingOn(home))
    }

    @Test
    fun `the home tells the page how often to beat`() {
        // The page has no cadence of its own (guard 61(d)): the number the
        // watch meter's arithmetic assumes is the number a browser keeps.
        val home = setUp().home(leo, null)
        assertEquals(HubKidServer.BEAT_SECONDS * 1000L, home.getLong("beatMs"))
    }

    // --- the shelves ------------------------------------------------------

    @Test
    fun `every shelf the shared catalogue knows is named in the payload`() {
        // The page draws by id. A shelf in HOME_SHELVES that the payload never
        // mentions is a row that silently does not exist in a browser.
        val sections = setUp().home(leo, null).getJSONArray("sections")
        val named = ids(sections)
        assertEquals(
            "the payload's shelves are :core's catalogue, in :core's order",
            HOME_SHELVES, named
        )
    }

    @Test
    fun `a part-watched video is on Keep watching and a finished one is not`() {
        val home = setUp()
        watch("mariokart01", positionMs = 120_000, durationMs = 600_000)
        watch("volcanoes01", positionMs = 599_000, durationMs = 600_000)
        val payload = home.home(leo, null)
        assertEquals(listOf("mariokart01"), ids(payload.getJSONArray("keepWatching")))
        // Both are history, though: watched is watched.
        assertTrue("volcanoes01" in ids(payload.getJSONArray("history")))
    }

    @Test
    fun `a finished video leaves the feed and a part-watched one keeps its bar`() {
        val home = setUp()
        watch("volcanoes01", positionMs = 599_000, durationMs = 600_000)
        watch("mariokart01", positionMs = 120_000, durationMs = 600_000)
        val feed = home.home(leo, null).getJSONArray("videos")
        assertFalse("a finished video is not still in the feed", "volcanoes01" in ids(feed))
        val mario = (0 until feed.length()).map { feed.getJSONObject(it) }
            .first { it.getString("id") == "mariokart01" }
        assertEquals(0.2, mario.getDouble("progress"), 0.01)
    }

    @Test
    fun `the suggested row follows the parent's switch`() {
        // "More like what you watch" off is an empty row on the phone
        // (suggestionsRow); the browser's is the same, and the key stays so
        // the page never meets undefined.
        val rainbow = listOf(video("mariokart02", "SciShow Kids", 600, "Mario Kart rainbow road"))
        val on = setUp(more = rainbow, config = { it.copy(suggestSimilar = true) })
        watch("mariokart01", positionMs = 599_000, durationMs = 600_000)
        assertTrue(
            "a title like the one they watched is suggested while the switch is on",
            "mariokart02" in ids(on.home(leo, null).getJSONArray("suggested"))
        )
        val off = setUp(more = rainbow, config = { it.copy(suggestSimilar = false) })
        watch("mariokart01", positionMs = 599_000, durationMs = 600_000)
        assertEquals("off is an empty row", 0, off.home(leo, null).getJSONArray("suggested").length())
    }

    @Test
    fun `one browser's history is not another kid's`() {
        val home = setUp()
        watch("mariokart01", positionMs = 120_000, durationMs = 600_000, kid = noa)
        assertEquals(0, home.home(leo, null).getJSONArray("keepWatching").length())
    }

    @Test
    fun `the hero is the parent's pins, and only ones this kid can see`() {
        val home = setUp(
            pins = listOf(
                Pin(kidId = leo, sourceId = "UC1", rank = 10),
                // Noa's channel, pinned onto Leo's home by a config that should
                // never produce one. resolvePins joins against what this kid may
                // see, so it drops rather than becoming the biggest card on a
                // five-year-old's screen.
                Pin(kidId = leo, sourceId = "UC2", rank = 20)
            )
        ).home(leo, null)
        assertEquals(listOf("UC1"), ids(home.getJSONArray("pinned")))
    }

    @Test
    fun `one count, said once every channel has settled`() {
        val later = WhitelistEntry("UC3", "https://youtube.com/channel/UC3", "Not crawled yet", SourceKind.CHANNEL)
        val home = setUp(config = { it.copy(sources = it.sources + later) })

        val first = home.home(leo, null)
        // The rail holds what has settled; the channel nobody crawled yet is
        // "1 more loading…", and there is no number until it lands.
        assertEquals(listOf("UC1"), ids(first.getJSONArray("channels")))
        val waiting = first.getJSONObject("channelCount")
        assertEquals(1, waiting.getInt("shown"))
        assertEquals(1, waiting.getInt("waiting"))
        assertTrue(waiting.isNull("count"))
        assertEquals(KidWords.moreLoading(1), waiting.getString("more"))

        index.addVideos(
            "UC3",
            listOf(ChannelIndex.IndexedVideo("crawledlate", "Here now", "Not crawled yet", null, 600, "UC3")),
            complete = true
        )
        val settled = home.home(leo, null).getJSONObject("channelCount")
        assertEquals(2, settled.getInt("count"))
        assertTrue(settled.isNull("more"))

        // The Channels page says the same, under the manifest's title.
        val tab = home.channels(leo, null, 1L)
        assertEquals(KidSurface.surface("channels").title, tab.getString("title"))
        assertEquals(KidWords.channels(2), tab.getJSONObject("channelCount").getString("line"))
        assertEquals(setOf("UC1", "UC3"), ids(tab.getJSONArray("channels")).toSet())
    }

    @Test
    fun `a channel whose every row is ruled out leaves the list, the pins and the count`() {
        val shorts = WhitelistEntry("UC4", "https://youtube.com/channel/UC4", "Shorts only", SourceKind.CHANNEL)
        val home = setUp(
            limits = Limits(minVideoMinutes = 1),
            pins = listOf(Pin(kidId = leo, sourceId = "UC4", rank = 10)),
            config = { it.copy(sources = it.sources + shorts) }
        )
        index.addVideos(
            "UC4",
            listOf(ChannelIndex.IndexedVideo("shortonly01", "Too short", "Shorts only", null, 20, "UC4")),
            complete = true
        )
        val payload = home.home(leo, null)
        // The phone's rule: an all-ruled-out tile opens onto an empty grid.
        assertFalse("UC4" in ids(payload.getJSONArray("channels")))
        assertFalse("UC4" in ids(payload.getJSONArray("pinned")))
        assertEquals(1, payload.getJSONObject("channelCount").getInt("count"))
        assertFalse("UC4" in ids(home.channels(leo, null, 1L).getJSONArray("channels")))
    }

    @Test
    fun `a pin carries the video its play disc plays`() {
        val empty = WhitelistEntry("UC3", "https://youtube.com/channel/UC3", "Not crawled yet", SourceKind.CHANNEL)
        val home = setUp(
            pins = listOf(Pin(kidId = leo, sourceId = "UC1", rank = 10), Pin(kidId = leo, sourceId = "UC3", rank = 20)),
            more = listOf(
                video("newestdone1", "SciShow Kids", 600, "The newest, already watched").copy(publishedAt = 3_000L),
                video("olderopen01", "SciShow Kids", 600, "Older, not finished").copy(publishedAt = 2_000L)
            ),
            config = { it.copy(sources = it.sources + empty) }
        )
        watch("newestdone1", positionMs = 600_000, durationMs = 600_000)
        val pins = home.home(leo, null).getJSONArray("pinned")
        // The newest this kid has not finished - KidHome.newestToPlay, the rule
        // the phone's circle asks - as a whole card the page can play.
        val first = pins.getJSONObject(0)
        assertEquals("UC1", first.getString("id"))
        assertEquals("olderopen01", first.getJSONObject("play").getString("id"))
        // A channel with nothing indexed has nothing to play, and the page draws no disc.
        val second = pins.getJSONObject(1)
        assertEquals("UC3", second.getString("id"))
        assertTrue(second.isNull("play"))
    }

    // --- what plays next ---------------------------------------------------

    @Test
    fun `Up next's head plays next whatever the autoplay switch says`() {
        // A lineup the child built always advances, on the phone and here.
        for (autoplay in listOf(true, false)) {
            val home = setUp(config = { it.copy(autoplayNext = autoplay) })
            lists.set(leo, HubSavedLists.Which.QUEUE, home.rowFor(leo, "volcanoes01")!!, true)
            assertEquals("autoplay $autoplay", "volcanoes01", home.nextAfter(leo, "mariokart01")?.getString("id"))
        }
    }

    @Test
    fun `with autoplay on and Up next empty, the channel's next unwatched video plays`() {
        // The expected answer is the shared rule's over the rows this kid may
        // see, so the test does not lean on the index's order.
        val home = setUp(config = { it.copy(autoplayNext = true) })
        val rows = policy.catalogueFor(leo).first { it.entry.id == "UC1" }.videos.map { it.toVideo() }
        val finished = rows.first { it.videoId == "mariokart01" }.url
        val expected = KidHome.channelAfter(rows, finished, { it.url }) { true }.first().videoId
        val next = home.nextAfter(leo, "mariokart01")
        assertEquals(expected, next?.getString("id"))
        assertTrue("it is the same channel's", rows.any { it.videoId == next?.getString("id") })
    }

    @Test
    fun `a finished or blocked video is skipped, and autoplay never leaves the kid's list`() {
        // The minimum length hides the clip, so volcanoes01 is the only other
        // video on Leo's channel.
        val short = Limits(minVideoMinutes = 1)
        val watchedIt = setUp(limits = short, config = { it.copy(autoplayNext = true) })
        assertEquals("volcanoes01", watchedIt.nextAfter(leo, "mariokart01")?.getString("id"))
        watch("volcanoes01", positionMs = 599_000, durationMs = 600_000)
        assertEquals("a finished video is not next", null, watchedIt.nextAfter(leo, "mariokart01"))

        val blocked = setUp(limits = short, blocked = setOf("volcanoes01"), config = { it.copy(autoplayNext = true) })
        assertEquals("a blocked video is not next", null, blocked.nextAfter(leo, "mariokart01"))
        assertEquals("a sibling's channel is no channel of Leo's", null, blocked.nextAfter(leo, "teenstuff01"))
    }

    @Test
    fun `with autoplay off and Up next empty, nothing plays next`() {
        assertEquals(null, setUp(config = { it.copy(autoplayNext = false) }).nextAfter(leo, "mariokart01"))
    }

    @Test
    fun `a parent's playlist is not More from, so a video from it autoplays nothing`() {
        // As on the phone: a playlist holds anyone's videos, and its uploader
        // here is on no list, so there is no channel to go on with.
        val bedtime = WhitelistEntry("PL1", "https://youtube.com/playlist?list=PL1", "Bedtime songs", SourceKind.PLAYLIST)
        val home = setUp(config = { it.copy(autoplayNext = true, sources = it.sources + bedtime) })
        index.addVideos(
            "PL1",
            listOf("lullaby0001", "lullaby0002").map {
                ChannelIndex.IndexedVideo(it, "Song $it", "Lullaby Land", "https://i.ytimg.com/vi/$it/hq.jpg", 600, "PL1")
            },
            complete = true
        )
        assertEquals("the playlist's rows are Leo's to see",
            2, policy.catalogueFor(leo).single { it.entry.id == "PL1" }.videos.size)
        assertEquals(null, home.nextAfter(leo, "lullaby0001"))
    }

    @Test
    fun `the card's words are KidWords' and count every second`() {
        val say = setUp().upNextWords()
        val lines = say.getJSONArray("playingIn")
        assertEquals(KidHome.UP_NEXT_SECONDS, lines.length())
        assertEquals(KidWords.playingIn(1), lines.getString(0))
        assertEquals(KidWords.playingIn(KidHome.UP_NEXT_SECONDS), lines.getString(KidHome.UP_NEXT_SECONDS - 1))
        assertEquals(KidWords.UP_NEXT, say.getString("upNext"))
        assertEquals(KidWords.PLAY_NOW, say.getString("playNow"))
        assertEquals(KidWords.NOT_NOW, say.getString("notNow"))
    }

    // --- search ------------------------------------------------------------

    @Test
    fun `search finds what the kid asked for, and nothing off their list`() {
        val home = setUp()
        val hits = ids(home.search(leo, "mario").getJSONArray("videos"))
        assertEquals(listOf("mariokart01"), hits)
        // Their sibling's channel is not searchable either, however it is spelt.
        assertEquals(0, home.search(leo, "Not for Leo").getJSONArray("videos").length())
    }

    @Test
    fun `an empty query answers with nothing rather than everything`() {
        // A blank search box must not dump the whole catalogue as if it were a
        // result: the home screen is where everything lives.
        assertEquals(0, setUp().search(leo, "  ").getJSONArray("videos").length())
    }

    @Test
    fun `search finds exactly what the index's rule finds in this kid's rows`() {
        // The hub had its own copy of the match; now it runs ChannelIndex.search,
        // the phone's, over the rows catalogueFor let through. "o" matches a
        // row on every channel, the sibling's included, so the cut is visible.
        val home = setUp()
        for (q in listOf("mario kart", "o", "KART dinosaurs")) {
            val hits = ids(home.search(leo, q).getJSONArray("videos")).toSet()
            val rule = ChannelIndex.search(q, policy.catalogueFor(leo).flatMap { it.videos }).map { it.videoId }.toSet()
            assertEquals(q, rule, hits)
            assertFalse(q, "teenstuff01" in hits)
        }
        assertTrue(ChannelIndex.search("o", index.loadSource("UC2")).isNotEmpty())
    }

    // --- what the payload carries that nothing else would notice ----------

    @Test
    fun `my colour carries the wash at the app's strength, and the face keeps the kid's colour`() {
        val colour = PROFILE_COLORS[2]
        val home = setUp(colour = colour).home(leo, null)
        val theme = home.getJSONObject("theme")
        // The browser poured the raw colour in at full strength; it reads
        // KidWash's alphas now, the ones Theme.kidBackdrop draws.
        for ((role, argb) in io.yosemitekids.app.ui.KidWash.layers(colour.toInt())) {
            assertEquals("--yk-$role", io.yosemitekids.app.ui.Argb.css(argb), theme.getString("--yk-$role"))
        }
        assertEquals(io.yosemitekids.app.ui.Argb.css(colour.toInt()), home.getJSONObject("kid").getString("tint"))
    }

    @Test
    fun `the kid's own colours ride along, and they are the app's`() {
        val colour = PROFILE_COLORS[2]
        val theme = setUp(colour = colour).home(leo, null).getJSONObject("theme")
        val expected = io.yosemitekids.app.ui.kidTinted(io.yosemitekids.app.ui.KID_DARK, colour.toInt())
        assertEquals(
            "the ground the browser paints is the ground kidTinted computes",
            io.yosemitekids.app.ui.Argb.css(expected.background),
            theme.getString("--yk-background")
        )
        // And the signal hues are re-derived FOR that ground, not copied from
        // the neutral one: a coral that carries text on the dark grey does not
        // necessarily carry it on a pink.
        assertNotNull(theme.getString("--yk-action"))
        assertTrue(
            "the action colour is legible on the kid's own ground",
            io.yosemitekids.app.ui.Argb.ratio(
                io.yosemitekids.app.ui.kidTokenRoles(expected.background).toMap().getValue("action"),
                expected.background
            ) >= 4.5
        )
    }

    @Test
    fun `the countdown is null without a budget and the policy's numbers with one`() {
        assertEquals(JSONObject.NULL, setUp().home(leo, null).get("time"))

        // A day's budget is sessions times their length, as everywhere else.
        // 2026-09-07 is a Monday, so the weekday count is the one that applies.
        val home = setUp(limits = Limits(sessionMinutes = 30, weekdaySessions = 2, weekendSessions = 2))
        val time = home.home(leo, null).getJSONObject("time")
        assertEquals(60, time.getInt("budgetMinutes"))
        assertEquals(60, time.getInt("leftMinutes"))
        // The same numbers the play route would refuse on — not a second count.
        val verdict = policy.timeFor(leo, null)
        assertEquals(verdict.budgetMinutes, time.getInt("budgetMinutes"))
        assertEquals(verdict.spentMinutes ?: 0, time.getInt("spentMinutes"))
    }

    @Test
    fun `a channel wears a video it may actually show`() {
        // The tile art is the newest video that survived every filter. A
        // blocked video becoming the picture on a channel's card would be the
        // one thing a parent removed, drawn as the biggest thing on the row.
        val home = setUp(blocked = setOf("mariokart01")).home(leo, null)
        val channel = (0 until home.getJSONArray("channels").length())
            .map { home.getJSONArray("channels").getJSONObject(it) }
            .first { it.getString("id") == "UC1" }
        assertFalse(
            "the blocked video is still the channel's poster",
            channel.getString("thumb").contains("mariokart01")
        )
    }

    // --- what the page is told about time ---------------------------------

    private val bedtime = TimeWindow(id = "b", label = "Bedtime", startMin = 21 * 60, endMin = 7 * 60)

    @Test
    fun `home carries the kid's windows, spelled for the browser's clock`() {
        val home = setUp(limits = Limits(windows = listOf(bedtime)))
        val twelve = home.home(leo, null, h24 = false).getJSONArray("windows").getJSONObject(0)
        assertEquals("Bedtime", twelve.getString("label"))
        assertEquals("a window crossing midnight names both ends", "9:00pm–7:00am", twelve.getString("span"))
        val twentyFour = home.home(leo, null, h24 = true).getJSONArray("windows").getJSONObject(0)
        assertEquals("21:00–7:00", twentyFour.getString("span"))
        // The schedule card's heading is KidSurface's, so the page names it as the phone does.
        assertEquals(KidSurface.surface("time-block").title, home.home(leo, null).getString("windowsTitle"))
    }

    @Test
    fun `home carries the block a play would meet, in the hub's words`() {
        // 21:00 in Auckland: inside bedtime, which lifts at seven.
        val block = setUp(limits = Limits(windows = listOf(bedtime))).home(leo, null).getJSONObject("block")
        assertEquals("window", block.getString("reason"))
        assertEquals(KidWords.refusal("window", "Bedtime", "7:00am"), block.getString("say"))
        assertEquals(JSONObject.NULL, setUp().home(leo, null).get("block"))
    }

    @Test
    fun `a block is the page's KidState, with its icon and when it lifts`() {
        // 21:00 in Auckland, inside a bedtime that lifts at seven: ten hours.
        val block = setUp(limits = Limits(windows = listOf(bedtime)), homeNow = { at }).home(leo, null).getJSONObject("block")
        val state = KidState.of("window", "Bedtime", "7:00am")
        assertEquals(state.say, block.getString("say"))
        assertEquals("moon", block.getString("icon"))
        assertEquals("the page wakes itself when bedtime lifts", 10 * 3600L, block.getLong("untilSeconds"))
        assertTrue(block.getString("icon") in IconSet.names)
        // A pause has no end the page could wake at, and wears the lock.
        val paused = setUp(limits = Limits(pausedUntilMillis = io.yosemitekids.app.data.PAUSE_UNTIL_RESUMED))
            .home(leo, null).getJSONObject("block")
        assertEquals("lock", paused.getString("icon"))
        assertEquals(KidWords.refusal("paused-open"), paused.getString("say"))
        assertEquals(JSONObject.NULL, paused.get("untilSeconds"))
    }

    @Test
    fun `the stop is whichever rule ends watching first, and the day stays the day`() {
        val soon = TimeWindow(id = "b", label = "Bedtime", startMin = 21 * 60 + 10, endMin = 7 * 60)
        val home = setUp(limits = Limits(weekdayMinutes = 60, weekendMinutes = 60, windows = listOf(soon)))
            .home(leo, null)
        val stop = home.getJSONObject("stop")
        assertEquals("bedtime is ten minutes away, the budget an hour", 600L, stop.getLong("seconds"))
        assertEquals(
            KidWords.timeLeft(600, io.yosemitekids.app.data.LimitKind.WINDOW, "Bedtime").sentence,
            stop.getString("say")
        )
        assertEquals("10 min till bedtime", stop.getString("say"))
        assertEquals("window", stop.getString("kind"))
        assertEquals("the day's countdown is still the day's", 60, home.getJSONObject("time").getInt("leftMinutes"))
    }

    @Test
    fun `the pill names the clock that binds, in the phone's pieces`() {
        // A sitting shorter than the day: the pill counts the sitting, and says so.
        val sitting = setUp(limits = Limits(sessionMinutes = 15, breakMinutes = 5, weekdayMinutes = 60, weekendMinutes = 60))
            .home(leo, null)
        val pill = sitting.getJSONObject("pill")
        assertEquals("15 min this sitting", pill.getString("say"))
        assertEquals("15 min", pill.getString("amount"))
        assertEquals("this sitting", pill.getString("clock"))
        assertEquals("15 minutes left this sitting", pill.getString("spoken"))
        assertFalse(pill.getBoolean("low"))
        assertEquals("sitting", sitting.getJSONObject("stop").getString("kind"))

        // Only a budget: the day.
        val day = setUp(limits = Limits(weekdayMinutes = 60, weekendMinutes = 60)).home(leo, null)
        assertEquals("60 min today", day.getJSONObject("pill").getString("say"))
        assertEquals("budget", day.getJSONObject("stop").getString("kind"))

        // No rule, no pill; a refusal, no pill either - the banner says it in words.
        assertEquals(JSONObject.NULL, setUp().home(leo, null).get("pill"))
        val inBed = setUp(limits = Limits(weekdayMinutes = 60, weekendMinutes = 60, windows = listOf(bedtime)))
        assertEquals(JSONObject.NULL, inBed.home(leo, null).get("pill"))
    }

    @Test
    fun `a break refusal carries its time in the household's spelling`() {
        val home = setUp()
        val onBreak = HubPolicy.Decision(false, HubPolicy.BREAK, "", reopensAtMinute = 19 * 60 + 10)
        assertEquals(KidWords.breakUntil("19:10"), home.say(onBreak, h24 = true))
        assertEquals(KidWords.breakUntil("7:10pm"), home.say(onBreak, h24 = false))
    }

    @Test
    fun `every channel carries its initial, and the Channels tab leads with Surprise`() {
        // A channel the crawl has no picture for wears its letter on every
        // face, and the letter is :core's, never the page's own guess.
        val home = setUp(pins = listOf(Pin(kidId = leo, sourceId = "UC1", rank = 10)))
        val payload = home.home(leo, null)
        val tab = home.channels(leo, null, 1L)
        val objects = listOf(payload.getJSONArray("pinned"), payload.getJSONArray("channels"), tab.getJSONArray("channels"))
            .flatMap { arr -> (0 until arr.length()).map { arr.getJSONObject(it) } }
        assertTrue("the pin, the rail and the tab all carry channels", objects.size >= 3)
        for (c in objects) {
            assertEquals(c.toString(), channelInitial(c.getString("name")), c.getString("initial"))
        }
        assertEquals("S", tab.getJSONArray("channels").getJSONObject(0).getString("initial"))
        // The card the browser reaches Surprise from: the surface's own title,
        // the shared line, and an icon the set has.
        val surprise = tab.getJSONObject("surprise")
        assertEquals(KidSurface.surface("surprise").title, surprise.getString("title"))
        assertEquals(KidWords.SURPRISE_LINE, surprise.getString("line"))
        assertTrue(surprise.getString("icon") in IconSet.names)
    }

    @Test
    fun `the home carries the kid's corner looks in the phone's order and words`() {
        val looks = setUp().home(leo, null).getJSONObject("looks")
        assertEquals(KidWords.THEME_HEADING, looks.getString("heading"))
        val options = looks.getJSONArray("options")
        val got = (0 until options.length()).map { options.getJSONObject(it).let { o -> o.getString("id") to o.getString("label") } }
        assertEquals(listOf("dark" to "Dark", "light" to "Light", "color" to "My color"), got)
        assertEquals(KidWords.THEMES, got)
    }

    @Test
    fun `a saved row is drawn from the index, not from the device that saved it`() {
        // Devices write these lists now (/watchstate), so the title stored is a
        // device's text. The shelf a child reads must still be the family's own.
        val home = setUp()
        lists.merge(
            leo, HubSavedLists.Which.FAVORITES,
            io.yosemitekids.app.data.WatchStateWire.SavedList(
                listOf(
                    io.yosemitekids.app.data.SavedListStore.Entry(
                        Video(Video.watchUrl("mariokart01"), "X", "Somebody", null, 600), at
                    )
                ),
                emptyMap()
            )
        )
        val shelves = home.you(leo, null).getJSONArray("shelves")
        val favorites = (0 until shelves.length()).map { shelves.getJSONObject(it) }.first { it.getString("id") == "favorites" }
        val row = favorites.getJSONArray("videos").getJSONObject(0)
        assertEquals("mariokart01", row.getString("id"))
        assertEquals("Mario Kart with dinosaurs", row.getString("title"))
    }
}
