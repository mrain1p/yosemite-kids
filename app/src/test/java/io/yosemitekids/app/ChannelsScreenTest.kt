package io.yosemitekids.app

import androidx.compose.ui.unit.dp
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.VideoCache
import io.yosemitekids.app.ui.CHANNEL_ACTION_SLOTS
import io.yosemitekids.app.ui.ChannelAction
import io.yosemitekids.app.ui.ChannelPreview
import io.yosemitekids.app.ui.FormFactor
import io.yosemitekids.app.ui.TV_CHANNEL_COLUMNS
import io.yosemitekids.app.ui.TV_PAGE_GUTTER
import io.yosemitekids.app.ui.TV_SAFE_H
import io.yosemitekids.app.ui.TV_SAFE_V
import io.yosemitekids.app.ui.VideoItem
import io.yosemitekids.app.ui.channelActions
import io.yosemitekids.app.ui.channelMetrics
import io.yosemitekids.app.ui.channelPageMeta
import io.yosemitekids.app.ui.favoriteOf
import io.yosemitekids.app.ui.newCountLabel
import io.yosemitekids.app.ui.newSinceSeen

import io.yosemitekids.app.ui.tvUnits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Channels tab and the channel page as values.
 *
 * Everything here is a rule the two screens were given and nothing was
 * watching: a ten-foot gutter that a television will crop if it shrinks, a
 * conversion from the handoff's review pixels that is easy to apply to some
 * numbers and forget on others, and three little strings that decide what a
 * five-year-old presses.
 */
class ChannelsScreenTest {

    private fun video(id: String, published: Long? = null) = Video(
        url = "https://youtu.be/$id",
        title = "Video $id",
        channelName = "A channel",
        thumbnailUrl = null,
        durationSeconds = 300,
        publishedAt = published
    )

    private fun item(id: String, published: Long? = null) = VideoItem(video(id, published), null)

    // --- the ten-foot geometry ---------------------------------------------

    @Test
    fun `the safe band is five per cent of the panel each way`() {
        // Televisions overscan, and a family whose set crops the first column
        // has no way to tell anyone. The band is decided once, in FormFactor.kt.
        assertEquals(48f, TV_SAFE_H.value)
        assertEquals(960f * 0.05f, TV_SAFE_H.value, 0.001f)
        assertEquals(27f, TV_SAFE_V.value)
        assertEquals(540f * 0.05f, TV_SAFE_V.value, 0.001f)
    }

    @Test
    fun `the band is the handoff's own 64-unit figure, not its 44`() {
        // 44 review pixels was the handoff's 720p number, 3.4 per cent of 960.
        assertEquals(tvUnits(64f), TV_SAFE_H)
        assertTrue(tvUnits(44f).value < TV_SAFE_H.value)
    }

    @Test
    fun `the page's free edge is the safe band`() {
        assertTrue(
            "TV_PAGE_GUTTER ($TV_PAGE_GUTTER) is inside the safe band ($TV_SAFE_H)",
            TV_PAGE_GUTTER.value >= TV_SAFE_H.value
        )
    }

    @Test
    fun `a design unit is three quarters of a dp on the ten-foot layout`() {
        // The handoff's TV frames are drawn 1280 wide and a 1080p Android
        // television is 960 dp wide. Its "×1.5 at 1080p" column is 720p review
        // pixels and misleads — this is the conversion that column is not.
        assertEquals(160.5.dp, tvUnits(214f))
        assertEquals(118.5.dp, tvUnits(158f))
        assertEquals(81.dp, tvUnits(108f))
    }

    @Test
    fun `every television measurement goes through that conversion`() {
        val tv = channelMetrics(FormFactor.Tv)
        assertEquals(tvUnits(158f), tv.art)
        assertEquals(tvUnits(214f), tv.pinnedWidth)
        assertEquals(tvUnits(120f), tv.pinnedHeight)
        assertEquals(tvUnits(108f), tv.pageArt)
        assertEquals(tvUnits(104f), tv.actionCard)
    }

    @Test
    fun `the phone keeps the design's own pixels, and its two targets stay apart`() {
        val phone = channelMetrics(FormFactor.Phone)
        assertEquals(68.dp, phone.art)
        assertEquals(108.dp, phone.pinnedWidth)
        assertEquals(72.dp, phone.pinnedHeight)
        assertEquals(76.dp, phone.pageArt)
        assertEquals(88.dp, phone.actionCard)
        // The round button and the region beside it go to different screens.
        // Any closer and a thumb aimed at one lands on the other.
        assertTrue(phone.rowPlay.value >= 44f)
        assertEquals(20.dp, phone.rowTargetGap)
    }

    @Test
    fun `the ten-foot grid is four across`() {
        assertEquals(4, TV_CHANNEL_COLUMNS)
    }

    // --- what a channel row says -------------------------------------------

    // Which video a row's ▶ plays is KidHome.newestToPlay in :crawl now, the
    // browser's rule too; NewestToPlayTest holds the date rules this file did.

    @Test
    fun `a row with nothing to play carries no video`() {
        assertNull(ChannelPreview(newCount = 0, latest = null).latest)
    }

    @Test
    fun `a channel with nothing new says nothing`() {
        // Never "0 NEW": the flag is there to be noticed, and a row that
        // always carries one stops being a signal.
        assertEquals("", newCountLabel(0))
        assertEquals("", newCountLabel(-1))
        assertEquals("1 NEW", newCountLabel(1))
        assertEquals("12 NEW", newCountLabel(12))
    }

    // --- how many are new --------------------------------------------------

    @Test
    fun `the new count is the rows above the last-seen video`() {
        val cached = listOf(video("d"), video("c"), video("b"), video("a"), video("z"))
        assertEquals(3, newSinceSeen(cached, "https://youtu.be/a", null))
        assertEquals(0, newSinceSeen(cached, "https://youtu.be/d", null))
    }

    @Test
    fun `a channel never opened says no number`() {
        assertEquals(0, newSinceSeen(listOf(video("a"), video("b")), null, null))
    }

    @Test
    fun `a pulled last-seen video is placed by its date`() {
        val t = 1_000_000L
        val cached = listOf(
            video("n3", t + 3), video("n2", t + 2), video("n1", t + 1),
            video("o1", t - 1), video("o2", t - 2)
        )
        assertEquals(3, newSinceSeen(cached, "https://youtu.be/pulled", t))
    }

    @Test
    fun `with neither the video nor its date there is no number`() {
        // The NEW badge still says yes or no; a guessed number would not.
        assertEquals(0, newSinceSeen(listOf(video("a"), video("b")), "https://youtu.be/gone", null))
    }

    @Test
    fun `uploads past a whole page still count`() {
        // A channel that uploaded more than a page since the kid looked: the
        // seen video is below page 1, and under the old truncating warm it was
        // simply gone, so the count read 0. Merged, it is still there.
        val seen = video("seen")
        val existing = listOf(seen) + (1..20).map { video("old$it") }
        val page = (1..30).map { video("new$it") }
        val merged = VideoCache.mergePage1(page, existing)
        assertEquals(30, newSinceSeen(merged, seen.url, null))
    }

    // --- the channel page's mono line --------------------------------------

    @Test
    fun `the channel page counts what it has and skips what it hasn't`() {
        assertEquals("30+ videos · 29 playlists", channelPageMeta(30, 29, more = true))
        assertEquals("30 videos", channelPageMeta(30, 0, more = false))
        assertEquals("29 playlists", channelPageMeta(0, 29, more = false))
        // A cache that hasn't landed says nothing rather than "0 videos" —
        // and never opens on a dangling separator.
        assertEquals("", channelPageMeta(0, 0, more = false))
        assertEquals("1 video · 1 playlist", channelPageMeta(1, 1, more = false))
    }

    // --- the Favorite action card ------------------------------------------

    @Test
    fun `the favorite card plays the first hearted video the page is showing`() {
        val items = listOf(item("a"), item("b"), item("c"))
        val chosen = favoriteOf(items, setOf("https://youtu.be/b", "https://youtu.be/c"))
        assertEquals("https://youtu.be/b", chosen?.video?.url)
    }

    @Test
    fun `no favorite here means no card at all`() {
        // The card collapses rather than sitting there inert: a five-year-old
        // will press it, and a control that does nothing is worse than one
        // that is not there.
        assertNull(favoriteOf(listOf(item("a")), setOf("https://youtu.be/zzz")))
        assertNull(favoriteOf(emptyList(), setOf("https://youtu.be/a")))
    }

    // --- the action cards --------------------------------------------------

    @Test
    fun `the opening focus is the first card the page draws`() {
        assertEquals(
            listOf(ChannelAction.NEWEST, ChannelAction.FAVORITE, ChannelAction.SURPRISE),
            channelActions(hasNewest = true, hasFavorite = true)
        )
        assertEquals(ChannelAction.NEWEST, channelActions(true, true).first())
    }

    @Test
    fun `with no favourite the two cards sit together and Newest leads`() {
        // The hole between Newest and Surprise read as broken (ux-10).
        assertEquals(
            listOf(ChannelAction.NEWEST, ChannelAction.SURPRISE),
            channelActions(hasNewest = true, hasFavorite = false)
        )
    }

    @Test
    fun `a channel with nothing cached still opens on a card that works`() {
        assertEquals(listOf(ChannelAction.SURPRISE), channelActions(false, false))
    }

    @Test
    fun `the row never holds more cards than slots`() {
        for (a in listOf(true, false)) for (b in listOf(true, false)) {
            val cards = channelActions(a, b)
            assertTrue(cards.size <= CHANNEL_ACTION_SLOTS)
            assertEquals(ChannelAction.SURPRISE, cards.last())
        }
    }
}
