package io.yosemitekids.app

import io.yosemitekids.app.data.DeviceStores
import io.yosemitekids.app.data.DeviceStores.Block
import io.yosemitekids.app.data.DeviceStores.Domain
import io.yosemitekids.app.data.SavedListStore
import io.yosemitekids.app.data.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The registry of every store a device keeps, and what a backup does with
 * each.
 *
 * Guard 9 holds the shape of the rows, the door (nothing opens a store
 * except through a row) and the XML against the rows. These hold what the
 * rows mean, the XML once more from the rows' own code rather than a text
 * reading of them, and the move of every kid's lists into their folder.
 */
class DeviceStoresTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun everyRowSaysWhy() {
        val silent = DeviceStores.ALL.filter { it.why.isBlank() }.map { it.name }
        assertTrue("these rows give no reason for their backup decision: $silent", silent.isEmpty())
    }

    @Test
    fun namesAreUniqueWithinADomain() {
        // "downloads" is both the quality prefs and the folder of videos, and
        // that is fine: a prefs file and a folder never share a path. A file
        // and a folder do - Store.file() is File(filesDir, name) for both - so
        // FILE and DIR are one namespace here, as they are on disk.
        val twice = DeviceStores.ALL.groupBy { it.name to (it.domain == Domain.PREFS) }
            .filterValues { it.size > 1 }.keys
        assertTrue("two rows for one store: $twice", twice.isEmpty())
    }

    @Test
    fun theDamagedConfigKeptAsideIsARowThatNeverRides() {
        // ConfigFile's write keeps bytes that would not parse beside the
        // config, under the name AtomicWrite gives them. A backup carries the
        // settings, never the damage.
        assertEquals(DeviceStores.CONFIG.name + ".unreadable", DeviceStores.CONFIG_UNREADABLE.name)
        assertEquals(Domain.FILE, DeviceStores.CONFIG_UNREADABLE.domain)
        assertFalse(DeviceStores.CONFIG_UNREADABLE.backedUp)
        assertFalse(DeviceStores.CONFIG_UNREADABLE.travels)
    }

    @Test
    fun theAiKeyNeverLeaves() {
        listOf(DeviceStores.SECRETS, DeviceStores.SECRETS_PLAIN).forEach {
            assertEquals(Domain.PREFS, it.domain)
            assertFalse("${it.name} is the AI key's store and is one per device", it.perKid)
            assertFalse("${it.name} holds the AI key and must never be backed up", it.backedUp)
            assertFalse("${it.name} holds the AI key and must never travel", it.travels)
        }
        assertEquals("secrets", DeviceStores.SECRETS.name)
        assertEquals("secrets_plain", DeviceStores.SECRETS_PLAIN.name)
        // Excluded by name, now that prefs ride by default.
        listOf(Block.CLOUD, Block.TRANSFER).forEach { block ->
            assertTrue(DeviceStores.rules(block).contains("exclude|sharedpref|secrets.xml"))
            assertTrue(DeviceStores.rules(block).contains("exclude|sharedpref|secrets_plain.xml"))
        }
    }

    @Test
    fun aPerKidPrefsStoreCannotBeLeftOut() {
        // The only rule that reaches a sibling's prefs file is the whole prefs
        // domain, so a per-kid prefs row that said "stays" would be a row the
        // XML cannot honour.
        val left = DeviceStores.ALL.filter { it.domain == Domain.PREFS && it.perKid && !(it.backedUp && it.travels) }
        assertTrue("per-kid prefs left out: ${left.map { it.name }}", left.isEmpty())
    }

    @Test
    fun aPerKidFileAtTheRootCannotBeIncluded() {
        // A rule names one path, and a kid's file is named for the kid: only a
        // folder can carry it. Up next stays at the root on purpose.
        val riding = DeviceStores.ALL.filter { it.domain == Domain.FILE && it.perKid && (it.backedUp || it.travels) }
        assertTrue("per-kid files at the root that claim to ride: ${riding.map { it.name }}", riding.isEmpty())
        assertFalse(DeviceStores.QUEUE.backedUp)
    }

    @Test
    fun everythingThe1150RulesCarriedStillRides() {
        val then = listOf(
            DeviceStores.CONFIG, DeviceStores.SCREENING, DeviceStores.LEGACY_FAVORITES,
            DeviceStores.LEGACY_FAVORITES_REMOVED, DeviceStores.PAIRING, DeviceStores.SETTINGS,
            DeviceStores.WATCH_HISTORY, DeviceStores.USAGE, DeviceStores.CHANNEL_USAGE, DeviceStores.LIMITS,
        )
        val dropped = then.filterNot { it.backedUp && it.travels }.map { it.name }
        assertTrue("stores 1.15.0 backed up that no longer ride: $dropped", dropped.isEmpty())
        assertEquals("watchlist.tsv", SavedListStore.filesIn(File(""), SavedListStore.FAVORITES).first.name)
        assertEquals("watchlist_removed.tsv", SavedListStore.filesIn(File(""), SavedListStore.FAVORITES).second.name)
        assertEquals(DeviceStores.LEGACY_FAVORITES.name, SavedListStore.filesIn(File(""), SavedListStore.FAVORITES).first.name)
        assertEquals(DeviceStores.LEGACY_FAVORITES_REMOVED.name, SavedListStore.filesIn(File(""), SavedListStore.FAVORITES).second.name)
    }

    @Test
    fun theBackupRulesSayWhatTheRowsSay() {
        val backup = xml("backup_rules.xml")
        val extract = xml("data_extraction_rules.xml")
        assertEquals("backup_rules.xml", DeviceStores.rules(Block.CLOUD), rulesIn(backup))
        assertEquals("data_extraction_rules.xml <cloud-backup>", DeviceStores.rules(Block.CLOUD), rulesIn(block(extract, "cloud-backup")))
        assertEquals("data_extraction_rules.xml <device-transfer>", DeviceStores.rules(Block.TRANSFER), rulesIn(block(extract, "device-transfer")))
    }

    @Test
    fun theRegistryNamesEveryList() {
        assertEquals(
            listOf(SavedListStore.FAVORITES, SavedListStore.WATCH_LATER, SavedListStore.CHANNELS),
            DeviceStores.SAVED_LISTS
        )
    }

    @Test
    fun listsMoveIntoTheirFolder() {
        val root = tmp.newFolder("files")
        val dir = File(root, DeviceStores.LISTS.name)
        val names = listOf(
            "watchlist.tsv", "watchlist_removed.tsv", "watchlater_b2c3d4e5.tsv", "channels_removed_b2c3d4e5.tsv"
        )
        names.forEachIndexed { i, n -> File(root, n).writeText("row $i") }
        File(root, "queue.tsv").writeText("tonight")

        assertTrue(DeviceStores.adoptLegacyList(root, dir, SavedListStore.FAVORITES, ""))
        assertTrue(DeviceStores.adoptLegacyList(root, dir, SavedListStore.WATCH_LATER, "_b2c3d4e5"))
        assertTrue(DeviceStores.adoptLegacyList(root, dir, SavedListStore.CHANNELS, "_b2c3d4e5"))

        names.forEachIndexed { i, n ->
            assertFalse("$n is still at the root", File(root, n).exists())
            assertEquals("$n moved whole", "row $i", File(dir, n).readText())
        }
        assertEquals("Up next stays where it is", "tonight", File(root, "queue.tsv").readText())
        // Again: nothing left to move, nothing changed.
        assertTrue(DeviceStores.adoptLegacyList(root, dir, SavedListStore.FAVORITES, ""))
        assertEquals("row 0", File(dir, "watchlist.tsv").readText())
    }

    @Test
    fun aListInBothPlacesIsMergedNotLost() {
        val root = tmp.newFolder("files")
        val dir = File(root, DeviceStores.LISTS.name)
        val (oldFile, oldRemoved) = SavedListStore.filesIn(root, SavedListStore.FAVORITES)
        val (newFile, newRemoved) = SavedListStore.filesIn(dir, SavedListStore.FAVORITES)
        var at = 0L
        val old = SavedListStore(oldFile, oldRemoved, { at })
        val now = SavedListStore(newFile, newRemoved, { at })
        at = 3; old.add(video("A"))
        at = 4; now.add(video("B"))
        at = 5; now.add(video("C"))
        at = 1; old.add(video("C"))
        at = 9; old.remove(video("C").url)

        assertTrue(DeviceStores.adoptLegacyList(root, dir, SavedListStore.FAVORITES, ""))

        val merged = SavedListStore(newFile, newRemoved).load().map { it.url }.toSet()
        assertEquals(setOf(video("A").url, video("B").url), merged)
        assertFalse(oldFile.exists())
        assertFalse(oldRemoved.exists())
    }

    @Test
    fun aStoreMovesItsOldCopyInOnItsFirstReadNotWhenItIsMade() {
        val root = tmp.newFolder("files")
        val dir = File(root, DeviceStores.LISTS.name)
        val (oldFile, oldRemoved) = SavedListStore.filesIn(root, SavedListStore.WATCH_LATER, "_b2c3d4e5")
        SavedListStore(oldFile, oldRemoved).add(video("A"))
        val (file, removed) = SavedListStore.filesIn(dir, SavedListStore.WATCH_LATER, "_b2c3d4e5")
        var runs = 0
        val store = SavedListStore(file, removed, prepare = {
            runs++
            DeviceStores.adoptLegacyList(root, dir, SavedListStore.WATCH_LATER, "_b2c3d4e5")
        })
        assertTrue("made, and nothing moved yet", oldFile.exists())
        assertEquals(listOf(video("A").url), store.load().map { it.url })
        store.urls()
        assertEquals(1, runs)
        assertFalse(oldFile.exists())
    }

    // --- plumbing ---------------------------------------------------------

    private fun video(id: String) = Video("https://www.youtube.com/watch?v=$id", "Video $id", "Nature", null, 60)

    private fun rulesIn(text: String): Set<String> =
        Regex("""<(include|exclude)\s+domain="([^"]+)"\s+path="([^"]+)"""").findAll(text)
            .map { "${it.groupValues[1]}|${it.groupValues[2]}|${it.groupValues[3]}" }.toSet()

    private fun block(text: String, tag: String): String =
        Regex("<$tag[^>]*>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1)
            ?: error("no <$tag> block in data_extraction_rules.xml")

    /** Gradle runs a module's tests from the module; an IDE may run them from the root. */
    private fun xml(name: String): String =
        listOf(File("src/main/res/xml/$name"), File("app/src/main/res/xml/$name"))
            .firstOrNull { it.isFile }?.readText()
            ?: error("cannot find $name from ${File("").absolutePath}")
}
