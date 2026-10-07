package io.yosemitekids.app.data

/**
 * The loose family-wide scalars that ride the `settings` unit, one row each:
 * what the change feed calls a change to it, what a diff calls it, and how to
 * read it off a [Whitelist].
 *
 * They share one stamp in the merge (ConfigMerge.SETTINGS_KEYS), and until
 * this table they shared one log line too: "changed app settings", for a
 * switch turned off or a time zone set, which named nothing. Now each writes
 * its own line under its own code. The code is the part that matters: the
 * stamper folds a burst of lines from one device with one code inside five
 * minutes into the last of them, so under a shared code a second switch would
 * have swallowed the first. A save that moves more than [MAX_LINES_PER_SAVE]
 * at once — a restore — writes one line naming the count instead, because the
 * log keeps thirty lines and is also the console's home feed.
 *
 * Adding a scalar to the unit means a row here, its key in
 * ConfigMerge.SETTINGS_KEYS, and the copy through in ConfigStamp.stamped
 * (SettingsScalarsTest fails until all three agree), plus the sync skill's
 * four canonical tests.
 *
 * Never a value derived from the `ai` object, and never a device token: the
 * device-assignment line names neither the device nor the key, because the
 * keys of that map are pairing credentials and the log is served to every
 * peer (the sync skill's prohibition 9 is the same rule for the AI key).
 */
object SettingsScalars {

    class Scalar(
        /** The change-log code for a change to this scalar alone. */
        val code: String,
        /** Its key in config.json, which is what a collision record holds. */
        val json: String,
        /** What a diff or a collision notice calls it: ConfigMerge.describe's own words. */
        val noun: String,
        val read: (Whitelist) -> Any?,
        /** The change-feed line for [Whitelist]'s value, read after the change. */
        val said: (Whitelist) -> String
    )

    /** More than this many scalars moved in one save is one line naming the count. */
    const val MAX_LINES_PER_SAVE = 3

    private fun onOff(on: Boolean) = if (on) "on" else "off"

    /** A ceiling's word: "720p", or "auto" for none (zero or less is none). */
    private fun quality(height: Int?): String = qualityLabel(height?.takeIf { it > 0 }).lowercase()

    val all: List<Scalar> = listOf(
        Scalar("settings.sponsor", "sponsorSkip", "sponsor skipping", { it.sponsorSkip }) {
            "turned sponsor skipping ${onOff(it.sponsorSkip)}"
        },
        Scalar("settings.autoplay", "autoplay", "autoplay", { it.autoplayNext }) {
            "turned autoplay ${onOff(it.autoplayNext)}"
        },
        Scalar("settings.suggest", "suggest", "suggestions", { it.suggestSimilar }) {
            "turned suggestions ${onOff(it.suggestSimilar)}"
        },
        Scalar("settings.layout", "channelLayout", "channel page layout", { it.channelLayout }) { w ->
            SettingsLines.optionWords("listing-channel-layout", w.channelLayout)
                ?.let { "set channel pages to $it" } ?: "changed the channel page layout"
        },
        Scalar("settings.order", "channelOrder", "channel order", { it.channelOrder }) { w ->
            SettingsLines.optionWords("listing-channel-order", w.channelOrder)
                ?.let { "set the channel row order to $it" } ?: "changed the channel row order"
        },
        Scalar("settings.listen", "listen", "listening", { it.listenPercent }) { w ->
            w.listenPercent?.let { "set listening with the screen locked to ${timeMultiplierLabel(it)}" }
                ?: "turned off listening with the screen locked"
        },
        Scalar("settings.qualityTv", "qualityTv", "TV picture quality", { it.qualityTv }) {
            "set TV picture quality to ${quality(it.qualityTv)}"
        },
        Scalar("settings.qualityPhone", "qualityPhone", "phone picture quality", { it.qualityPhone }) {
            "set phone picture quality to ${quality(it.qualityPhone)}"
        },
        Scalar("settings.pageSize", "pageSize", "how many videos a page shows", { it.pageSize }) { w ->
            val control = SettingsSurface.control("listing-page-size")
            val size = control.options.firstOrNull { it.value == w.pageSize }?.label ?: w.pageSize?.toString() ?: "All"
            "set " + control.label.replaceFirstChar { it.lowercaseChar() } + " to $size"
        },
        Scalar("settings.dates", "showVideoAge", "showing when a video came out", { it.showVideoAge }) {
            "turned release dates ${onOff(it.showVideoAge)}"
        },
        Scalar("settings.zone", "homeZone", "the family's home time zone", { it.homeZone }) { w ->
            w.homeZone?.let { "set the family's home time zone to $it" } ?: "cleared the family's home time zone"
        },
        // Rides the settings stamp as well as its own dev units, which is why
        // it is here; its json key is not in SETTINGS_KEYS because the merge
        // resolves it per device instead.
        Scalar("settings.devices", "deviceProfiles", "which kid each device is for", { it.deviceProfiles }) {
            "changed which kid a device is for"
        }
    )

    /** Whether any scalar on the unit moved: what moves the `settings` stamp. */
    fun differ(a: Whitelist, b: Whitelist): Boolean = all.any { it.read(a) != it.read(b) }

    /** The rows that moved between [a] and [b], in the table's order. */
    fun moved(a: Whitelist, b: Whitelist): List<Scalar> = all.filter { it.read(a) != it.read(b) }

    /** What moved, in describe()'s words. */
    fun nouns(a: Whitelist, b: Whitelist): List<String> = moved(a, b).map { it.noun }

    /**
     * What differs between two collision records — the `settings` unit's two
     * sides as compact JSON, ConfigMerge's settingsOf — in describe()'s words.
     * Empty when either cannot be read, so the notice falls back to its
     * general sentence rather than inventing a list.
     */
    fun nounsForJson(mine: String, theirs: String): List<String> = runCatching {
        val a = org.json.JSONObject(mine.ifBlank { "{}" })
        val b = org.json.JSONObject(theirs.ifBlank { "{}" })
        all.filter { s ->
            a.has(s.json) != b.has(s.json) ||
                (a.has(s.json) && a.get(s.json).toString() != b.get(s.json).toString())
        }.map { it.noun }
    }.getOrDefault(emptyList())

    /**
     * The change-feed lines a save writes for the unit, as (code, text): one
     * per scalar that moved, read off [next], or one line naming the count
     * when more than [MAX_LINES_PER_SAVE] moved.
     */
    fun logLines(base: Whitelist, next: Whitelist): List<Pair<String, String>> {
        val rows = moved(base, next)
        if (rows.size <= MAX_LINES_PER_SAVE) return rows.map { it.code to it.said(next) }
        return listOf(
            ConfigStamp.SETTINGS to
                "changed ${rows[0].noun}, ${rows[1].noun} and ${rows.size - 2} more settings"
        )
    }

    /** "a", "a and b", "a, b and c" — for a parent, not a log file. */
    fun join(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        2 -> "${items[0]} and ${items[1]}"
        else -> items.dropLast(1).joinToString(", ") + " and " + items.last()
    }
}
