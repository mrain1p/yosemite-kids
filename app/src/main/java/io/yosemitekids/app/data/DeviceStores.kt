package io.yosemitekids.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import java.io.File

/**
 * Every store this device keeps, and three decisions about each: is there one
 * per kid, does it ride Google backup, and does it travel in a
 * device-to-device transfer.
 *
 * ### Why a registry, and why a door
 *
 * `backup_rules.xml` was the only record of what a backup carries. It named
 * ten paths while the app opened about forty stores, and nothing said whether
 * a store it left out had been left out on purpose: a sibling's limits, every
 * kid's watch later and hearted channels, and the kid-to-store map were all
 * missing, and nobody had decided that. Here every prefs file and every path
 * under `filesDir` is a row with its decisions and one sentence of why. The
 * rows are also the only way in: `getSharedPreferences`,
 * `EncryptedSharedPreferences.create`, `openFileOutput` and `filesDir` appear
 * in the code of no other file in the app (guard 9). A new store cannot be
 * opened without someone writing down what a backup does with it.
 *
 * ### What the decisions mean
 *
 * [Store.backedUp] is what `backup_rules.xml` and `data_extraction_rules.xml`'s
 * `<cloud-backup>` carry. [Store.travels] is what `<device-transfer>` carries,
 * which rules a transfer from a phone on API 31 or newer; from API 30 or older
 * a transfer follows `backup_rules.xml`, so it is [Store.backedUp] there. No
 * row differs between the two today.
 *
 * The XML is written from these rows, block by block ([rules]), and guard 9
 * fails the gate when a block says anything else. Its shape is forced by the
 * backup grammar, which has no wildcard:
 *
 * - **Prefs ride by default.** A kid's prefs file is `<name>_<id>.xml`, and a
 *   prefs file cannot live in a folder (`getSharedPreferences` refuses a
 *   path), so the one rule that reaches a sibling's file is the whole prefs
 *   domain (`path="."`), followed by an exclude naming each per-device prefs
 *   file whose decision is no. So a per-kid prefs row cannot be left out
 *   (guard 9), and a prefs file with no row would ride: hence a row for every
 *   one, a library's included.
 * - **Files stay include-mode.** A rule names one file or folder. Every kid's
 *   saved lists live in [LISTS], one folder one rule carries; Up next stays at
 *   the root on purpose and so cannot be carried ([QUEUE]).
 *
 * ### What needs no row
 *
 * `cacheDir` and `noBackupFilesDir` never ride, so a cache there needs no
 * decision. A library's files under `filesDir` (ProfileInstaller's markers)
 * never ride either, because the files domain is include-mode. A kid's list
 * left at the files root by a build before [LISTS] needs none: the next open
 * moves it ([adoptLegacyList]), and no rule names it, bar the first kid's
 * Favorites ([LEGACY_FAVORITES]), which an old backup may still bring back.
 * A write's own temp file (`<name>.tmp`, and `<name>.old` on a volume that
 * refuses an atomic rename, see `AtomicWrite`) needs none: it lives for the
 * length of one write, and the files domain is include-mode. Bytes a write
 * sets aside to keep (`config.json.unreadable`) are a row.
 *
 * Each row's first line is written in one shape on purpose: guard 9 reads
 * the decisions from that line alone.
 */
object DeviceStores {

    enum class Domain { PREFS, FILE, DIR }

    class Store internal constructor(
        val name: String,
        val domain: Domain,
        val perKid: Boolean,
        val backedUp: Boolean,
        val travels: Boolean,
        val why: String,
    ) {
        /**
         * This prefs file. [suffix] is a kid's store suffix from
         * [ProfileNamespace], and only a per-kid row takes one. Reading it
         * touches the disk the first time, so call it off the main thread
         * wherever the store's own KDoc says so.
         */
        fun prefs(context: Context, suffix: String = ""): SharedPreferences {
            check(domain == Domain.PREFS) { "$name is not a prefs store" }
            check(perKid || suffix.isEmpty()) { "$name is one per device, not one per kid" }
            return context.applicationContext.getSharedPreferences(name + suffix, Context.MODE_PRIVATE)
        }

        /**
         * This prefs file, Keystore-encrypted at rest. A Keystore round trip,
         * and it can throw on a wedged Keystore: the caller decides the
         * fallback ([SecretStore] keeps a plain twin with its own row).
         */
        fun encryptedPrefs(context: Context): SharedPreferences {
            check(domain == Domain.PREFS && !perKid) { "$name is not a per-device prefs store" }
            return EncryptedSharedPreferences.create(
                name,
                MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
                context.applicationContext,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }

        /**
         * This file or folder under `filesDir`. Not created here: each caller
         * keeps the `mkdirs` it always had, so opening a row is no disk work
         * beyond what `filesDir` itself does.
         */
        fun file(context: Context): File {
            check(domain != Domain.PREFS && !perKid) { "$name is not one file or folder" }
            return File(context.applicationContext.filesDir, name)
        }

        /**
         * The folder a per-kid family of files lives in, each named with the
         * kid's suffix inside it: the row's own folder for a [Domain.DIR] row
         * ([LISTS]), the files root for a [Domain.FILE] one ([QUEUE]).
         */
        fun folder(context: Context): File {
            check(domain != Domain.PREFS && perKid) { "$name is not a per-kid file or folder" }
            val root = context.applicationContext.filesDir
            return if (domain == Domain.DIR) File(root, name) else root
        }
    }

    /** Declared before the first row, which adds itself to it. */
    private val rows = mutableListOf<Store>()

    private fun store(
        name: String,
        domain: Domain,
        perKid: Boolean,
        backedUp: Boolean,
        travels: Boolean,
        why: String,
    ): Store = Store(name, domain, perKid, backedUp, travels, why).also { rows += it }

    /** Every row, in the order written here. */
    val ALL: List<Store> get() = rows

    // --- prefs, one per device -------------------------------------------

    val SETTINGS = store("settings", Domain.PREFS, perKid = false, backedUp = true, travels = true,
        why = "The parent PIN. A restored phone without it would open the parent settings to whoever picks it up.")

    val PROFILE_NS = store("profile_ns", Domain.PREFS, perKid = false, backedUp = true, travels = true,
        why = "Which kid owns which suffixed store. It rides with the stores it names: left behind, the first " +
            "kid listed after a restore would inherit the unsuffixed stores, whoever owned them before.")

    val PLAYER = store("player", Domain.PREFS, perKid = false, backedUp = true, travels = true,
        why = "Whether captions are on: a choice made once, which a restored device keeps.")

    val DOWNLOAD_QUALITY = store("downloads", Domain.PREFS, perKid = false, backedUp = true, travels = true,
        why = "The parent's quality cap for downloads (max_height): a parent's choice, which a restored device keeps.")

    val PAIRING = store("pairing", Domain.PREFS, perKid = false, backedUp = true, travels = true,
        why = "This device's role, name and token, every peer's token and the hub enrolment: what lets a " +
            "restored phone keep its TVs and its hub without pairing again. The cost is open for the owner to " +
            "decide (ROADMAP 10.13): two live phones restored from one backup are one identity, so both claim " +
            "the master slot and share one set of device rules and pause, and the peers' bearer tokens sit in " +
            "a Google backup.")

    val SECRETS = store("secrets", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "The AI provider's API key, Keystore-encrypted: a credential with a balance, kept on the " +
            "install it was typed into (guard 9).")

    val SECRETS_PLAIN = store("secrets_plain", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "The same key stored plainly when the Keystore is wedged, which makes it the worse of the two " +
            "to ship (guard 9).")

    val GUESS_LOCK = store("guess_lock", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "Wrong guesses at the picker and the PIN gate. A lockout belongs to this install, and a " +
            "restored phone forgives everyone.")

    val HUB_CATALOGUE = store("hub_catalogue", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "This phone's opt-in to screen the hub's catalogue, and what it spent. It spends the AI " +
            "balance on a timer, so a restored phone, which has no key, is turned on again by a parent.")

    val ACTIVE_PROFILE = store("active_profile", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "Which kid this device is showing now. A restored device asks who is watching.")

    val PROFILE_LOOKS = store("profile_looks", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "A kid's restyle waiting for the parent's phone to adopt it. It travels by GET /looks, and " +
            "once adopted it is in config.json.")

    val SOURCE_CACHE = store("source_cache", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "The last home tiles, for an instant first paint. They rebuild from the network.")

    val SOURCE_FIRST_SEEN = store("source_first_seen", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "When this device first saw each channel: a different fact on each device, and its first run " +
            "seeds a baseline, so leaving it out cannot flood Just added.")

    val SYNC_NOTICES = store("sync_notices", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "This phone's record of merges that went against it: one device's own UI state.")

    val UPDATER = store("updater", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "This install's update checks and the build it was offered.")

    val DIAG = store("diag", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "The diagnostics ring: what went wrong on this install.")

    val BACKUP_STAMP = store("backup", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "When this phone last exported a backup file. It is about this phone's copy, and a restored " +
            "phone has not exported one.")

    val WORK_PREFERENCES = store("androidx.work.util.preferences", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "WorkManager's own, opened only while its database migrates: scheduling state for this install.")

    val WORK_IDS = store("androidx.work.util.id", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "WorkManager's own job-id counters, opened only while its database migrates.")

    // --- prefs, one per kid ----------------------------------------------
    //
    // Every one rides, for every kid: the rules carry the whole prefs folder,
    // which is the only rule that reaches a sibling's file (guard 9).

    val LIMITS = store("limits", Domain.PREFS, perKid = true, backedUp = true, travels = true,
        why = "The enforcer's mirror of a kid's rules, rebuilt from config.json, and the minutes of the last " +
            "few days.")

    val WATCH_HISTORY = store("watch_history", Domain.PREFS, perKid = true, backedUp = true, travels = true,
        why = "A kid's resume points and Keep watching.")

    val USAGE = store("usage", Domain.PREFS, perKid = true, backedUp = true, travels = true,
        why = "How often a kid opens each tile, and the newest video they have seen there.")

    val CHANNEL_USAGE = store("channel_usage", Domain.PREFS, perKid = true, backedUp = true, travels = true,
        why = "A kid's watch minutes per channel.")

    val KID_PREFS = store("kid_prefs", Domain.PREFS, perKid = true, backedUp = true, travels = true,
        why = "What a kid chose on the chips: their own choices, which a restored device keeps.")

    val SEARCH_HISTORY = store("search_history", Domain.PREFS, perKid = true, backedUp = true, travels = true,
        why = "A kid's recent searches, the chips under the search field.")

    // --- files -------------------------------------------------------------

    val CONFIG = store("config.json", Domain.FILE, perKid = false, backedUp = true, travels = true,
        why = "The family's settings: channels, kids, rules and blocks, the thing a backup is for. Keyless on " +
            "disk, since every write strips the API key.")

    val CONFIG_UNREADABLE = store("config.json.unreadable", Domain.FILE, perKid = false, backedUp = false, travels = false,
        why = "The bytes of a config.json that would not parse, set aside by the write that displaced them " +
            "(ConfigFile) for a parent to fix and move back. Read by nothing, and the settings are what a backup " +
            "carries, never the damage.")

    val SCREENING = store("screening.json", Domain.FILE, perKid = false, backedUp = true, travels = true,
        why = "AI verdicts. Each one cost a call, and a restored phone screening everything again would spend " +
            "the balance twice.")

    val LEDGER = store("usage.json", Domain.FILE, perKid = false, backedUp = false, travels = false,
        why = "Minutes watched per kid, day and device: a grow-only ledger that refills from peers.")

    val LEDGER_DAY = store("usage-day.txt", Domain.FILE, perKid = false, backedUp = false, travels = false,
        why = "The day this device last wrote under, which only ratchets forward, on this install.")

    val LEGACY_FAVORITES = store("watchlist.tsv", Domain.FILE, perKid = false, backedUp = true, travels = true,
        why = "Where the first kid's Favorites lived before every kid's lists moved into lists/. Nothing writes " +
            "it now; a backup taken before the move restores it here, and the next open moves it in.")

    val LEGACY_FAVORITES_REMOVED = store("watchlist_removed.tsv", Domain.FILE, perKid = false, backedUp = true, travels = true,
        why = "The tombstones beside the old Favorites file, restored with it so a video removed before the " +
            "backup stays removed.")

    val QUEUE = store("queue", Domain.FILE, perKid = true, backedUp = false, travels = false,
        why = "Up next: tonight, on this screen. Device-local on purpose.")

    // --- folders -----------------------------------------------------------

    val LISTS = store("lists", Domain.DIR, perKid = true, backedUp = true, travels = true,
        why = "Every kid's Favorites, Watch later and hearted channels, each with its tombstones. One folder, " +
            "because a rule names one path and a kid's files are named for the kid.")

    val VIDEO_CACHE = store("video_cache", Domain.DIR, perKid = false, backedUp = false, travels = false,
        why = "Each channel's fetched videos, which rebuild from the network and would blow the backup quota.")

    val SEARCH_INDEX = store("search-index", Domain.DIR, perKid = false, backedUp = false, travels = false,
        why = "The search index, rebuilt by the crawl.")

    val PLAYLIST_CACHE = store("playlist_cache", Domain.DIR, perKid = false, backedUp = false, travels = false,
        why = "Each channel's playlists, which rebuild from the network.")

    val STATS_CACHE = store("stats_cache", Domain.DIR, perKid = false, backedUp = false, travels = false,
        why = "The last stats each paired device reported, which it reports again.")

    val DIGEST = store("digest", Domain.DIR, perKid = false, backedUp = false, travels = false,
        why = "Daily baselines of each device's channel totals for the weekly digest. A restored phone starts " +
            "collecting them again.")

    val DOWNLOADS = store("downloads", Domain.DIR, perKid = false, backedUp = false, travels = false,
        why = "Downloaded videos: large, and fetched again on request.")

    val LOCAL = store("local", Domain.DIR, perKid = false, backedUp = false, travels = false,
        why = "The parent's local video folders: grants whose permissions do not survive a restore, and " +
            "thumbnails made from them.")

    /** A kid's saved lists, by the names their files are written under. Each lives in [LISTS]. */
    val SAVED_LISTS: List<String> = listOf(SavedListStore.FAVORITES, SavedListStore.WATCH_LATER, SavedListStore.CHANNELS)

    /**
     * One of a kid's saved lists, opened in [LISTS]. A name not in
     * [SAVED_LISTS] is refused rather than opened, which is the door doing its
     * job.
     *
     * Opening is no disk work. A copy an older build left at the files root,
     * or that a restore of an older backup put back there, is moved in by the
     * store's first read ([adoptLegacyList]), and a list is read off the main
     * thread.
     */
    fun savedList(context: Context, listName: String, suffix: String = ""): SavedListStore {
        require(listName in SAVED_LISTS) { "$listName has no DeviceStores row; add one with its backup decision" }
        val dir = LISTS.folder(context)
        val root = dir.parentFile ?: dir
        val (file, removed) = SavedListStore.filesIn(dir, listName, suffix)
        return SavedListStore(file, removed, prepare = { adoptOnce(root, dir, listName, suffix) })
    }

    /** Lists this process has already settled in [LISTS], so a store opened again checks the root no more. */
    private val adopted = java.util.Collections.synchronizedSet(HashSet<String>())

    private val MOVE_LOCK = Any()

    private fun adoptOnce(root: File, dir: File, listName: String, suffix: String) {
        val key = listName + suffix
        if (key in adopted) return
        if (adoptLegacyList(root, dir, listName, suffix)) adopted += key
    }

    /**
     * Move one list's files from the files root into [dir]. True once nothing
     * is left at the root to move.
     *
     * With nothing in [dir] yet, the files are moved whole ([moveOver]). With
     * a copy in both places (a restore of an older backup over a newer one, or
     * a move that failed half way), the root copy is merged in through
     * [SavedListStore.merge], so its tombstones are honoured and nothing a
     * child removed comes back, then deleted. A move that fails is merged
     * instead; a merge whose write did not land keeps the root copy for the
     * next try rather than delete what it could not save.
     */
    internal fun adoptLegacyList(root: File, dir: File, listName: String, suffix: String): Boolean = synchronized(MOVE_LOCK) {
        val (oldFile, oldRemoved) = SavedListStore.filesIn(root, listName, suffix)
        if (!oldFile.exists() && !oldRemoved.exists()) return true
        val (newFile, newRemoved) = SavedListStore.filesIn(dir, listName, suffix)
        if (!newFile.exists() && !newRemoved.exists()) {
            dir.mkdirs()
            val moved = runCatching {
                if (oldFile.exists()) oldFile.moveOver(newFile)
                if (oldRemoved.exists()) oldRemoved.moveOver(newRemoved)
            }
            moved.exceptionOrNull()?.let { Diag.w("could not move ${oldFile.name} into ${dir.name}/, merging it instead", it) }
            if (moved.isSuccess) return true
        }
        val old = SavedListStore(oldFile, oldRemoved)
        val entries = old.loadEntries()
        val removed = old.removedMap()
        SavedListStore(newFile, newRemoved).merge(entries, removed)
        val landed = (entries.isEmpty() || newFile.exists()) && (removed.isEmpty() || newRemoved.exists())
        if (!landed) return false
        oldFile.delete()
        oldRemoved.delete()
        return true
    }

    /** Which block of the backup XML: the cloud backup's, or a device-to-device transfer's. */
    enum class Block { CLOUD, TRANSFER }

    /**
     * The rules one block must hold, each `include|<domain>|<path>` or
     * `exclude|…`: the whole prefs domain, an exclude for each per-device
     * prefs file the block leaves out, and an include for each file or folder
     * it carries. `backup_rules.xml` and `<cloud-backup>` hold [Block.CLOUD],
     * `<device-transfer>` holds [Block.TRANSFER]; DeviceStoresTest and guard 9
     * compare them with the XML.
     */
    internal fun rules(block: Block): Set<String> {
        fun rides(s: Store) = if (block == Block.CLOUD) s.backedUp else s.travels
        return buildSet {
            add("include|sharedpref|.")
            ALL.filter { it.domain == Domain.PREFS && !it.perKid && !rides(it) }
                .forEach { add("exclude|sharedpref|${it.name}.xml") }
            ALL.filter { it.domain != Domain.PREFS && rides(it) }
                .forEach { add("include|file|${it.name}") }
        }
    }
}
