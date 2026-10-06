package io.yosemitekids.app

import io.yosemitekids.app.data.AiConfig
import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.CatalogueQueue
import io.yosemitekids.app.data.CatalogueSpend
import io.yosemitekids.app.data.CatalogueWords
import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.KidRefs
import io.yosemitekids.app.data.Limits
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.SourceKind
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
 * The hub's catalogue as the rows still waiting for a verdict - the list a
 * parent's phone is handed and pays to screen.
 *
 * What these pin is money as much as safety: a row queued that no kid can be
 * shown is paid for and seen by nobody, and a row that comes back after its
 * answer is a loop on the family's API balance.
 */
class CatalogueQueueTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val on = AiConfig(enabled = true, model = "m", rulesVersion = 7)
    private val leo = "aaaa1111"
    private val noa = "bbbb2222"

    private var counter = 0
    private fun store(vararg entries: Pair<String, ScreeningStore.Entry>): ScreeningStore {
        val s = ScreeningStore(File(tmp.root, "screening-${counter++}.json"))
        if (entries.isNotEmpty()) s.putAll(entries.toMap())
        return s
    }

    private fun entry(
        verdict: AiScreener.Verdict,
        note: String? = null,
        rv: Int = 7
    ) = ScreeningStore.Entry(
        verdict = verdict, reason = "r", title = "t", channel = "Chan",
        thumb = null, rulesVersion = rv, at = 1L, noteHash = AiScreener.noteHash(note)
    )

    private fun source(id: String, kind: SourceKind = SourceKind.CHANNEL, kids: Set<String> = emptySet(), note: String? = null) =
        WhitelistEntry(id, "https://www.youtube.com/channel/$id", id, kind, profileIds = kids, aiNote = note)

    private fun row(vid: String, uploader: String, source: String, seconds: Long = 300) =
        ChannelIndex.IndexedVideo(vid, "Title $vid", uploader, "https://i.ytimg.com/vi/$vid/hq.jpg", seconds, source)

    private fun ids(rows: List<CatalogueQueue.Row>) = rows.map { it.video.videoId }

    @Test
    fun `only rows some kid could see are queued`() {
        val leoOnly = source("UC1", kids = setOf(leo))
        val reserved = source("UC2", kids = setOf(KidRefs.PROFILE_NONE))
        val rows = mapOf(
            "UC1" to listOf(
                row("leo00000001", "Chan", "UC1"),
                row("blocked0001", "Chan", "UC1"),
                row("short000001", "Chan", "UC1", seconds = 60),
                row("allowed0001", "Chan", "UC1"),
                row("leo00000002", "Chan", "UC1")
            ),
            "UC2" to listOf(row("gone0000001", "Gone", "UC2"))
        )
        val w = Whitelist(
            sources = listOf(leoOnly, reserved),
            blockedVideoIds = setOf("blocked0001"),
            ai = on,
            allowedFor = mapOf("allowed0001" to setOf(leo)),
            profiles = listOf(
                Profile(id = leo, name = "Leo", limits = Limits(minVideoMinutes = 2)),
                Profile(id = noa, name = "Noa")
            )
        )
        val waiting = CatalogueQueue.waiting(w, { rows[it].orEmpty() }, store(), emptyMap())
        assertEquals(listOf("leo00000001", "leo00000002"), ids(waiting))
    }

    @Test
    fun `each channel's newest come first and channels take turns`() {
        val rows = mapOf(
            "A" to listOf(row("aaaaaaaaaa1", "A", "A"), row("aaaaaaaaaa2", "A", "A"), row("aaaaaaaaaa3", "A", "A")),
            "B" to listOf(row("bbbbbbbbbb1", "B", "B"))
        )
        val w = Whitelist(listOf(source("A"), source("B")), emptySet(), ai = on)
        assertEquals(
            listOf("aaaaaaaaaa1", "bbbbbbbbbb1", "aaaaaaaaaa2", "aaaaaaaaaa3"),
            ids(CatalogueQueue.waiting(w, { rows[it].orEmpty() }, store(), emptyMap()))
        )
    }

    @Test
    fun `a current verdict takes a row out and a note edit puts it back`() {
        val rows = mapOf("UC1" to listOf(row("vvvvvvvvvv1", "Chan", "UC1")))
        val w = Whitelist(listOf(source("UC1")), emptySet(), ai = on)
        val allowed = store("vvvvvvvvvv1" to entry(AiScreener.Verdict.ALLOW, note = "no slime"))
        assertTrue(CatalogueQueue.waiting(w, { rows[it].orEmpty() }, allowed, mapOf("Chan" to "no slime")).isEmpty())
        val edited = CatalogueQueue.waiting(w, { rows[it].orEmpty() }, allowed, mapOf("Chan" to "no slime or toys"))
        assertEquals(listOf("vvvvvvvvvv1"), ids(edited))
        assertEquals("no slime or toys", edited.single().note)
        // A BLOCK is never re-litigated by a note.
        val blocked = store("vvvvvvvvvv1" to entry(AiScreener.Verdict.BLOCK, note = "no slime"))
        assertTrue(CatalogueQueue.waiting(w, { rows[it].orEmpty() }, blocked, mapOf("Chan" to "no slime or toys")).isEmpty())
        // And a verdict under last week's rules is no verdict.
        val old = store("vvvvvvvvvv1" to entry(AiScreener.Verdict.ALLOW, rv = 6))
        assertEquals(listOf("vvvvvvvvvv1"), ids(CatalogueQueue.waiting(w, { rows[it].orEmpty() }, old, emptyMap())))
    }

    @Test
    fun `a video in two sources is queued once under its uploader's note`() {
        // The loop this design exists to close: on a playlist and on a noted
        // channel, a video used to have two "current" notes at once, so one
        // verdict could satisfy only one of them and the other queued it again.
        val channel = source("UC1", note = "no slime")
        val playlist = source("PL1", kind = SourceKind.PLAYLIST)
        val v = row("vvvvvvvvvv1", "Chan", "UC1")
        val rows = mapOf("UC1" to listOf(v), "PL1" to listOf(v.copy(sourceId = "PL1")))
        val w = Whitelist(listOf(channel, playlist), emptySet(), ai = on)
        val notes = io.yosemitekids.app.data.KidFilter.familyNotes(w) { rows[it].orEmpty() }
        val waiting = CatalogueQueue.waiting(w, { rows[it].orEmpty() }, store(), notes)
        assertEquals(listOf("vvvvvvvvvv1"), ids(waiting))
        assertEquals("no slime", waiting.single().note)
        val answered = store("vvvvvvvvvv1" to entry(AiScreener.Verdict.ALLOW, note = "no slime"))
        assertTrue(
            "answered under the uploader's note, it is current on both shelves",
            CatalogueQueue.waiting(w, { rows[it].orEmpty() }, answered, notes).isEmpty()
        )
    }

    @Test
    fun `screening off queues nothing`() {
        val rows = mapOf("UC1" to listOf(row("vvvvvvvvvv1", "Chan", "UC1")))
        val w = Whitelist(listOf(source("UC1")), emptySet(), ai = on.copy(enabled = false))
        assertTrue(CatalogueQueue.waiting(w, { rows[it].orEmpty() }, store(), emptyMap()).isEmpty())
    }

    @Test
    fun `the wire round-trips`() {
        val page = CatalogueQueue.Page(
            rulesVersion = 7, waiting = 41, full = false, hubScreens = true, setAside = 2,
            rows = listOf(
                CatalogueQueue.Row(row("vvvvvvvvvv1", "Chan", "UC1"), "no slime"),
                CatalogueQueue.Row(row("vvvvvvvvvv2", "Other", "UC2").copy(thumbnailUrl = null), null)
            )
        )
        assertEquals(page, CatalogueQueue.parse(CatalogueQueue.toJson(page)))
        assertNull("an older hub's page of HTML", CatalogueQueue.parse("<!doctype html><html></html>"))
        assertNull("an older hub's /index context", CatalogueQueue.parse("{\"error\":\"bad source\"}"))
        assertNull(CatalogueQueue.parse("bad source"))
    }

    @Test
    fun `entries are marked catalogue and lean when allowed`() {
        val rows = listOf(
            CatalogueQueue.Row(row("vvvvvvvvvv1", "Chan", "UC1"), "no slime"),
            CatalogueQueue.Row(row("vvvvvvvvvv2", "Chan", "UC1"), null),
            CatalogueQueue.Row(row("vvvvvvvvvv3", "Chan", "UC1"), null)
        )
        val results = listOf(
            AiScreener.Result("vvvvvvvvvv1", AiScreener.Verdict.ALLOW, "fine", mapOf(leo to AiScreener.Verdict.ALLOW)),
            AiScreener.Result("vvvvvvvvvv2", AiScreener.Verdict.REVIEW, "loud", mapOf(leo to AiScreener.Verdict.REVIEW)),
            AiScreener.Result(
                "vvvvvvvvvv3", AiScreener.Verdict.BLOCK, "too scary for Leo",
                mapOf(leo to AiScreener.Verdict.BLOCK, noa to AiScreener.Verdict.ALLOW)
            ),
            AiScreener.Result("notasked001", AiScreener.Verdict.ALLOW, "fine")
        )
        val e = CatalogueQueue.entries(results, rows, 7, 1234L)
        assertEquals(setOf("vvvvvvvvvv1", "vvvvvvvvvv2", "vvvvvvvvvv3"), e.keys)
        assertTrue(e.values.all { it.catalogue && it.rulesVersion == 7 && it.at == 1234L && !it.deep })
        val allow = e.getValue("vvvvvvvvvv1")
        assertEquals("", allow.title)
        assertEquals("", allow.reason)
        assertNull(allow.thumb)
        assertTrue(allow.perProfile.isEmpty())
        assertEquals(AiScreener.noteHash("no slime"), allow.noteHash)
        val review = e.getValue("vvvvvvvvvv2")
        assertEquals("Title vvvvvvvvvv2", review.title)
        assertEquals("loud", review.reason)
        assertEquals("https://i.ytimg.com/vi/vvvvvvvvvv2/hq.jpg", review.thumb)
        assertEquals(0, review.noteHash)
        val split = e.getValue("vvvvvvvvvv3")
        assertEquals("too scary for Leo", split.reason)
        assertEquals(AiScreener.Verdict.ALLOW, split.verdictFor(noa))
    }

    @Test
    fun `a verdict the screener already holds answers the row instead of a fresh title-only one`() {
        val noted = CatalogueQueue.Row(row("vvvvvvvvvv1", "Chan", "UC1"), "no slime")
        val deepBlock = entry(AiScreener.Verdict.BLOCK, note = "an older note").copy(deep = true)
        val answer = CatalogueQueue.heldAnswer(deepBlock, noted, 7)!!
        assertEquals("a pre-play BLOCK never reaches the hub as a title-only ALLOW", AiScreener.Verdict.BLOCK, answer.verdict)
        assertTrue("so HubCatalogue.answers takes it as the lease's answer", answer.catalogue && !answer.deep)
        assertEquals(AiScreener.noteHash("no slime"), answer.noteHash)
        assertEquals("r", answer.reason)

        val review = CatalogueQueue.heldAnswer(entry(AiScreener.Verdict.REVIEW, note = "no slime"), noted, 7)!!
        assertEquals(AiScreener.Verdict.REVIEW, review.verdict)
        assertEquals("t", review.title)

        val allow = CatalogueQueue.heldAnswer(entry(AiScreener.Verdict.ALLOW, note = "no slime").copy(deep = true), noted, 7)!!
        assertEquals("lean, as a fresh catalogue ALLOW is", "", allow.title)
        assertNull(allow.thumb)

        assertNull("nothing held: ask", CatalogueQueue.heldAnswer(null, noted, 7))
        assertNull("other rules: ask", CatalogueQueue.heldAnswer(entry(AiScreener.Verdict.BLOCK, rv = 6), noted, 7))
        assertNull(
            "judged under another note: ask, as the feed would",
            CatalogueQueue.heldAnswer(entry(AiScreener.Verdict.REVIEW, note = "an older note").copy(deep = true), noted, 7)
        )
    }

    @Test
    fun `spend windows count the last day and week`() {
        val now = 100 * CatalogueSpend.DAY_MS
        val spend = CatalogueSpend() +
            CatalogueSpend.Call(now - 8 * CatalogueSpend.DAY_MS, 30, 500, 100) +
            CatalogueSpend.Call(now - 2 * CatalogueSpend.DAY_MS, 30, 1000, 200) +
            CatalogueSpend.Call(now - 3_600_000L, 30)
        assertEquals("the eight-day-old call is gone", 2, spend.calls.size)
        assertEquals(CatalogueSpend.Totals(1, 0, 30, null, null), spend.window(now, CatalogueSpend.DAY_MS))
        assertEquals(CatalogueSpend.Totals(2, 0, 60, 1000, 200), spend.window(now, CatalogueSpend.WEEK_MS))
        val failed = spend + CatalogueSpend.Call(now, 0, ok = false)
        assertEquals(1, failed.window(now, CatalogueSpend.DAY_MS).failed)
        assertEquals(failed, CatalogueSpend.parse(failed.toJson()))
        assertEquals(CatalogueSpend(), CatalogueSpend.parse("garbage"))
        assertEquals(CatalogueSpend(), CatalogueSpend.parse(null))
        assertFalse(CatalogueSpend.parse(failed.toJson()).calls.last().ok)
    }

    @Test
    fun `the words say what waits and what it would cost`() {
        // One set of sentences for the console's card and the phone's AI page.
        assertEquals("1,234,567", CatalogueWords.grouped(1_234_567))
        assertEquals("999", CatalogueWords.grouped(999))
        assertEquals(
            "1,234 videos on the hub are hidden from the browser until they are screened.",
            CatalogueWords.hidden(1234)
        )
        assertTrue(CatalogueWords.hidden(1).startsWith("1 video on the hub is hidden"))
        assertEquals("About 42 calls, roughly 11 hours at one every 15 minutes.", CatalogueWords.estimate(1234))
        assertEquals("About one call.", CatalogueWords.estimate(12))
        assertTrue(CatalogueWords.full(CatalogueQueue.CEILING).contains("(20,000)"))
        assertEquals("just now", CatalogueWords.ago(30_000))
        assertEquals("1 minute ago", CatalogueWords.ago(60_000))
        assertEquals("3 hours ago", CatalogueWords.ago(3 * 3_600_000L))
        assertEquals("2 days ago", CatalogueWords.ago(2 * CatalogueSpend.DAY_MS))
        assertEquals(
            "This phone, last 7 days: 12 calls · 360 videos · 41,200 tokens sent, 9,800 received.",
            CatalogueWords.spend("This phone", 7, CatalogueSpend.Totals(12, 0, 360, 41_200, 9_800))
        )
        assertEquals(
            "This phone, last 24 hours: 2 calls (1 failed) · 30 videos.",
            CatalogueWords.spend("This phone", 1, CatalogueSpend.Totals(2, 1, 30, null, null))
        )
        assertEquals("This phone, last 7 days: no calls.", CatalogueWords.spend("This phone", 7, CatalogueSpend.Totals(0, 0, 0, null, null)))
    }
}
