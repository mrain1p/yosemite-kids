package io.yosemitekids.hub

import io.yosemitekids.app.data.ConfigJson
import io.yosemitekids.app.data.ConfigMerge
import io.yosemitekids.app.data.ConfigStamp
import io.yosemitekids.app.data.SyncMeta
import io.yosemitekids.app.data.Whitelist
import java.io.File

/**
 * The hub's copy of the family config.
 *
 * Deliberately the same shape as the app's `ConfigStore`, minus everything
 * Android: no Keystore, no SharedPreferences, no kid's pending restyle to
 * overlay. What it keeps is the part that matters for correctness — the atomic
 * write, one lock held across read-merge-write, and the merge itself, taken
 * from `:core` rather than reimplemented.
 *
 * The API key is **not** stored in this document. A config arriving with one
 * has it stripped before it touches this disk, exactly as the app does — and
 * that stays true now that the hub can hold a key at all, because the key
 * lives in [HubSecrets], in a file of its own, and is overlaid back on only
 * where it is actually needed ([forPeers], [fingerprintWithKey]).
 */
class HubStore(
    internal val dataDir: File,
    /**
     * Run when this hub's copy actually moved, so devices can be told.
     *
     * Must not block: it is called with the write lock held, and the hub
     * serves on a fixed pool of four threads. [HubNudge] hands off to its
     * own worker and returns.
     */
    private val onChanged: () -> Unit = {},
    /**
     * Where the API key lives, or null on a hub that holds none — which is
     * every hub before this feature, and every test that does not care.
     *
     * Deliberately not a field of the config: see this class's own KDoc, and
     * [HubSecrets] for why the file is separate.
     */
    private val secrets: HubSecrets? = null
) {

    private val file = File(dataDir, "config.json")

    /**
     * Where the bytes of a config.json this hub could not read are kept when
     * something writes over them: a restore (see [edit]'s `overUnreadable`),
     * or a device's push, which [merge] adopts whole. A side file,
     * never a write of the document: nothing serves it, it is not in
     * `versions/` (which keeps only what parses) and it is not in a backup.
     * It exists because a file that will not parse is often one typo from
     * readable, and a repair that threw it away would destroy the only copy.
     */
    private val unreadable = File(dataDir, "config.json.unreadable")

    /**
     * This box, in the change feed a parent reads on their phone. Short and
     * stable, like a device token prefix — "the hub" is a more useful answer
     * to "who changed this?" than eight characters of hex nobody can place.
     */
    private val BY = "hub"

    /**
     * One lock across read, merge and write.
     *
     * The server answers on a thread pool, so two devices can push at the same
     * instant. An unlocked read-modify-write would interleave and lose one
     * side — the exact bug the merge exists to fix, reintroduced a layer down
     * and much harder to see. The app's `mergeIncoming` holds its lock the same
     * way and for the same reason.
     */
    private val lock = Any()

    init {
        dataDir.mkdirs()
    }

    /** The stored config, or an empty one before anything has ever been written. */
    /**
     * The last parse, and the stamp of the file it came from.
     *
     * [load] is called far more often than this file changes. The play gate
     * runs before **every two megabytes** a kid's browser fetches - that is
     * what makes a parent's pause land mid-video - so a hundred-megabyte
     * episode re-read and re-parsed the whole family document fifty times,
     * on a Celeron that was also pumping the video. `/api/state` parses it
     * twice a poll, and the crawl reads it once per channel.
     *
     * Keyed on the file's own (mtime, length) rather than on a flag, because
     * [commit] is not the only way these bytes change: a restore, a hand-edit
     * on the box, a volume rolled back underneath a running container. And
     * [commit] clears it as well rather than trusting that stamp, because
     * mtime granularity is a whole second on some filesystems, and two writes
     * of the same length inside one second is what a busy evening looks like.
     *
     * Every reader is already under [lock], so this costs one comparison.
     * `Whitelist` is immutable and every caller copies, so handing the same
     * instance out twice is safe.
     */
    private var cachedStamp: Pair<Long, Long>? = null
    private var cachedConfig: Whitelist? = null

    /**
     * Whether the bytes at a stamp parse — what [configOk] answers from.
     *
     * Kept apart from the cache above because it is read WITHOUT the lock:
     * `/health` and the console's poll ask it, and a probe that queued behind
     * a restore or a slow merge is a container healthcheck that times out on
     * a healthy box. Keyed on the same (mtime, length) stamp as the cache, so
     * a hand-edit or a rolled-back volume is still seen and the flag cannot
     * say a file is fine that has since been damaged; [load] sets it with
     * every parse it makes, and [commit] clears it.
     */
    @Volatile
    private var readable: Pair<Pair<Long, Long>, Boolean>? = null

    private fun stamp(): Pair<Long, Long> = file.lastModified() to file.length()

    fun load(): Whitelist = synchronized(lock) {
        val stamp = stamp()
        cachedConfig?.let { if (cachedStamp == stamp) return it }
        val text = raw() ?: return Whitelist(emptyList(), emptySet()).also { readable = stamp to true }
        runCatching {
            ConfigJson.fromJson(text).also { cachedConfig = it; cachedStamp = stamp; readable = stamp to true }
        }.getOrElse {
            // A file that exists but will not parse must not read as "no
            // channels, no kids, no rules" — that emptiness would be merged
            // into every device that syncs next.
            readable = stamp to false
            System.err.println("config.json will not parse; refusing to serve it as empty")
            throw it
        }
    }

    /**
     * A config.json that is there and will not parse.
     *
     * `load()` refuses to serve that file as an empty family, and every caller
     * then swallows the refusal into a plausible answer: the console draws
     * zero kids and zero channels, the crawl says "idle: no config yet", and
     * `/status` publishes a fingerprint of nothing. None of those is wrong to
     * do - a hub that cannot read its rules must not act on them - but all of
     * them are indistinguishable from a family that has not set anything up,
     * and one of them is dangerous: a parent looking at an empty console and
     * adding their channels back writes that emptiness over the file.
     *
     * The phone has had this since it was written (`ConfigStore.degraded`).
     * The hub had one line on stderr.
     */
    fun degraded(): Boolean = !configOk()

    /**
     * Whether config.json parses (or is not there yet), for `/health`, the
     * console's state and the way into every mutating route.
     *
     * Never queues behind a write. When [readable] already knows these bytes
     * it answers from that; otherwise it reads and parses them lock-free.
     * Only bad news is confirmed under the lock, once per stamp, because
     * [commit]'s last-resort write (delete, then write in place) has a moment
     * in which a reader without the lock sees half a file — and reporting
     * that moment as damage would show a parent the "cannot read its
     * settings" banner for a save that worked.
     */
    fun configOk(): Boolean {
        val at = stamp()
        readable?.let { (seen, ok) -> if (seen == at) return ok }
        val text = runCatching { if (file.exists()) file.readText() else null }.getOrNull()
        if (text.isNullOrBlank() || runCatching { ConfigJson.fromJson(text) }.isSuccess) {
            readable = at to true
            return true
        }
        return synchronized(lock) {
            val confirmed = stamp()
            val ok = raw()?.let { runCatching { ConfigJson.fromJson(it) }.isSuccess } ?: true
            readable = confirmed to ok
            ok
        }
    }

    /** The bytes on disk, exactly as they will be served. Null before the first write. */
    fun raw(): String? = synchronized(lock) {
        if (file.exists()) file.readText().takeIf { it.isNotBlank() } else null
    }

    /**
     * The bytes with the API key put back — for a **parent's** phone, and for
     * nothing else.
     *
     * `ConfigStore.rawJson` on the phone; the same job and the same shape. A
     * kid device is served [raw] instead, because it already holds the key by
     * another path and there is no reason for a credential to travel to a
     * television that did not ask.
     *
     * Built by putting the key back onto the stored JSON rather than by
     * re-serialising a parsed `Whitelist`, for the reason the sync skill's
     * sixth prohibition gives: a model round trip drops fields a newer build
     * added, including ones nested inside objects this build does know.
     */
    fun forPeers(): String? {
        val text = raw() ?: return null
        val key = secrets?.apiKey().orEmpty()
        if (key.isBlank()) return text
        return runCatching {
            val root = org.json.JSONObject(text)
            val ai = root.optJSONObject("ai") ?: org.json.JSONObject().also { root.put("ai", it) }
            ai.put("apiKey", key)
            root.toString(2)
        }.getOrDefault(text)
    }

    fun fingerprint(): String = runCatching { ConfigJson.fingerprint(load()) }.getOrDefault("")

    /**
     * The fingerprint a peer holding the same key would compute.
     *
     * Advertised beside [fingerprint], never instead of it. `hash` on
     * `/status` stays the keyless form for ever: a phone that predates this
     * has the hub recorded as keyless and compares its own keyless
     * fingerprint against it, so moving `hash` would put every older phone
     * permanently out of sync with a hub it agrees with completely.
     */
    fun fingerprintWithKey(): String = runCatching {
        val key = secrets?.apiKey().orEmpty()
        val w = load()
        ConfigJson.fingerprint(if (key.isBlank()) w else w.copy(ai = w.ai.copy(apiKey = key)))
    }.getOrDefault("")

    /** Whether this hub holds a key of its own, for `/status` and the page. */
    fun holdsKey(): Boolean = secrets?.hasKey() == true

    /**
     * The last four characters of that key, and never more.
     *
     * The most the admin page is ever shown. It answers the only question a
     * parent has once a key is set — "is this the one I pasted?" — and it is
     * the whole reason the page needs nothing else: a field that rendered the
     * value back would put a credential in a browser, in its autofill, and in
     * whatever the page is later screenshotted into.
     */
    fun keyTail(): String = secrets?.tail().orEmpty()

    fun syncHash(): String = runCatching { ConfigMerge.syncHash(load().sync) }
        .getOrDefault(ConfigMerge.syncHash(SyncMeta.EMPTY))

    fun updatedAt(): Long = runCatching {
        raw()?.let { org.json.JSONObject(it).optLong("updatedAt", 0L) } ?: 0L
    }.getOrDefault(0L)

    /** What one incoming push did — the same shape the app reports. */
    data class Outcome(
        val changed: Boolean,
        val peerBehind: Boolean,
        val hash: String,
        val syncHash: String,
        /** A restore wrote over a config.json this hub could not read. See [edit]. */
        val repaired: Boolean = false
    )

    /**
     * Merge a pushed config in. Null when the body is not a readable config, so
     * the caller answers 400 and nothing here is touched.
     *
     * [now] is the caller's clock, as it is for [edit]: it names and coalesces
     * the restore slot this push displaces. A store that read the wall clock
     * for that was a store whose coalesce no test could reach.
     */
    fun merge(incoming: String, from: String?, now: Long): Outcome? = synchronized(lock) {
        // The key this box actually holds, handed to the merge out of band
        // because it is never in the document the merge is given — this disk
        // copy has had it stripped, exactly as the phone's has.
        //
        // Without it the local side always looked keyless, so `pickKey` took
        // the incoming key unconditionally: a television that slept through a
        // rotation would wake up, push its stale key here, and the hub would
        // adopt it and hand it back round the fleet. Screening keeps working
        // throughout, so nobody looks — the symptom arrives weeks later on a
        // bill for a key that was supposed to be dead.
        val held = secrets?.apiKey().orEmpty()
        val local = raw()
        val result = ConfigMerge.merge(local, incoming, localApiKey = held)
        if (result.merged == null && !result.peerBehind) {
            // Either nothing new, or unreadable. Tell them apart the same way
            // the app does, so a malformed push is still a 400.
            if (runCatching { ConfigJson.fromJson(incoming) }.isFailure) return null
        }

        // ConfigMerge adopts the peer's document whole over local text it
        // cannot read - the push is a way out of a damaged file, as a restore
        // is - and commit's rotate keeps only what parses. So keep those
        // bytes first, exactly as edit's overUnreadable does: a phone saving
        // one setting while the console still shows the banner would
        // otherwise destroy the only copy of a hand edit one typo from
        // readable.
        val overUnreadable = result.merged != null && local != null &&
            runCatching { ConfigJson.fromJson(local) }.isFailure
        if (overUnreadable) runCatching { unreadable.writeText(local!!) }
        val beforeHash = fingerprintOf(local)
        val beforeSync = syncHashOf(local)
        result.merged?.let { commit(it, now) }
        // What the merge decided the key is — resolved by the `ai` unit's own
        // stamp, like every other field, rather than by whoever spoke last.
        // A blank never clears one (`ConfigMerge.pickKey`: a keyless peer
        // cannot be told apart from a peer that has none), so this only ever
        // learns a key or adopts a newer one.
        if (result.apiKey.isNotBlank() && result.apiKey != held) secrets?.setApiKey(result.apiKey)
        val after = load()
        val afterHash = ConfigJson.fingerprint(after)
        val afterSync = ConfigMerge.syncHash(after.sync)

        // "Changed" means the settings or the sync history moved — NOT that the
        // bytes differ. `toJson` stamps `updatedAt` at serialization time, so
        // re-pushing an identical config produces different bytes every time;
        // reporting that as a change would have the hub announce news on every
        // sweep forever and log a merge that merged nothing.
        val changed = beforeHash != afterHash || beforeSync != afterSync
        if (overUnreadable) {
            println("a push from ${from ?: "a peer"} replaced an unreadable config.json → #$afterHash; the old bytes are kept as config.json.unreadable")
        } else if (changed) {
            println("merged a push from ${from ?: "a peer"} → #$afterHash")
        }
        outcome(
            changed = changed,
            peerBehind = result.peerBehind,
            hash = afterHash,
            syncHash = afterSync
        )
    }

    private fun fingerprintOf(text: String?): String =
        text?.let { runCatching { ConfigJson.fingerprint(ConfigJson.fromJson(it)) }.getOrNull() }.orEmpty()

    private fun syncHashOf(text: String?): String =
        text?.let { runCatching { ConfigMerge.syncHash(ConfigJson.fromJson(it).sync) }.getOrNull() }.orEmpty()

    /**
     * Every write goes through here, so there is one place that strips the API
     * key and one place that writes atomically. A second write path is how the
     * next one added forgets to do both.
     *
     * [now] is the edit's own clock, the one its stamps were minted with: the
     * displaced copy's slot is named and coalesced on it. This read the wall
     * clock for a season, the one clock in the hub nothing passed in, and the
     * ring's ten-minute coalesce had no test that could reach it.
     */
    private fun commit(json: String, now: Long) {
        // The parse this is about to displace. Cleared before the write and
        // not after it, so a throw halfway through cannot leave a cache
        // describing bytes that are no longer on the disk.
        cachedConfig = null
        cachedStamp = null
        readable = null
        val safe = ConfigJson.stripSecrets(json)
        // Keep what is about to be displaced, if it is worth keeping. Here
        // rather than in the callers because this is the only write path and
        // the lock is already held — a second rotation site is how the next
        // one added forgets, the same reason the secret strip lives here.
        runCatching {
            HubVersions.rotate(
                this, raw(),
                ConfigJson.fingerprint(ConfigJson.fromJson(safe)),
                now
            )
        }
        val tmp = File(dataDir, "config.json.tmp")
        tmp.writeText(safe)
        if (!tmp.renameTo(file)) {
            // Some filesystems refuse a rename over an existing file.
            file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(safe)
                tmp.delete()
            }
        }
    }

    /**
     * Both write paths end here, so "the hub's copy moved" is decided once.
     *
     * Not in [commit]: `merge` commits on every sync because `toJson` stamps
     * `updatedAt` at serialization time, so a hook there would announce a
     * change on every poll from every device, forever. The fingerprint is
     * what actually moved or did not.
     */
    private fun outcome(
        changed: Boolean,
        peerBehind: Boolean,
        hash: String,
        syncHash: String,
        repaired: Boolean = false
    ): Outcome {
        if (changed) runCatching { onChanged() }
        return Outcome(changed = changed, peerBehind = peerBehind, hash = hash, syncHash = syncHash, repaired = repaired)
    }
    /**
     * An edit made on the hub itself, from the admin GUI.
     *
     * Stamped, like any other device's edit. An unstamped change would carry
     * no causality and lose to the first peer that synced, so a parent
     * changing something on the NAS would watch it silently revert — which
     * is worse than not offering the control at all.
     *
     * `previous` and `base` are the same document here, and that is correct
     * rather than a shortcut: unlike the phone, the hub holds no form open
     * across a co-parent's push. The read and the write happen inside one
     * lock, so there is no third version to diff against.
     */
    fun edit(
        who: String,
        now: Long,
        /** Stamps to move even though their value did not: the master heartbeat. */
        refresh: Set<String> = emptySet(),
        /**
         * The document to stamp against when config.json will not parse, and
         * the one way an edit gets past that refusal, which only a restore
         * passes (`HubVersions.apply`). Every other edit still throws on a
         * failed read: a parent's ordinary save over a file this hub cannot
         * read is an emptiness every device merges next. (A device's push is
         * the other way out, through [merge], and needs no stand-in: it brings
         * a whole document of its own.)
         *
         * A restore is the exception because it is the way out, and because it
         * brings its own content: all it needs from the live document is the
         * bookkeeping, and the most recent bookkeeping this hub can still read
         * is the stand-in this returns. The unreadable bytes are kept as
         * config.json.unreadable before anything is written, and the outcome
         * says `repaired`, so the console can say what such a restore could
         * not roll back: every unit changed after the stand-in that the
         * restored document leaves equal to it keeps the stand-in's older
         * stamp, so the devices' newer one wins - a raised limit or a lifted
         * block as well as an added channel.
         */
        overUnreadable: (() -> Whitelist)? = null,
        transform: (Whitelist) -> Whitelist
    ): Outcome = synchronized(lock) {
        // NOT an empty family on a failed read. A parent saving one setting on
        // a hub whose config.json will not parse would otherwise write an
        // empty document over it - and that emptiness is what every device
        // merges next. The refusal reaches the console as a 503; the phone
        // refuses its own writes for the same reason (ConfigStore.degraded).
        val read = runCatching { load() }
        val repairing = read.isFailure
        val current = read.getOrElse { failure ->
            val standIn = overUnreadable ?: throw failure
            runCatching { raw() }.getOrNull()?.let { bytes -> runCatching { unreadable.writeText(bytes) } }
            standIn()
        }
        val beforeHash = ConfigJson.fingerprint(current)
        val beforeSync = ConfigMerge.syncHash(current.sync)

        val stamped = ConfigStamp.stamped(current, current, transform(current), now, who, BY, refresh = refresh)
        commit(ConfigJson.toJson(stamped.config), now)

        val after = load()
        val afterHash = ConfigJson.fingerprint(after)
        val afterSync = ConfigMerge.syncHash(after.sync)
        // A repair always counts as a change, even when the stand-in and the
        // result hash alike: what every device last heard from here was a
        // file nobody could read, so each of them is due a round.
        val changed = repairing || beforeHash != afterHash || beforeSync != afterSync
        if (repairing) {
            println("restored over an unreadable config.json by $who → #$afterHash; the old bytes are kept as config.json.unreadable")
        } else if (changed) {
            println("edited on the hub by $who → #$afterHash")
        }
        outcome(changed, peerBehind = changed, hash = afterHash, syncHash = afterSync, repaired = repairing)
    }

    /**
     * Set, replace or (with a blank) clear the AI key from the admin page.
     *
     * Two writes, and the second one is the whole subtlety. The key goes to
     * [HubSecrets]; then the `ai` unit's stamp is moved through [edit]'s
     * refresh set, because `ConfigMerge.pickKey` resolves the key by that
     * stamp. Without it a rotation done here and a stale peer still holding
     * the old key is a **tie**, and a tie is broken lexicographically — so
     * roughly half of all rotations would quietly lose to the key they
     * replaced, on the box the parent typed the new one into.
     *
     * The stamp moves and no value in the document does, which is exactly what
     * `refresh` exists for. Nothing derived from the key reaches `sync.log`:
     * the refresh mints no change line, and the `Change` record has no value
     * field to leak one into.
     */
    fun setApiKey(key: String, who: String, now: Long): Outcome {
        secrets?.setApiKey(key)
        return edit(who, now, refresh = setOf(ConfigStamp.AI)) { it }
    }

    // There is deliberately no adopt()/replace() here.
    //
    // An unstamped whole-file write is the primitive a future session
    // implementing "restore" or "import" will reach for, and it is wrong for
    // both: a document written without stamps carries no causality, so the
    // first peer to sync discards it. Restores go through edit(), which
    // stamps — including the one restore allowed over an unreadable file
    // (overUnreadable), which is still a stamped edit, against the newest
    // bookkeeping this hub can read. See HubVersions.
}
