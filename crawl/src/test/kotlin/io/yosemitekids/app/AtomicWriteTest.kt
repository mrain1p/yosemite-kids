package io.yosemitekids.app

import io.yosemitekids.app.data.moveOver
import io.yosemitekids.app.data.writeAtomically
import org.junit.Assert.assertArrayEquals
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
 * The one way a file is written whole (guard 107), and the two things it
 * gained when every store moved onto it: a hook on the temp file before it
 * takes the name, and keeping bytes a store cannot parse instead of writing
 * over them.
 */
class AtomicWriteTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun target(text: String? = null): File =
        File(tmp.root, "x.json").also { f -> text?.let { f.writeAtomically(it) } }

    private fun leftovers(): List<String> =
        tmp.root.listFiles()!!.map { it.name }.filter { it.endsWith(".tmp") }

    @Test
    fun theBytesOnDiskAreExactlyTheTextInUtf8() {
        // Every store moved here from writeText, which writes UTF-8; a store
        // keeps its bytes only if this does too.
        val text = "é — ✓ {\"a\":1}"
        val f = target(text)
        assertArrayEquals(text.toByteArray(Charsets.UTF_8), f.readBytes())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun beforeReplaceSeesTheSyncedTempWhileTheOldDocumentStands() {
        val f = target("old")
        var seen = ""
        f.writeAtomically("new") {
            seen = "${it.name}|${it.readText()}|${f.readText()}"
        }
        assertEquals("x.json.tmp|new|old", seen)
        assertEquals("new", f.readText())
    }

    @Test
    fun aHookThatThrowsLeavesTheOldDocument() {
        val f = target("old")
        val result = runCatching { f.writeAtomically("new") { error("cannot narrow it") } }
        assertTrue(result.isFailure)
        assertEquals("old", f.readText())
    }

    @Test
    fun moveOverReplacesTheTargetAndLeavesNoSource() {
        val a = File(tmp.root, "a.part").apply { writeAtomically("whole") }
        val b = target("older")
        a.moveOver(b)
        assertEquals("whole", b.readText())
        assertFalse(a.exists())
    }

    @Test
    fun damagedBytesAreKeptOnlyWhenThePredicateSaysSo() {
        val damaged: (String) -> Boolean = { !it.trimStart().startsWith("{") }
        val kept = File(tmp.root, "x.json.unreadable")

        val f = target("garbage")
        f.writeAtomically("{\"a\":1}", keepUnreadable = damaged)
        assertEquals("the write that displaces damage keeps it", "garbage", kept.readText())
        assertEquals("{\"a\":1}", f.readText())

        // Readable bytes are never copied aside: the kept copy is still the
        // damage, not the document that replaced it.
        f.writeAtomically("{\"a\":2}", keepUnreadable = damaged)
        assertEquals("garbage", kept.readText())

        // A blank file is absent, not damaged.
        kept.delete()
        val blank = File(tmp.root, "y.json").apply { writeAtomically("  ") }
        blank.writeAtomically("{}", keepUnreadable = damaged)
        assertFalse(File(tmp.root, "y.json.unreadable").exists())
        // Nor is a file that is not there.
        File(tmp.root, "z.json").writeAtomically("{}", keepUnreadable = damaged)
        assertFalse(File(tmp.root, "z.json.unreadable").exists())
    }

    @Test
    fun ownerOnlyPermissionsSurviveTheMove() {
        assumeTrue(
            "needs a filesystem with POSIX permissions",
            Files.getFileStore(tmp.root.toPath()).supportsFileAttributeView("posix")
        )
        val ownerOnly = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
        val f = target()
        f.writeAtomically("secret") { Files.setPosixFilePermissions(it.toPath(), ownerOnly) }
        assertEquals(ownerOnly, Files.getPosixFilePermissions(f.toPath()))
    }
}
