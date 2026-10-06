package io.yosemitekids.app

import io.yosemitekids.app.data.ChannelIndex
import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.DeepCheck
import io.yosemitekids.app.data.KidFilter
import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.AiScreener
import io.yosemitekids.app.data.ConfigStore
import io.yosemitekids.app.data.Screener
import io.yosemitekids.app.data.ScreeningStore
import io.yosemitekids.app.data.Video
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import io.yosemitekids.app.data.SourceKind
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Per-channel AI notes: the note rides both prompts, verdicts remember the
 * note they were judged under, and the staleness rules do exactly what the
 * parent was promised — editing a note re-screens that channel's videos,
 * except already-blocked ones, which stay blocked.
 */
class ChannelNoteTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val video = Video(
        url = "https://www.youtube.com/watch?v=abcdefghijk",
        title = "Nerf battle 3000",
        channelName = "Nerf Central",
        thumbnailUrl = null,
        durationSeconds = 300
    )

    @Test
    fun `note hash treats null blank and whitespace alike`() {
        assertEquals(0, AiScreener.noteHash(null))
        assertEquals(0, AiScreener.noteHash(""))
        assertEquals(0, AiScreener.noteHash("   "))
        assertEquals(AiScreener.noteHash("toy guns ok"), AiScreener.noteHash("  toy guns ok  "))
        assertTrue(AiScreener.noteHash("toy guns ok") != 0)
    }

    @Test
    fun `batch prompt carries the note per video and announces it`() {
        val arr = JSONArray(AiScreener.userPrompt(listOf(video)) { "toy guns are fine here" })
        assertEquals("toy guns are fine here", arr.getJSONObject(0).getString("note"))
        assertTrue("carry a \"note\"" in AiScreener.systemPrompt(io.yosemitekids.app.data.AiConfig(), hasNotes = true))
        assertFalse("carry a \"note\"" in AiScreener.systemPrompt(io.yosemitekids.app.data.AiConfig(), hasNotes = false))
        // No note → no field, so noteless configs keep byte-identical prompts.
        val bare = JSONArray(AiScreener.userPrompt(listOf(video)))
        assertFalse(bare.getJSONObject(0).has("note"))
    }

    @Test
    fun `deep prompt folds the note into the system message`() {
        val prompt = AiScreener.deepSystemPrompt(
            io.yosemitekids.app.data.AiConfig(), channelNote = "block anything filmed as a prank"
        )
        assertTrue("block anything filmed as a prank" in prompt)
    }

    private fun entry(
        verdict: AiScreener.Verdict,
        noteHash: Int,
        deep: Boolean = false
    ) = ScreeningStore.Entry(
        verdict = verdict, reason = "r", title = "t", channel = "Nerf Central",
        thumb = null, rulesVersion = 1, at = 1L, deep = deep, noteHash = noteHash
    )

    private fun screener(e: ScreeningStore.Entry, note: String?): Screener {
        val store = ScreeningStore(File(tmp.root, "screening.json"))
        store.putAll(mapOf("abcdefghijk" to e))
        return Screener(store).apply {
            config = io.yosemitekids.app.data.AiConfig(enabled = true, model = "m", rulesVersion = 1)
            channelNotes = note?.let { mapOf("Nerf Central" to it) } ?: emptyMap()
        }
    }

    @Test
    fun `editing a note re-screens allows and reviews but never blocks`() {
        val newNote = "toy guns are fine"
        // ALLOW under the old (absent) note: hidden and re-screened.
        screener(entry(AiScreener.Verdict.ALLOW, noteHash = 0), newNote).let {
            assertFalse(it.isVisible(video))
            assertTrue(it.needsScreening(video))
        }
        // ALLOW under the current note: visible, nothing to do.
        screener(entry(AiScreener.Verdict.ALLOW, AiScreener.noteHash(newNote)), newNote).let {
            assertTrue(it.isVisible(video))
            assertFalse(it.needsScreening(video))
        }
        // BLOCK under the old note: stays blocked, never re-screened.
        screener(entry(AiScreener.Verdict.BLOCK, noteHash = 0), newNote).let {
            assertFalse(it.isVisible(video))
            assertFalse(it.needsScreening(video))
        }
        // REVIEW under the old note: still hidden, but the new note may resolve it.
        screener(entry(AiScreener.Verdict.REVIEW, noteHash = 0), newNote).let {
            assertFalse(it.isVisible(video))
            assertTrue(it.needsScreening(video))
        }
        // Clearing the note works the same way: ALLOW under it goes stale.
        screener(entry(AiScreener.Verdict.ALLOW, AiScreener.noteHash(newNote)), null).let {
            assertTrue(it.needsScreening(video))
        }
    }

    @Test
    fun `note hash survives the store round trip`() {
        val file = File(tmp.root, "screening.json")
        ScreeningStore(file).putAll(
            mapOf("vid" to entry(AiScreener.Verdict.ALLOW, noteHash = 12345, deep = true))
        )
        val reread = ScreeningStore(file).get("vid")
        assertEquals(12345, reread?.noteHash)
        assertEquals(true, reread?.deep)
    }

    @Test
    fun `aiNote survives the config json round trip`() {
        val w = Whitelist(
            sources = listOf(
                WhitelistEntry(
                    id = "UC123", url = "https://www.youtube.com/channel/UC123",
                    label = "Nerf Central", kind = SourceKind.CHANNEL,
                    aiNote = "toy guns are fine here"
                ),
                WhitelistEntry(
                    id = "UC456", url = "https://www.youtube.com/channel/UC456",
                    label = null, kind = SourceKind.CHANNEL
                )
            ),
            blockedVideoIds = emptySet()
        )
        val parsed = ConfigJson.fromJson(ConfigJson.toJson(w))
        assertEquals("toy guns are fine here", parsed.sources[0].aiNote)
        assertEquals(null, parsed.sources[1].aiNote)
        // The fingerprint must move on a note edit, or the push button never appears.
        val edited = w.copy(sources = listOf(w.sources[0].copy(aiNote = "changed"), w.sources[1]))
        assertTrue(ConfigJson.fingerprint(w) != ConfigJson.fingerprint(edited))
    }
    @Test
    fun `the phone keys a note by the uploader names on its rows, by the hub's rule`() {
        fun channel(id: String, label: String?, note: String?) =
            WhitelistEntry(id, "https://www.youtube.com/channel/$id", label, SourceKind.CHANNEL, aiNote = note)
        val entries = listOf(
            // Renamed on YouTube after it was added: the label kept the old name.
            channel("UC1", "Old Name", "no slime"),
            // Two channels whose uploader names YouTube lets collide.
            channel("UC2", null, "first"),
            channel("UC3", null, "second"),
            WhitelistEntry("PL1", "https://www.youtube.com/playlist?list=PL1", null, SourceKind.PLAYLIST, aiNote = "a playlist's"),
            // Added a moment ago: no row on this phone yet.
            channel("UC4", null, "new")
        )
        val tiles = listOf(
            Source("UC1", entries[0].url, "Old Name", null, SourceKind.CHANNEL),
            Source("UC2", entries[1].url, "Twin", null, SourceKind.CHANNEL),
            Source("UC3", entries[2].url, "Twin", null, SourceKind.CHANNEL),
            Source("PL1", entries[3].url, "Songs", null, SourceKind.PLAYLIST),
            Source("UC4", entries[4].url, "Brand New", null, SourceKind.CHANNEL)
        )
        val uploaders = mapOf("UC1" to listOf("New Name"), "UC2" to listOf("Twin"), "UC3" to listOf("Twin"), "PL1" to listOf("Songs"))
        val phone = DeepCheck.notesByChannelName(entries, tiles) { uploaders[it.id].orEmpty() }
        assertEquals("no slime", phone["New Name"])
        assertNull("never the label alone", phone["Old Name"])
        assertEquals("the first noted channel in the parent's order wins", "first", phone["Twin"])
        assertNull("a playlist's note covers nothing", phone["Songs"])
        assertEquals("no row yet: the tile's name, so a first page is not paid for twice", "new", phone["Brand New"])

        // The hub over the same rows names the same notes.
        val rows = uploaders.mapValues { (id, names) ->
            names.map { ChannelIndex.IndexedVideo("v$id", "t", it, null, 60, id) }
        }
        val hub = KidFilter.familyNotes(Whitelist(sources = entries, blockedVideoIds = emptySet())) { rows[it].orEmpty() }
        assertEquals(phone - "Brand New", hub)
    }
}
