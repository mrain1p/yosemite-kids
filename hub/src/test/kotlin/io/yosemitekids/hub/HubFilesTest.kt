package io.yosemitekids.hub

import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.data.UsageLedger
import io.yosemitekids.app.data.WhitelistEntry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

/**
 * Every file in `/data` is written through AtomicWrite (guard 107), and the
 * two that hold credentials keep a damaged copy instead of writing over it.
 *
 * The second half closes a real loss. `docs/HUB.md` tells a locked-out parent
 * to hand-edit `devices.json`; one stray comma made the next read an empty
 * document, and the boot's `adminToken()` then wrote a fresh `{admin}` over
 * it - every enrolment, the password and the self token gone, the master
 * re-elected.
 */
class HubFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val T = 1_780_000_000_000L

    private fun temps(dir: File): List<String> =
        dir.walk().filter { it.isFile && it.name.endsWith(".tmp") }.map { it.path }.toList()

    @Test
    fun noHubStoreLeavesATempFileBehind() {
        val dir = tmp.newFolder("data")

        val tokens = HubTokens(dir)
        val admin = tokens.adminToken(null)
        val code = tokens.startEnrolment("Living Room TV", T)!!
        val device = tokens.approve(code, T).getOrThrow()

        val browsers = HubBrowsers(dir)
        val claimCode = browsers.mint("k1", T)!!
        val claimed = browsers.claim(claimCode, T + 1).getOrThrow()

        val history = HubKidHistory(dir) { T }
        assertTrue(history.save("k1", "https://youtube.com/watch?v=a", 30_000, 600_000))

        val searches = HubKidSearches(dir)
        searches.add("k1", "trains")

        val usage = HubUsage(dir, now = { T })
        val ledger = UsageLedger.withOwn(UsageLedger.Ledger.EMPTY, "k1", "2026-05-28", "tv", 20)
        assertTrue(usage.merge(UsageLedger.toJson(ledger), "tv") > 0)

        val secrets = HubSecrets(dir)
        secrets.setApiKey("sk-test-1234")

        val store = HubStore(dir, secrets = secrets)
        val ch = WhitelistEntry("UC1", "https://youtube.com/channel/UC1", "SciShow Kids", SourceKind.CHANNEL)
        store.edit("The hub", T) { it.copy(sources = listOf(ch)) }
        store.edit("The hub", T + HubVersions.COALESCE_MS * 2) { it.copy(sources = emptyList()) }

        assertEquals(emptyList<String>(), temps(dir))
        // And each store reads back what it wrote, or the assertion above
        // passes on a tree where nothing was written at all.
        val reread = HubTokens(dir)
        assertEquals(admin, reread.adminToken(null))
        assertTrue(reread.isEnrolled(device))
        assertEquals("k1", HubBrowsers(dir).watching(claimed.token, T + 2)?.browser?.kid)
        assertEquals(30_000L, HubKidHistory(dir) { T }.resumeMs("k1", "https://youtube.com/watch?v=a"))
        assertEquals(listOf("trains"), HubKidSearches(dir).recent("k1"))
        assertEquals(20, HubUsage(dir, now = { T }).minutesFor("k1", "2026-05-28"))
        assertEquals("sk-test-1234", HubSecrets(dir).apiKey())
        assertEquals(emptyList<String>(), HubStore(dir).load().sources.map { it.id })
        assertTrue("the second edit displaced a version", File(dir, "versions").listFiles()!!.isNotEmpty())
    }

    @Test
    fun aHandEditThatBreaksDevicesJsonIsKeptNotLost() {
        val dir = tmp.newFolder("data")
        val tokens = HubTokens(dir)
        tokens.adminToken(null)
        val device = tokens.approve(tokens.startEnrolment("TV", T)!!, T).getOrThrow()
        val file = File(dir, "devices.json")
        // The edit HUB.md's recovery step invites, one comma too many: the
        // whole document no longer parses.
        val edited = file.readText().replaceFirst("{", "{,")
        file.writeText(edited)

        val minted = HubTokens(dir).adminToken(null)

        assertEquals(
            "the damaged bytes are kept exactly, for the parent to fix and move back",
            edited, File(dir, "devices.json.unreadable").readText()
        )
        assertEquals(minted, JSONObject(file.readText()).optString("admin"))
        // The edited file still holds the enrolment it had; the fresh one does
        // not, which is why the copy matters.
        assertTrue(edited.contains(device.value))
        assertFalse(HubTokens(dir).isEnrolled(device))
    }

    @Test
    fun aDamagedBrowsersJsonIsKeptToo() {
        val dir = tmp.newFolder("data")
        val file = File(dir, "browsers.json")
        file.writeText("{\"browsers\":[")

        HubBrowsers(dir).mint("k1", T)

        assertEquals("{\"browsers\":[", File(dir, "browsers.json.unreadable").readText())
        assertEquals(1, HubBrowsers(dir).pending(T + 1).size)
    }

    @Test
    fun aReadableFileIsNeverCopiedAside() {
        val dir = tmp.newFolder("data")
        val tokens = HubTokens(dir)
        tokens.adminToken(null)
        tokens.startEnrolment("TV", T)
        HubBrowsers(dir).mint("k1", T)
        HubBrowsers(dir).mint("k2", T)
        assertFalse(File(dir, "devices.json.unreadable").exists())
        assertFalse(File(dir, "browsers.json.unreadable").exists())
    }

    @Test
    fun clearingTheKeyTakesATempFileAWriteLeftBehind() {
        // A write a stop cut off before its move leaves the key in
        // secrets.json.tmp, and a clear that deleted only secrets.json left it
        // on the volume.
        val dir = tmp.newFolder("data")
        val secrets = HubSecrets(dir)
        secrets.setApiKey("sk-test-1234")
        File(dir, "secrets.json.tmp").writeText("{\"aiApiKey\":\"sk-test-5678\"}")
        secrets.setApiKey("")
        assertEquals("", secrets.apiKey())
        assertEquals(emptyList<String>(), temps(dir))
    }

    @Test
    fun theKeyFileIsOwnerOnlyWhereTheVolumeCanSaySo() {
        val dir = tmp.newFolder("data")
        assumeTrue(
            "needs a filesystem with POSIX permissions",
            Files.getFileStore(dir.toPath()).supportsFileAttributeView("posix")
        )
        HubSecrets(dir).setApiKey("sk-test-1234")
        assertEquals(
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            Files.getPosixFilePermissions(File(dir, "secrets.json").toPath())
        )
        assertFalse(File(dir, "secrets.json.tmp").exists())
    }
}
