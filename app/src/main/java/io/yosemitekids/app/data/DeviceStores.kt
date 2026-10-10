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
 * ### What the decisions mean today
 *
 * [Store.backedUp] is "named in `backup_rules.xml` and in
 * `data_extraction_rules.xml`'s `<cloud-backup>`". [Store.travels] is "named
 * in `<device-transfer>`", which rules a transfer from a phone on API 31 or
 * newer; from API 30 or older a transfer follows `backup_rules.xml`, so it is
 * [Store.backedUp] there. No row differs between the two today.
 *
 * Both XML files are include-mode, and a rule names one file. So for a
 * per-kid row the decision reaches only the kid holding the unsuffixed name,
 * the first kid this device ever saw ([ProfileNamespace]); a sibling's
 * `_<id>` file is named by no rule and stays behind. Those rows say so, and
 * ROADMAP 10.13 is where closing it is planned.
 *
 * ### What needs no row
 *
 * `cacheDir` and `noBackupFilesDir` never ride, so a cache there needs no
 * decision. A library's files under `filesDir` (ProfileInstaller's markers)
 * never ride either, because the files domain is include-mode. A library's
 * prefs file does get a row (WorkManager's two), so the rows are the whole of
 * `shared_prefs/`: the only rule that can ever reach a sibling's prefs file is
 * the whole prefs domain, and under that rule an unlisted file would ride.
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
         * The folder a per-kid family of files lives in, named
         * `<name><suffix>…` inside it. The files root, today.
         */
        fun folder(context: Context): File {
            check(domain == Domain.FILE && perKid) { "$name is not a per-kid file" }
            return context.applicationContext.filesDir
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

    val PROFILE_NS = store("profile_ns", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "Which kid owns which suffixed store. Named by no rule today, so after a restore the first kid " +
            "listed inherits the unsuffixed stores, whoever owned them before.")

    val PLAYER = store("player", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "Whether captions are on. A restored device starts with them off and a child turns them on again.")

    val DOWNLOAD_QUALITY = store("downloads", Domain.PREFS, perKid = false, backedUp = false, travels = false,
        why = "The parent's quality cap for downloads (max_height), which falls back to 720p on a restored device.")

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

    val LIMITS = store("limits", Domain.PREFS, perKid = true, backedUp = true, travels = true,
        why = "The enforcer's mirror of a kid's rules, rebuilt from config.json, and the minutes of the last " +
            "few days. The rules name limits.xml, so only the kid holding the unsuffixed name rides.")

    val WATCH_HISTORY = store("watch_history", Domain.PREFS, perKid = true, backedUp = true, travels = true,
        why = "A kid's resume points and Keep watching. Rides only for the kid holding the unsuffixed name.")

    val USAGE = store("usage", Domain.PREFS, perKid = true, backedUp = true, travels = true,
        why = "How often a kid opens each tile, and the newest video they have seen there. Rides only for " +
            "the kid holding the unsuffixed name.")

    val CHANNEL_USAGE = store("channel_usage", Domain.PREFS, perKid = true, backedUp = true, travels = true,
        why = "A kid's watch minutes per channel. Rides only for the kid holding the unsuffixed name.")

    val KID_PREFS = store("kid_prefs", Domain.PREFS, perKid = true, backedUp = false, travels = false,
        why = "What a kid chose on the chips. Named by no rule, for any kid.")

    val SEARCH_HISTORY = store("search_history", Domain.PREFS, perKid = true, backedUp = false, travels = false,
        why = "A kid's recent searches. Named by no rule, for any kid.")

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

    val FAVORITES = store("watchlist", Domain.FILE, perKid = true, backedUp = true, travels = true,
        why = "A kid's hearted videos, with their tombstones. The rules name watchlist.tsv and " +
            "watchlist_removed.tsv, so only the kid holding the unsuffixed name rides.")

    val WATCH_LATER = store("watchlater", Domain.FILE, perKid = true, backedUp = false, travels = false,
        why = "A kid's Watch later list, with its tombstones. Named by no rule, for any kid.")

    val HEARTED_CHANNELS = store("channels", Domain.FILE, perKid = true, backedUp = false, travels = false,
        why = "A kid's hearted channels, with their tombstones. Named by no rule, for any kid.")

    val QUEUE = store("queue", Domain.FILE, perKid = true, backedUp = false, travels = false,
        why = "Up next: tonight, on this screen. Device-local on purpose.")

    // --- folders -----------------------------------------------------------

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

    /**
     * The row behind one of a kid's saved lists, by its on-disk name
     * ([SavedListStore.FAVORITES], [SavedListStore.WATCH_LATER],
     * [SavedListStore.CHANNELS]). A list with no row is refused rather than
     * opened, which is the door doing its job.
     */
    fun savedList(listName: String): Store = when (listName) {
        SavedListStore.FAVORITES -> FAVORITES
        SavedListStore.WATCH_LATER -> WATCH_LATER
        SavedListStore.CHANNELS -> HEARTED_CHANNELS
        else -> throw IllegalArgumentException("$listName has no DeviceStores row; add one with its backup decision")
    }
}
