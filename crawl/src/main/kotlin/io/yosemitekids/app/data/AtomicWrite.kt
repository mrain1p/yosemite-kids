package io.yosemitekids.app.data

import java.io.File

/**
 * Write [text] to this file so that a reader never sees half of it.
 *
 * Every store in this product keeps its state as one document, and a plain
 * `writeText` truncates before it writes: a crash, a power cut or a container
 * stopped mid-write leaves a file that parses as nothing. What follows is
 * worse than the loss, because the readers are lenient by design — a torn
 * `config.json` reads as a family with no children, a torn source index reads
 * as a channel never crawled — so the damage arrives as *plausible emptiness*
 * rather than as an error somebody would chase.
 *
 * **The one way a document is written whole** (guard 107): every file a
 * store reads back. For a season this sat beside twelve stores that each
 * hand-rolled temp-and-rename with no fsync - seven of them deleting the
 * target before a second rename with nothing behind it - and used by the
 * index alone. Streamed media is outside it: a downloaded video's `.part`
 * comes in through [moveOver], but a thumbnail, a subtitle file and the
 * update APK are streamed to their own names, and a torn one is a broken
 * picture or a failed install, never a document read as empty.
 *
 * Sibling temp file, flushed to the platter, then moved over the target (see
 * [moveOver]): the move is the atomic step, so the file is either entirely
 * the old document or entirely the new one.
 *
 * Deliberately **not** a delete-then-rename fallback, which seven stores grew
 * independently: if the second rename also fails, the delete has already
 * taken the only good copy, and the next read is the plausible emptiness
 * above. A write that cannot complete throws and leaves the old document.
 *
 * The temp file is left behind on a failed write rather than cleaned up, so an
 * owner looking at the volume can see what the last attempt held - unless
 * [keepTempOnFailure] is false, for a store whose bytes must not outlive the
 * write that failed (the hub's key file).
 *
 * @param keepUnreadable for a store whose reader turns bytes it cannot parse
 *   into an empty document: answers whether the bytes on disk are that. When
 *   it says yes, they are copied to `<name>.unreadable` before this write
 *   replaces them, because the next write after a lenient read is exactly
 *   what would destroy a hand edit one comma from readable. A blank file is
 *   absent, never damaged. Each new episode of damage replaces the last copy.
 * @param keepTempOnFailure false deletes the temp file when the write throws.
 *   A credential left in `<name>.tmp` survives the parent clearing it, since
 *   a clear deletes only the document ([deleteWithTemp] takes both).
 * @param beforeReplace runs on the synced temp file before it takes the
 *   target's name (owner-only permissions, say), so the document is never
 *   briefly something else under its real name. A throw aborts the write and
 *   leaves the old document in place.
 */
fun File.writeAtomically(
    text: String,
    keepUnreadable: ((String) -> Boolean)? = null,
    keepTempOnFailure: Boolean = true,
    beforeReplace: (File) -> Unit = {}
) {
    parentFile?.mkdirs()
    if (keepUnreadable != null && isFile) {
        val current = runCatching { readText() }.getOrNull()
        // Not caught: a copy that cannot be kept must not let the write go on
        // and destroy the only one.
        if (current != null && current.isNotBlank() && keepUnreadable(current)) {
            File(parentFile, "$name.unreadable").writeAtomically(current)
        }
    }
    val tmp = tempOf(this)
    try {
        java.io.FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
            // The bytes, not just the name: a rename that lands before the data
            // does is how a power cut turns an atomic write into an empty file.
            runCatching { out.fd.sync() }
        }
        beforeReplace(tmp)
        tmp.moveOver(this)
    } catch (e: Throwable) {
        if (!keepTempOnFailure) tmp.delete()
        throw e
    }
}

/**
 * Delete this file and the temp sibling a write of it may have left (a move
 * that failed, or a process stopped between the write and the move). For a
 * store whose bytes must not outlive a clear: the hub's key file.
 */
fun File.deleteWithTemp(): Boolean {
    tempOf(this).delete()
    return delete()
}

/** The one name a write's temp file has, so a clear can find what a write left. */
private fun tempOf(f: File) = File(f.parentFile, "${f.name}.tmp")

/**
 * Move this file, already written whole, over [target]: a finished
 * download's `.part`, the index's quarantine of a file it cannot parse, or
 * [writeAtomically]'s temp file. Throws when the move cannot be made, and
 * then [target] is what it was.
 *
 * `ATOMIC_MOVE` is one rename, which says "entirely old or entirely new" on
 * the filesystems that can promise it. `java.nio.file` is on every device the
 * app supports (minSdk 26), and the index has moved its files this way on
 * devices and on the NAS since 1.12.0.
 *
 * Where the volume refuses it (some network mounts will not rename over a
 * file that exists), the old document is first renamed aside to
 * `<name>.old`, the new one takes the name, and the aside copy is deleted;
 * if the new one cannot take the name, the old one is renamed back before
 * this throws. Not the JDK's own non-atomic replace: `Files.move` with
 * `REPLACE_EXISTING` alone deletes the target and then renames, on the JVM
 * and on Android, so a rename that failed after it left no document at all.
 * On such a volume the replace is two steps, and a crash between them leaves
 * the old document as `<name>.old` rather than under its name - recoverable
 * by hand, never deleted.
 */
fun File.moveOver(target: File) = moveOver(target) { from, to, atomic ->
    if (atomic) {
        java.nio.file.Files.move(
            from.toPath(), to.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE
        )
    } else {
        // No REPLACE_EXISTING: every call below has made sure [to] is not
        // there, so this is a plain rename and can delete nothing.
        java.nio.file.Files.move(from.toPath(), to.toPath())
    }
}

/** [moveOver] with the filesystem passed in, so a test can be a volume that refuses. */
internal fun File.moveOver(target: File, move: (from: File, to: File, atomic: Boolean) -> Unit) {
    val refused = runCatching { move(this, target, true) }.exceptionOrNull() ?: return
    try {
        if (!target.exists()) {
            move(this, target, false)
            return
        }
        val aside = File(target.parentFile, "${target.name}.old")
        aside.delete()
        move(target, aside, false)
        try {
            move(this, target, false)
        } catch (e: Throwable) {
            // Best effort: if this fails too, the old document is still
            // whole under `<name>.old`, never gone.
            runCatching { move(aside, target, false) }
            throw e
        }
        aside.delete()
    } catch (e: Throwable) {
        e.addSuppressed(refused)
        throw e
    }
}
