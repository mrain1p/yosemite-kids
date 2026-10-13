package io.yosemitekids.app

import io.yosemitekids.app.data.DeviceStores
import io.yosemitekids.app.data.DeviceStores.Domain
import io.yosemitekids.app.data.QueueStore
import io.yosemitekids.app.data.SavedListStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The registry of every store a device keeps, and what a backup does with
 * each.
 *
 * Guard 9 holds the shape of the rows and the door (nothing opens a store
 * except through a row). These hold what the rows mean, and the one thing a
 * guard cannot easily say: that the backup XML, store by store, names exactly
 * what the rows say rides. That is how a registry stays true rather than
 * becoming a second list that drifts from the first.
 */
class DeviceStoresTest {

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
    }

    @Test
    fun aSavedListOpensThroughItsOwnRow() {
        assertSame(DeviceStores.FAVORITES, DeviceStores.savedList(SavedListStore.FAVORITES))
        assertSame(DeviceStores.WATCH_LATER, DeviceStores.savedList(SavedListStore.WATCH_LATER))
        assertSame(DeviceStores.HEARTED_CHANNELS, DeviceStores.savedList(SavedListStore.CHANNELS))
        // The rows spell the names out (guard 9 reads them from the line), so
        // they must still be the names the lists are written under.
        assertEquals(SavedListStore.FAVORITES, DeviceStores.FAVORITES.name)
        assertEquals(SavedListStore.WATCH_LATER, DeviceStores.WATCH_LATER.name)
        assertEquals(SavedListStore.CHANNELS, DeviceStores.HEARTED_CHANNELS.name)
        assertTrue(
            "a list with no row must be refused, not opened",
            runCatching { DeviceStores.savedList("scrapbook") }.isFailure
        )
    }

    @Test
    fun theBackupRulesNameExactlyWhatTheRowsSayRides() {
        val backup = xml("backup_rules.xml")
        val extract = xml("data_extraction_rules.xml")
        val cloud = block(extract, "cloud-backup")
        val transfer = block(extract, "device-transfer")

        assertEquals("backup_rules.xml", expected { it.backedUp }, includes(backup))
        assertEquals("data_extraction_rules.xml <cloud-backup>", expected { it.backedUp }, includes(cloud))
        assertEquals("data_extraction_rules.xml <device-transfer>", expected { it.travels }, includes(transfer))
    }

    // --- plumbing ---------------------------------------------------------

    /**
     * What the include-mode rules must name for the rows a decision lets
     * ride. A rule names one file, so a per-kid row reaches only the kid
     * holding the unsuffixed name, and its file names come from the store's
     * own naming rule rather than a copy of it.
     */
    private fun expected(rides: (DeviceStores.Store) -> Boolean): Set<String> =
        DeviceStores.ALL.filter(rides).flatMap { row ->
            when (row.domain) {
                Domain.PREFS -> listOf("sharedpref|${row.name}.xml")
                Domain.FILE, Domain.DIR -> when {
                    !row.perKid -> listOf("file|${row.name}")
                    row === DeviceStores.QUEUE -> listOf("file|${QueueStore.fileIn(File(""), "").name}")
                    else -> SavedListStore.filesIn(File(""), row.name, "").toList().map { "file|${it.name}" }
                }
            }
        }.toSet()

    private fun includes(text: String): Set<String> =
        Regex("""<include\s+domain="([^"]+)"\s+path="([^"]+)"""").findAll(text)
            .map { "${it.groupValues[1]}|${it.groupValues[2]}" }.toSet()

    private fun block(text: String, tag: String): String =
        Regex("<$tag[^>]*>(.*?)</$tag>", RegexOption.DOT_MATCHES_ALL).find(text)?.groupValues?.get(1)
            ?: error("no <$tag> block in data_extraction_rules.xml")

    /** Gradle runs a module's tests from the module; an IDE may run them from the root. */
    private fun xml(name: String): String =
        listOf(File("src/main/res/xml/$name"), File("app/src/main/res/xml/$name"))
            .firstOrNull { it.isFile }?.readText()
            ?: error("cannot find $name from ${File("").absolutePath}")
}
