package io.yosemitekids.app.data

import org.json.JSONObject
import java.io.File

/**
 * `config.json` on disk, for both faces: the one core under the app's
 * `ConfigStore` and the hub's `HubStore` (guard 108).
 *
 * The two stores were written as the same shape and kept that way by hand,
 * and the copies drifted. The device refused a payload that was not a config
 * by one test and the hub by another. A blank file was "exists but does not
 * parse" on a device and absent on the hub. Only one hub path kept the bytes
 * of a file that would not parse before writing over them. And a device
 * called a merge news whenever the bytes differed, so a re-push of identical
 * rules - which always differ, because `ConfigJson.toJson` stamps
 * `updatedAt` as it serializes - redrew every screen and rewrote every
 * kid's mirror, where the hub compared fingerprints. Both now read
 * [Merge.changed], which is the hub's rule.
 *
 * **What is shared here**, because any difference in it is one of those bugs:
 * - the store's own lock, held across read, merge and write ([lock] is the
 *   caller's, so its other reads serialize with these);
 * - one raw read, in which a blank file is absent, never damaged ([raw]);
 * - the one write: the API key stripped, bytes that will not parse kept as
 *   `config.json.unreadable`, then written whole through AtomicWrite, with a
 *   hook that runs under the lock before the move ([commit]);
 * - the merge, with one rule for "not a config" (the caller answers 400) and
 *   one meaning of "moved" ([merge], [moved]);
 * - `updatedAt`, peeked without a full parse.
 *
 * **What each face keeps**, because it differs on purpose: a TV keeps
 * playing on the last rules it could read, while a console must not save
 * over a file it cannot read. So a device keeps its last good copy and
 * `degraded`, the Keystore that holds the key, and a kid's un-adopted
 * restyle laid over every read; the hub keeps its parse cache and lock-free
 * `configOk` memo, its version ring (hung on [commit]'s hook), the 503 that
 * refuses a save over a damaged file, and `HubSecrets`.
 *
 * In `:crawl` rather than `:core` because it touches the disk, and `:core`
 * has none.
 */
class ConfigFile(
    val file: File,
    /** The store's own lock. Reentrant, so a store may already hold it. */
    private val lock: Any
) {

    /** The bytes on disk, or null when there are none. A blank file is absent, not damaged. */
    fun raw(): String? = synchronized(lock) {
        if (file.isFile) file.readText().takeIf { it.isNotBlank() } else null
    }

    /**
     * The one write of this file, on both faces. Returns the bytes written.
     *
     * The key is stripped surgically rather than by re-serializing, so a
     * field a newer build knows and this one does not survives the write.
     * Bytes on disk that will not parse are copied to `config.json.unreadable`
     * first: whatever displaces them - a device's save on its last good copy,
     * a push adopted whole, a restore - would otherwise destroy the only copy
     * of a hand edit one typo from readable.
     *
     * [beforeReplace] is handed what is about to be displaced (null for no
     * file) and what replaces it, under the lock and before the write; a
     * throw aborts the write. The hub clears its parse cache and rotates its
     * version ring there, so neither can describe bytes that are not on disk.
     */
    fun commit(json: String, beforeReplace: ((displaced: String?, safe: String) -> Unit)? = null): String =
        synchronized(lock) {
            val safe = ConfigJson.stripSecrets(json)
            beforeReplace?.invoke(raw(), safe)
            file.writeAtomically(safe, keepUnreadable = { isDamaged(it) })
            safe
        }

    /** What one incoming push did, decided inside the lock so it cannot describe another write. */
    data class Merge(
        val result: ConfigMerge.Result,
        /** What the merge read, parsed: null for no file, or for one that would not parse. */
        val before: Whitelist?,
        /** What is on disk afterwards: the merged document, or [before] when nothing was written. */
        val after: Whitelist,
        /** The bytes read would not parse, the peer's document replaced them, and they were kept aside. */
        val repaired: Boolean,
        /** The rules or the stamps moved ([moved]). Bytes that differ only in `updatedAt` are written but are not this. */
        val changed: Boolean
    )

    /**
     * Merge a pushed config in: read, merge and write under the one lock.
     * Null when [incoming] is not a config, and then nothing is touched.
     *
     * [localApiKey] is the key the store holds outside this file, which the
     * merge must be told or a peer holding a stale key undoes a rotation
     * (the sync skill's §4a). What the merge decided the key is comes back
     * in `result.apiKey`, for the store to keep where it keeps keys.
     *
     * The merged document is parsed before it is written, so a result this
     * build cannot read never replaces one it can - the order a device always
     * had, now the hub's too.
     */
    fun merge(
        incoming: String,
        localApiKey: String,
        beforeReplace: ((displaced: String?, safe: String) -> Unit)? = null
    ): Merge? = synchronized(lock) {
        val raw = raw()
        val result = ConfigMerge.merge(raw, incoming, localApiKey = localApiKey)
        // The one "not a config" rule. A merge that changed nothing and had
        // nothing to say is either a no-op or an unreadable body; only the
        // body's own parse tells those apart.
        if (result.merged == null && !result.peerBehind && result.collisions.isEmpty() &&
            runCatching { ConfigJson.fromJson(incoming) }.isFailure
        ) return null
        val before = raw?.let { runCatching { ConfigJson.fromJson(it) }.getOrNull() }
        val merged = result.merged
        val after = if (merged == null) before ?: Whitelist(emptyList(), emptySet()) else {
            val parsed = ConfigJson.fromJson(merged)
            commit(merged, beforeReplace)
            parsed
        }
        Merge(
            result = result,
            before = before,
            after = after,
            repaired = merged != null && raw != null && before == null,
            changed = moved(before, after)
        )
    }

    /** When this file's document was serialized, read without a full parse. 0 for none. */
    fun updatedAt(): Long = runCatching {
        raw()?.let { JSONObject(it).optLong("updatedAt", 0L) } ?: 0L
    }.getOrDefault(0L)

    companion object {
        /** Bytes that are there and will not parse. A blank file is absent, never damaged. */
        fun isDamaged(text: String?): Boolean =
            !text.isNullOrBlank() && runCatching { ConfigJson.fromJson(text) }.isFailure

        /**
         * Whether a document moved: its keyless fingerprint (the rules) or its
         * `syncHash` (the stamps and tombstones) differ. Never the bytes:
         * `toJson` stamps `updatedAt` as it serializes, so two copies of the
         * same rules are different bytes every time, and a store that called
         * that news announced a change on every sweep from every peer. The
         * change log is in neither hash - a line arrives with the stamp that
         * minted it - so a merge that brought only log lines writes them and
         * is not news. Nothing (no file, or one that would not parse) to a
         * document is a move.
         */
        fun moved(before: Whitelist?, after: Whitelist?): Boolean = hashes(before) != hashes(after)

        private fun hashes(w: Whitelist?): Pair<String, String>? =
            w?.let { ConfigJson.fingerprint(it, includeSecrets = false) to ConfigMerge.syncHash(it.sync) }
    }
}
