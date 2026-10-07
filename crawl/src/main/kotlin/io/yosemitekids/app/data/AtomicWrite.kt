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
 * **The one way any file in the product is written whole** (guard 107). For a
 * season this sat beside twelve stores that each hand-rolled temp-and-rename
 * with no fsync — seven of them deleting the target before a second rename
 * with nothing behind it — and used by the index alone.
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
 * owner looking at the volume can see what the last attempt held.
 *
 * @param keepUnreadable for a store whose reader turns bytes it cannot parse
 *   into an empty document: answers whether the bytes on disk are that. When
 *   it says yes, they are copied to `<name>.unreadable` before this write
 *   replaces them, because the next write after a lenient read is exactly
 *   what would destroy a hand edit one comma from readable. A blank file is
 *   absent, never damaged. Each new episode of damage replaces the last copy.
 * @param beforeReplace runs on the synced temp file before it takes the
 *   target's name (owner-only permissions, say), so the document is never
 *   briefly something else under its real name. A throw aborts the write and
 *   leaves the old document in place.
 */
fun File.writeAtomically(
    text: String,
    keepUnreadable: ((String) -> Boolean)? = null,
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
    val tmp = File(parentFile, "$name.tmp")
    java.io.FileOutputStream(tmp).use { out ->
        out.write(text.toByteArray(Charsets.UTF_8))
        out.flush()
        // The bytes, not just the name: a rename that lands before the data
        // does is how a power cut turns an atomic write into an empty file.
        runCatching { out.fd.sync() }
    }
    beforeReplace(tmp)
    tmp.moveOver(this)
}

/**
 * Move this file, already written whole, over [target] in one directory
 * operation: a finished download's `.part`, or the index's quarantine of a
 * file it cannot parse. Throws when the move cannot be made, and never
 * deletes [target] first.
 *
 * `ATOMIC_MOVE` is what says "entirely old or entirely new" on the
 * filesystems that can promise it; where it cannot be promised the plain
 * replace is still a single directory operation and is what every store here
 * used before this existed. `java.nio.file` is on every device the app
 * supports (minSdk 26), and the index has moved its files this way on devices
 * and on the NAS since 1.12.0.
 */
fun File.moveOver(target: File) {
    runCatching {
        java.nio.file.Files.move(
            toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            java.nio.file.StandardCopyOption.ATOMIC_MOVE
        )
    }.getOrElse {
        // Some filesystems cannot promise an atomic move across the same
        // directory (and Android's older ones refuse the option outright).
        // A plain replace is still one directory operation.
        java.nio.file.Files.move(
            toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING
        )
    }
}
