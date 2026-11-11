package io.yosemitekids.app

import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigMerge
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.HomeRow
import io.yosemitekids.app.data.HomeRows
import io.yosemitekids.app.data.Profile
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.SyncAction
import io.yosemitekids.app.data.Whitelist
import io.yosemitekids.app.data.WhitelistEntry
import io.yosemitekids.app.data.syncAction
import io.yosemitekids.app.ui.HOME_SHELVES
import io.yosemitekids.app.ui.HomeSection
import io.yosemitekids.app.ui.HomeShelf
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The home screen's rows as a config field: the four canonical tests from
 * the sync skill, the editor's one function, and the merge cases the pinned
 * hero already answers for its own shape.
 */
class HomeRowsConfigTest {

    private val T = 1_780_000_000_000L
    private val leo = Profile(id = "k1", name = "Leo")
    private val mia = Profile(id = "k2", name = "Mia")
    private val family = Whitelist(
        sources = listOf(WhitelistEntry("UCaaa", "https://www.youtube.com/channel/UCaaa", "A", SourceKind.CHANNEL)),
        blockedVideoIds = emptySet(),
        profiles = listOf(leo, mia)
    )

    private fun row(id: String, rank: Int, kid: String? = "k1", on: Boolean = true) = HomeRow(kid, id, rank, on)
    private fun doc(w: Whitelist): String = JSONObject(ConfigJson.toJson(w)).put("updatedAt", T).toString(2)
    private fun stamp(previous: Whitelist, base: Whitelist, next: Whitelist, at: Long, by: String = "mum") =
        ConfigStamp.stamped(previous, base, next, at, by, "phone").config
    private fun settle(local: String, incoming: String): String = ConfigMerge.merge(local, incoming).merged ?: local
    private fun sections(w: Whitelist, kid: String?) = w.homeRowsFor(kid).map { it.id to it.enabled }

    // --- the gate between the two releases ------------------------------------

    @Test
    fun `no rows is byte-identical and hash-identical to an empty list, and reads as the default layout`() {
        val never = family
        val emptied = family.copy(homeRows = emptyList())
        assertEquals(doc(never), doc(emptied))
        assertEquals(ConfigJson.fingerprint(never), ConfigJson.fingerprint(emptied))
        assertFalse(doc(never).contains("\"rows\""))
        assertEquals(HOME_SHELVES.map { it to true }, sections(never, "k1"))
        listOf("""{"rows":[]}""", "{}").forEach { home ->
            val parsed = ConfigJson.fromJson(JSONObject(doc(never)).put("home", JSONObject(home)).toString())
            assertTrue(parsed.homeRows.isEmpty())
            assertEquals("[home=$home]", doc(never), doc(parsed))
            assertEquals(
                SyncAction.Nothing,
                syncAction(
                    localHash = ConfigJson.fingerprint(never), localSyncHash = ConfigMerge.syncHash(never.sync), localAt = T,
                    remoteHash = ConfigJson.fingerprint(parsed), remoteSyncHash = ConfigMerge.syncHash(parsed.sync),
                    remoteSyncV = parsed.sync.v, remoteAt = T
                )
            )
        }
    }

    @Test
    fun `an arranged row moves the hash, and so do a reorder and a toggle`() {
        val one = family.copy(homeRows = listOf(row(HomeShelf.HISTORY, 100)))
        val moved = family.copy(homeRows = listOf(row(HomeShelf.HISTORY, 50)))
        val off = family.copy(homeRows = listOf(row(HomeShelf.HISTORY, 100, on = false)))
        assertNotEquals(ConfigJson.fingerprint(family), ConfigJson.fingerprint(one))
        assertNotEquals(ConfigJson.fingerprint(one), ConfigJson.fingerprint(moved))
        assertNotEquals(ConfigJson.fingerprint(one), ConfigJson.fingerprint(off))
        val two = one.copy(homeRows = one.homeRows + row(HomeShelf.CHANNELS, 200))
        assertEquals("memory order is not the hash; ranks are", ConfigJson.fingerprint(two), ConfigJson.fingerprint(two.copy(homeRows = two.homeRows.reversed())))
    }

    // --- the wire ------------------------------------------------------------

    @Test
    fun `rows round-trip in canonical order, the family's kid omitted and on written only when off`() {
        val w = family.copy(homeRows = listOf(row(HomeShelf.VIDEOS, 200, on = false), row(HomeShelf.HISTORY, 100), row(HomeShelf.CHANNELS, 100, kid = null)))
        val json = ConfigJson.toJson(w)
        val expected = listOf(row(HomeShelf.CHANNELS, 100, kid = null), row(HomeShelf.HISTORY, 100), row(HomeShelf.VIDEOS, 200, on = false))
        assertEquals(expected, ConfigJson.fromJson(json).homeRows)
        assertEquals(doc(w), doc(w.copy(homeRows = w.homeRows.reversed())))
        val arr = JSONObject(json).getJSONObject("home").getJSONArray("rows")
        assertFalse(arr.getJSONObject(0).has("kid"))
        assertFalse("on is the default and writes nothing", arr.getJSONObject(1).has("on"))
        assertEquals(false, arr.getJSONObject(2).getBoolean("on"))
        // A row a build cannot read drops alone; the rest survive.
        val damaged = JSONObject(json)
        damaged.getJSONObject("home").getJSONArray("rows").put(JSONObject().put("id", "x|y").put("rank", 1))
        assertEquals(3, ConfigJson.fromJson(damaged.toString()).homeRows.size)
    }

    @Test
    fun `an unknown shelf is carried and not drawn, and a new one the saved order never named is appended on`() {
        val w = family.copy(homeRows = listOf(row("future-shelf", 50), row(HomeShelf.HISTORY, 100), row(HomeShelf.CHANNELS, 200, on = false)))
        assertEquals(3, ConfigJson.fromJson(ConfigJson.toJson(w)).homeRows.size)
        val drawn = sections(w, "k1")
        assertEquals(HomeShelf.HISTORY to true, drawn[0])
        assertEquals(HomeShelf.CHANNELS to false, drawn[1])
        assertTrue(drawn.none { it.first == "future-shelf" })
        assertEquals(HOME_SHELVES.size, drawn.size)
        // A kid with no rows of their own, and a viewer nobody knows, get the family's.
        assertEquals(HOME_SHELVES.map { it to true }, sections(w, "k2"))
        val familyRow = family.copy(homeRows = listOf(row(HomeShelf.HISTORY, 1, kid = null)))
        assertEquals(HomeShelf.HISTORY, sections(familyRow, "nobody")[0].first)
        assertEquals(HomeShelf.HISTORY, sections(familyRow, null)[0].first)
    }

    // --- the editor's one function ----------------------------------------------

    @Test
    fun `withOrder mints as few ranks as it can, drops what the catalogue lacks, and the default is no rows`() {
        val order = listOf(HomeShelf.HISTORY, HomeShelf.CHANNELS, HomeShelf.PINNED, HomeShelf.KEEP_WATCHING, HomeShelf.SUGGESTED, HomeShelf.VIDEOS)
            .map { HomeSection(it) }
        val first = HomeRows.withOrder(emptyList(), "k1", order, emptyList())
        assertEquals(order.map { it.id }, HomeRows.rowsOf(first, "k1").map { it.id })
        assertEquals(listOf(100, 200, 300, 400, 500, 600), HomeRows.rowsOf(first, "k1").map { it.rank })

        // Swap the last two: only those two are re-minted.
        val swapped = order.toMutableList().also { val t = it[4]; it[4] = it[5]; it[5] = t }
        val second = HomeRows.withOrder(first, "k1", swapped, emptyList())
        val unchanged = HomeRows.rowsOf(first, "k1").take(4)
        assertEquals(unchanged, HomeRows.rowsOf(second, "k1").take(4))
        assertEquals(swapped.map { it.id }, HomeRows.rowsOf(second, "k1").map { it.id })

        // A toggle changes no rank.
        val toggled = HomeRows.withOrder(second, "k1", swapped.map { if (it.id == HomeShelf.VIDEOS) it.copy(enabled = false) else it }, emptyList())
        assertEquals(HomeRows.rowsOf(second, "k1").map { it.rank }, HomeRows.rowsOf(toggled, "k1").map { it.rank })
        assertFalse(HomeRows.rowsOf(toggled, "k1").first { it.id == HomeShelf.VIDEOS }.enabled)

        // Mia's rows are untouched by Leo's edits; an unknown id is dropped.
        val withMia = HomeRows.withOrder(toggled, "k2", listOf(HomeSection("made-up"), HomeSection(HomeShelf.VIDEOS)), emptyList())
        assertEquals(HomeRows.rowsOf(toggled, "k1"), HomeRows.rowsOf(withMia, "k1"))
        assertEquals(listOf(HomeShelf.VIDEOS), HomeRows.rowsOf(withMia, "k2").map { it.id })

        // Reset to the default: the rows disappear rather than being stored.
        val reset = HomeRows.withOrder(withMia, "k1", HOME_SHELVES.map { HomeSection(it) }, emptyList())
        assertTrue(HomeRows.rowsOf(reset, "k1").isEmpty())
        assertEquals(HomeRows.rowsOf(withMia, "k2"), HomeRows.rowsOf(reset, "k2"))
    }

    // --- the merge ----------------------------------------------------------------

    @Test
    fun `two parents arranging different rows both land, and a stale name edit takes nothing away`() {
        val original = stamp(Whitelist(emptyList(), emptySet()), Whitelist(emptyList(), emptySet()), family, T)
        val mum = stamp(original, original, original.copy(homeRows = HomeRows.withOrder(emptyList(), "k1", listOf(HomeSection(HomeShelf.HISTORY), HomeSection(HomeShelf.VIDEOS)), emptyList())), T + 10, "mum")
        val dad = stamp(original, original, original.copy(homeRows = HomeRows.withOrder(emptyList(), "k2", listOf(HomeSection(HomeShelf.VIDEOS)), emptyList())), T + 20, "dad")
        val merged = ConfigJson.fromJson(settle(doc(mum), doc(dad)))
        assertEquals(listOf(HomeShelf.HISTORY, HomeShelf.VIDEOS), HomeRows.rowsOf(merged.homeRows, "k1").map { it.id })
        assertEquals(listOf(HomeShelf.VIDEOS), HomeRows.rowsOf(merged.homeRows, "k2").map { it.id })
        assertEquals("both directions agree", ConfigJson.fingerprint(merged), ConfigJson.fingerprint(ConfigJson.fromJson(settle(doc(dad), doc(mum)))))

        // A phone that never saw the rows corrects a name; the rows survive.
        val renamed = stamp(original, original, original.copy(profiles = listOf(leo.copy(name = "Leon"), mia)), T + 30, "dad")
        val after = ConfigJson.fromJson(settle(doc(renamed), doc(mum)))
        assertEquals("Leon", after.profile("k1")!!.name)
        assertEquals(listOf(HomeShelf.HISTORY, HomeShelf.VIDEOS), HomeRows.rowsOf(after.homeRows, "k1").map { it.id })
    }

    @Test
    fun `a removed kid takes their rows with them`() {
        val original = stamp(Whitelist(emptyList(), emptySet()), Whitelist(emptyList(), emptySet()), family, T)
        val arranged = stamp(original, original, original.copy(homeRows = listOf(row(HomeShelf.HISTORY, 100, kid = "k2"))), T + 10)
        val removed = stamp(arranged, arranged, arranged.copy(profiles = listOf(leo)), T + 20)
        assertTrue(removed.homeRows.isEmpty())
        assertTrue(removed.sync.gone.containsKey(ConfigStamp.row("k2", HomeShelf.HISTORY)))
    }

    @Test
    fun `a row the parent added - a playlist or a channel - is kept where they put it, and an unknown kind is dropped`() {
        val order = listOf(
            HomeSection(HomeShelf.PINNED),
            HomeSection(io.yosemitekids.app.ui.HomeRowKind.playlistRow("PLabc")),
            HomeSection(HomeShelf.CHANNELS),
            HomeSection(io.yosemitekids.app.ui.HomeRowKind.channelRow("UC1"), enabled = false),
            HomeSection("mystery:zzz"),
            HomeSection(HomeShelf.KEEP_WATCHING), HomeSection(HomeShelf.SUGGESTED), HomeSection(HomeShelf.VIDEOS), HomeSection(HomeShelf.HISTORY)
        )
        val rows = HomeRows.withOrder(
            emptyList(), "k1", order,
            listOf(WhitelistEntry("UC1", "https://www.youtube.com/channel/UC1", "One", SourceKind.CHANNEL))
        )
        assertEquals(
            listOf("pinned", "playlist:PLabc", "channels", "channel:UC1", "keep-watching", "suggested", "videos", "history"),
            HomeRows.rowsOf(rows, "k1").map { it.id }
        )
        val drawn = HomeRows.sections(rows, "k1")
        assertEquals("playlist:PLabc", drawn[1].id)
        assertEquals(false, drawn[3].enabled)
        assertEquals("a kind no face can draw is not carried", null, drawn.firstOrNull { it.id.startsWith("mystery") })
        // And it survives the document, unit and all.
        val json = ConfigJson.toJson(Whitelist(sources = emptyList(), blockedVideoIds = emptySet(), homeRows = rows))
        val back = ConfigJson.fromJson(json)
        assertEquals(rows.map { it.id }, HomeRows.ordered(back.homeRows).map { it.id })
        // And the hash sees it: a home without the row is a different home to push.
        val without = back.copy(homeRows = back.homeRows.filterNot { it.id == "playlist:PLabc" })
        assertNotEquals(ConfigJson.fingerprint(back), ConfigJson.fingerprint(without))
    }

    // --- rows fail closed -----------------------------------------------------------

    private fun channel(id: String, vararg kids: String) =
        WhitelistEntry(id, "https://www.youtube.com/channel/$id", id, SourceKind.CHANNEL, profileIds = kids.toSet())
    private fun withShelves(vararg custom: String) =
        custom.map { HomeSection(it) } + HOME_SHELVES.map { HomeSection(it) }
    private fun idsOf(rows: List<HomeRow>, kid: String) = HomeRows.rowsOf(rows, kid).map { it.id }

    @Test
    fun `a channel row the kid cannot see is refused, and kept on a home that can`() {
        val sources = listOf(channel("UC2", "k2"))
        val order = withShelves("channel:UC2")
        assertFalse("channel:UC2" in idsOf(HomeRows.withOrder(emptyList(), "k1", order, sources), "k1"))
        assertTrue("channel:UC2" in idsOf(HomeRows.withOrder(emptyList(), "k2", order, sources), "k2"))
    }

    @Test
    fun `a row for a channel not on the list is refused`() {
        val rows = HomeRows.withOrder(emptyList(), "k1", withShelves("channel:UC9"), listOf(channel("UC1")))
        assertFalse("channel:UC9" in idsOf(rows, "k1"))
    }

    @Test
    fun `a channel's playlist row passes because the document does not say whose it is`() {
        val sources = listOf(
            channel("UC1"),
            WhitelistEntry("PLX", "https://www.youtube.com/playlist?list=PLX", "X", SourceKind.PLAYLIST, profileIds = setOf("k2"))
        )
        val rows = HomeRows.withOrder(emptyList(), "k1", withShelves("playlist:PL1", "playlist:PLX"), sources)
        assertTrue("playlist:PL1" in idsOf(rows, "k1"))
        assertFalse("a playlist source this kid cannot see is refused", "playlist:PLX" in idsOf(rows, "k1"))
    }

    @Test
    fun `removing a channel tombstones the rows that name it, in the same save`() {
        val listed = family.copy(sources = listOf(channel("UC1"), channel("UC2")))
        val base = stamp(Whitelist(emptyList(), emptySet()), Whitelist(emptyList(), emptySet()), listed, T)
        val arranged = stamp(base, base, base.copy(homeRows = listOf(row("channel:UC1", 100), row(HomeShelf.VIDEOS, 200))), T + 10)
        // The parent removes the channel; the form still holds its row.
        val removed = stamp(arranged, arranged, arranged.copy(sources = listOf(channel("UC2"))), T + 20)
        val key = ConfigStamp.row("k1", "channel:UC1")
        assertEquals(listOf(HomeShelf.VIDEOS), idsOf(removed.homeRows, "k1"))
        assertTrue(removed.sync.gone.containsKey(key))
        assertFalse(removed.sync.at.containsKey(key))
    }

    @Test
    fun `a channel row whose channel is still listed mints nothing`() {
        val listed = family.copy(sources = listOf(channel("UC1")))
        val base = stamp(Whitelist(emptyList(), emptySet()), Whitelist(emptyList(), emptySet()), listed, T)
        val arranged = stamp(base, base, base.copy(homeRows = listOf(row("channel:UC1", 100))), T + 10)
        val again = stamp(arranged, arranged, arranged, T + 20)
        assertEquals(arranged.sync, again.sync)
        assertEquals(arranged.homeRows, again.homeRows)
    }

    /**
     * "Moved Watched lately up, then reset" was logged as "arranged the videos
     * shelf" and "reset the videos shelf": the raw id, and whichever row came
     * first of a first arrangement that writes every row.
     */
    @Test
    fun `the change feed names the rows that moved as the parent reads them`() {
        val order = HOME_SHELVES.toMutableList().apply { add(size - 2, removeAt(size - 1)) }
        val arranged = family.copy(homeRows = order.mapIndexed { i, id -> row(id, (i + 1) * 100) })
        val log = ConfigStamp.stamped(family, family, arranged, T, "mum", "phone").config.sync.log.map { it.text }
        // Two rows changed place (a swap), so the line names the home; one
        // row switched off is named by its title.
        assertTrue(log.toString(), log.any { it == "arranged the home screen's rows for Leo" })
        val off = family.copy(homeRows = HOME_SHELVES.mapIndexed { i, id -> row(id, (i + 1) * 100, on = id != HomeShelf.HISTORY) })
        val offLog = ConfigStamp.stamped(family, family, off, T, "mum", "phone").config.sync.log.map { it.text }
        assertTrue(offLog.toString(), offLog.any { it == "arranged the Watched lately shelf for Leo" })
        assertTrue(log.toString(), log.none { "Channels" in it || "history" in it || "videos" in it })
        val reset = ConfigStamp.stamped(arranged, arranged, family, T + 1, "mum", "phone").config.sync.log.map { it.text }
        assertEquals(listOf("reset the home screen's rows for Leo"), reset.takeLast(1))
        assertEquals(1, reset.count { it.startsWith("reset") })
    }
}
