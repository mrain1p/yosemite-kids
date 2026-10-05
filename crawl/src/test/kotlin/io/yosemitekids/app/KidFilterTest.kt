package io.yosemitekids.app

import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.KidFilter
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.ScreeningRules
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The one row rule every shelf, both player rows and the hub run.
 *
 * Each case is a rule that used to be spelled at a call site — and the one
 * named for the autoplay defect pins the half the player's rows left out.
 */
class KidFilterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val on = AiConfig(enabled = true, model = "m", rulesVersion = 1)

    private fun video(id: String, seconds: Long, channel: String = "Chan") = Video(
        url = "https://www.youtube.com/watch?v=$id",
        title = "A video",
        channelName = channel,
        thumbnailUrl = null,
        durationSeconds = seconds
    )

    private var counter = 0

    private fun store(vararg entries: Pair<String, ScreeningStore.Entry>): ScreeningStore {
        val s = ScreeningStore(File(tmp.root, "screening-${counter++}.json"))
        if (entries.isNotEmpty()) s.putAll(entries.toMap())
        return s
    }

    private fun entry(verdict: AiScreener.Verdict, noteHash: Int = 0) = ScreeningStore.Entry(
        verdict = verdict, reason = "r", title = "t", channel = "Chan",
        thumb = null, rulesVersion = 1, at = 1L, noteHash = noteHash
    )

    private val id = "aaaaaaaaaa1"

    private fun family(blocked: Set<String> = emptySet(), allowed: Set<String> = emptySet(), ai: AiConfig = on) =
        Whitelist(emptyList(), blocked, ai = ai, aiAllowedVideoIds = allowed)

    // --- the parent's tally ----------------------------------------------

    @Test
    fun `a tally tells waiting from held from blocked`() {
        val ids = (1..6).map { "vvvvvvvvvv$it" }
        val s = store(
            ids[0] to entry(AiScreener.Verdict.ALLOW),
            // ids[1] has no verdict at all
            ids[2] to entry(AiScreener.Verdict.ALLOW).copy(rulesVersion = 0),
            ids[3] to entry(AiScreener.Verdict.BLOCK),
            ids[4] to entry(AiScreener.Verdict.REVIEW),
            ids[5] to entry(AiScreener.Verdict.ALLOW)
        )
        val t = KidFilter.forParent(family(blocked = setOf(ids[5])), s).tally(ids.map { video(it, 300) })
        // Waiting: none yet, and one judged under rules since replaced. Held:
        // what the screener judged and kept back. Blocked: the parent's own,
        // whatever the screener said.
        assertEquals(KidFilter.Tally(shown = 1, waiting = 2, held = 2, blocked = 1), t)
    }

    @Test
    fun `the parent's view is the strictest kid's`() {
        val leo = Profile(id = "leo00001", name = "Leo")
        val s = store(id to entry(AiScreener.Verdict.BLOCK).copy(perProfile = mapOf(leo.id to AiScreener.Verdict.ALLOW)))
        val config = family().copy(profiles = listOf(leo))
        val v = video(id, 300)
        assertEquals("held for someone is held", KidFilter.Tally(0, 0, 1, 0), KidFilter.forParent(config, s).tally(listOf(v)))
        assertTrue("and Leo still sees it", KidFilter.of(config, leo.id, config.limitsFor(leo.id), s).passes(v))
    }

    @Test
    fun `a family allow-override is shown, not held`() {
        val t = KidFilter.forParent(family(allowed = setOf(id)), store(id to entry(AiScreener.Verdict.REVIEW)))
            .tally(listOf(video(id, 300)))
        assertEquals(1, t.shown)
        assertEquals(0, t.held)
    }

    @Test
    fun `with screening off nothing waits and nothing is held`() {
        val ids = listOf("wwwwwwwwww1", "wwwwwwwwww2", "wwwwwwwwww3")
        val t = KidFilter.forParent(family(blocked = setOf(ids[2]), ai = AiConfig(enabled = false)), store())
            .tally(ids.map { video(it, 300) })
        assertEquals(KidFilter.Tally(shown = 2, waiting = 0, held = 0, blocked = 1), t)
    }

    @Test
    fun `a blocked video is refused before anything else`() {
        val f = KidFilter(setOf(id), 600, store(id to entry(AiScreener.Verdict.ALLOW)), ScreeningRules(on))
        assertEquals(KidFilter.Refusal.BLOCKED, f.refusal(video(id, 30)))
    }

    @Test
    fun `a short video is refused and an unknown length passes`() {
        val f = KidFilter(emptySet(), 300, store(), ScreeningRules())
        assertEquals(KidFilter.Refusal.TOO_SHORT, f.refusal(video(id, 120)))
        assertNull(f.refusal(video(id, 0)))
        assertNull(f.refusal(video(id, 300)))
        assertTrue(f.ruledOut(video(id, 120)))
        assertFalse(f.ruledOut(video(id, 0)))
        assertFalse(f.ruledOut(video(id, 300)))
    }

    @Test
    fun `no verdict means hidden when screening is on`() {
        val f = KidFilter(emptySet(), 0, store(), ScreeningRules(on))
        val v = video(id, 300)
        assertEquals(KidFilter.Refusal.NOT_SCREENED, f.refusal(v))
        assertTrue(f.held(v))
        assertFalse("screening can still clear it, so no parent rule refused it", f.ruledOut(v))
        assertFalse(f.passes(v))
    }

    @Test
    fun `a title-BLOCKED row is refused, whatever a deep check would do`() {
        // The autoplay defect, pinned at the predicate: the player's rows
        // tested blocks alone, so this row was queued, and a deep check that
        // could not finish played it.
        val f = KidFilter(emptySet(), 0, store(id to entry(AiScreener.Verdict.BLOCK)), ScreeningRules(on))
        assertEquals(KidFilter.Refusal.NOT_SCREENED, f.refusal(video(id, 300)))
    }

    @Test
    fun `screening off passes everything a parent did not rule out`() {
        val f = KidFilter(emptySet(), 0, store(), ScreeningRules(AiConfig()))
        assertTrue(f.passes(video(id, 300)))
    }

    @Test
    fun `no store consults no screening`() {
        val f = KidFilter(emptySet(), 0, null, ScreeningRules(on))
        assertTrue(f.passes(video(id, 300)))
    }

    @Test
    fun `of folds family and per-kid blocks the way isBlockedFor does`() {
        val w = Whitelist(
            sources = emptyList(),
            blockedVideoIds = setOf("aaaaaaaaaaa"),
            blockedFor = mapOf("bbbbbbbbbbb" to setOf("emma"))
        )
        for (kid in listOf(null, "emma", "leo")) {
            val f = KidFilter.of(w, kid, Limits(), null)
            for (v in listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc")) {
                assertEquals("$v for $kid", w.isBlockedFor(v, kid), f.blocks(v))
            }
        }
        assertFalse(KidFilter.of(w, null, Limits(), null).blocks(null))
    }

    @Test
    fun `of reads only the minimum from the limits it is handed`() {
        val f = KidFilter.of(Whitelist(emptyList(), emptySet()), null, Limits(minVideoMinutes = 5), null)
        assertEquals(KidFilter.Refusal.TOO_SHORT, f.refusal(video(id, 299)))
        assertTrue(f.passes(video(id, 300)))
    }

    @Test
    fun `a parent's allow override clears an unscreened video`() {
        val w = Whitelist(emptyList(), emptySet(), ai = on, aiAllowedVideoIds = setOf(id))
        assertTrue(KidFilter.of(w, null, Limits(), store()).passes(video(id, 300)))
        assertFalse(KidFilter.of(w, null, Limits(), store()).passes(video("ddddddddddd", 300)))
    }

    @Test
    fun `an index row meets the block by its own id, parsed or not`() {
        // The hub tests a row's raw id; a Video re-parses one from its watch
        // URL, and an id that does not parse there must not slip the block.
        val odd = ChannelIndex.IndexedVideo("short1", "A video", "Chan", null, 300, "UC1")
        val f = KidFilter(setOf("short1", id), 0, null, ScreeningRules())
        assertEquals(KidFilter.Refusal.BLOCKED, f.refusal(odd))
        assertFalse(f.passes(ChannelIndex.IndexedVideo(id, "A video", "Chan", null, 300, "UC1")))
        assertTrue(f.passes(ChannelIndex.IndexedVideo("ccccccccccc", "A video", "Chan", null, 300, "UC1")))
    }

    @Test
    fun `a channel note keys the verdict lookup`() {
        val s = store(id to entry(AiScreener.Verdict.ALLOW, noteHash = AiScreener.noteHash("no slime")))
        val f = KidFilter(emptySet(), 0, s, ScreeningRules(on))
        assertTrue(f.withNotes(mapOf("Chan" to "no slime")).passes(video(id, 300)))
        assertEquals(KidFilter.Refusal.NOT_SCREENED, f.refusal(video(id, 300)))
    }

    @Test
    fun `awaits means hidden for want of a verdict only`() {
        // What the catalogue queue asks: a row a screening call could still
        // clear. Held for review is not waiting, and neither is a row a
        // parent ruled out or allowed by hand.
        val w = Whitelist(
            emptyList(), setOf("bbbbbbbbbbb"), ai = on, aiAllowedVideoIds = setOf("ccccccccccc")
        )
        val s = store("ddddddddddd" to entry(AiScreener.Verdict.REVIEW))
        val f = KidFilter.of(w, null, Limits(), s)
        assertTrue("no verdict at all", f.awaits(video(id, 300)))
        assertFalse("held for review, already judged", f.awaits(video("ddddddddddd", 300)))
        assertFalse("blocked by a parent", f.awaits(video("bbbbbbbbbbb", 300)))
        assertFalse("allowed by a parent", f.awaits(video("ccccccccccc", 300)))
        assertFalse("no store, no screening", KidFilter.of(w, null, Limits(), null).awaits(video(id, 300)))
        assertFalse(
            "too short to be shown, whatever a verdict said",
            KidFilter.of(w, null, Limits(minVideoMinutes = 5), s).awaits(video(id, 60))
        )
    }

    @Test
    fun `family notes follow the phone's rule`() {
        // A CHANNEL entry's note covers the uploader names its own rows carry;
        // a playlist's covers nothing; a shared uploader name goes to the first
        // noted channel in the parent's order.
        fun entry(id: String, kind: SourceKind, note: String?) =
            WhitelistEntry(id, "https://www.youtube.com/channel/$id", id, kind, aiNote = note)
        fun row(vid: String, uploader: String, source: String) =
            ChannelIndex.IndexedVideo(vid, "A video", uploader, null, 300, source)
        val rows = mapOf(
            "UC1" to listOf(row("aaaaaaaaaa1", "Chan", "UC1")),
            "PL1" to listOf(row("aaaaaaaaaa2", "Stranger", "PL1"), row("aaaaaaaaaa1", "Chan", "PL1")),
            "UC2" to listOf(row("aaaaaaaaaa3", "Chan", "UC2")),
            "UC3" to listOf(row("aaaaaaaaaa4", "Quiet", "UC3"))
        )
        val w = Whitelist(
            listOf(
                entry("UC1", SourceKind.CHANNEL, "  no slime  "),
                entry("PL1", SourceKind.PLAYLIST, "no toys"),
                entry("UC2", SourceKind.CHANNEL, "no pranks"),
                entry("UC3", SourceKind.CHANNEL, "   ")
            ),
            emptySet()
        )
        assertEquals(mapOf("Chan" to "no slime"), KidFilter.familyNotes(w) { rows[it].orEmpty() })
    }
}
