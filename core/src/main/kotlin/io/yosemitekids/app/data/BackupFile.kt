package io.yosemitekids.app.data

import org.json.JSONObject

/**
 * The envelope a backup file is wrapped in.
 *
 * Declared once because two faces write one and two faces read one: a phone
 * exports through `Backup`, the hub serves `GET /api/backup`, and a file
 * written by either has to be readable by the other. That is the whole point
 * of taking a backup off a NAS — the day it is needed is the day the NAS is
 * gone, and the only thing left is a phone. Two copies of these three
 * constants is how that quietly stops being true in one release, so a guard
 * holds them to this file.
 */
object BackupFile {

    const val KIND = "yosemite-kids-backup"

    /**
     * Written by every build before the rename, and read forever: moving a
     * family to the new package id is "full backup on the old app, restore
     * here", and that file says pickwick-backup.
     */
    const val LEGACY_KIND = "pickwick-backup"

    /** Bump only for a change an older build could misread. */
    const val SCHEMA = 1

    /**
     * Set only on a file the hub handed out while it could not read its own
     * config.json: when the version of the settings inside was taken. Read
     * by the console, to say the file is older than the hub's last state,
     * and by every restore that dates a file ([versionAt]).
     */
    const val VERSION_AT = "versionAt"

    /**
     * Every kid's lists and history, on the wire the devices trade
     * (`WatchStateWire`): a phone writes its own, the hub writes the
     * browser's (`HubWatchState.exportJson`). One key on both faces, so
     * either file restored on either face merges into what is there, the
     * same merge a sync runs, and nothing removed since comes back.
     */
    const val WATCH_STATE = "watchState"

    /**
     * The hub's one field of its own: each kid's recent searches on the
     * browser, `{kid: [query, ...]}`. They carry no stamps, so a restore
     * only fills a kid that has none; a phone's searches are its prefs, which
     * Android's backup carries, and a phone ignores this field.
     */
    const val SEARCHES = "searches"

    /**
     * When the settings in a stand-in were taken, or null for an ordinary
     * file. A restore must date a file by this when it is there: a stand-in's
     * `exportedAt` is when it was downloaded, which can be days after the
     * settings inside, and a dialog saying "made today" over three-day-old
     * rules is how a parent rolls the family back without knowing. One
     * reading, here, so no face can date a stand-in by its download.
     */
    fun versionAt(envelope: JSONObject): Long? =
        envelope.optLong(VERSION_AT, 0L).takeIf { it > 0L }

    /**
     * Wrap a config document for download. [config] travels verbatim, sync
     * block included: the receiving side needs the tombstones to know that a
     * channel missing from the file was *deleted* rather than never added.
     *
     * [versionAt] marks a stand-in: the document is not what the hub last
     * held but the newest version in its rollback ring that still reads,
     * taken at that instant (`HubVersions.backupSource`). It is written only
     * when given, and it changes nothing a reader must understand: an older
     * build ignores a field it does not know, and the `config` inside is an
     * ordinary document. So [SCHEMA] stays 1. A build that dates a file
     * reads it through [versionAt].
     */
    fun wrap(
        config: String,
        at: Long,
        app: String,
        versionAt: Long? = null,
        /** [WATCH_STATE], written only when given. */
        watchState: String? = null,
        /** [SEARCHES], written only when given. */
        searches: JSONObject? = null,
    ): String = JSONObject()
        .put("kind", KIND)
        .put("schema", SCHEMA)
        .put("exportedAt", at)
        .put("app", app)
        .put("config", JSONObject(config))
        .also { root -> versionAt?.let { root.put(VERSION_AT, it) } }
        .also { root -> watchState?.let { root.put(WATCH_STATE, JSONObject(it)) } }
        .also { root -> searches?.let { root.put(SEARCHES, it) } }
        .toString(2)

    /** The [WATCH_STATE] inside an envelope [configIn] would take, or null. Never read from a bare document. */
    fun watchStateIn(text: String): String? = envelope(text)?.optJSONObject(WATCH_STATE)?.toString()

    /** The [SEARCHES] inside an envelope [configIn] would take, or null. */
    fun searchesIn(text: String): JSONObject? = envelope(text)?.optJSONObject(SEARCHES)

    /**
     * The root of [text] when it is an envelope of a schema this build
     * reads, else null. A file from a newer build may hold fields this one
     * would drop on the way through, so it is refused rather than
     * half-restored.
     */
    private fun envelope(text: String): JSONObject? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val kind = root.optString("kind")
        if (kind != KIND && kind != LEGACY_KIND) return null
        return root.takeIf { it.optInt("schema", 0) in 1..SCHEMA }
    }

    /**
     * The settings document inside whatever file a parent just handed us:
     * an envelope from either face, or a bare config document — which is
     * what `GET /config` answers and what the hub's own `config.json` is.
     *
     * Null when it is neither, and the test for "bare document" is
     * deliberately evidence-based rather than "does `ConfigJson` parse it".
     * `ConfigJson.fromJson("{}")` succeeds and yields no channels, no kids and
     * no rules, so a restore of any unrelated JSON file would read as a
     * deliberate instruction to empty the family's settings.
     */
    fun configIn(text: String): String? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val kind = root.optString("kind")
        if (kind == KIND || kind == LEGACY_KIND) return envelope(text)?.optJSONObject("config")?.toString()
        // `ConfigJson.toJson` writes both of these unconditionally, so their
        // presence is the cheapest honest evidence that this is a config.
        if (root.has("entries") && root.has("limits")) return text
        return null
    }
}
