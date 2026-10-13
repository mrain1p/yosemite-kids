package io.yosemitekids.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The app's icons, bound by name to [IconSet] in `:core`.
 *
 * This file states no shape of its own (guard 101). Every path lives in
 * [IconSet], which `kidTokensCss` also writes into the browser's stylesheet,
 * so the house on the Home tab, the heart on a favourite and the alarm clock
 * beside a break are one shape on the phone, the television and the tablet. A
 * shape changed there changes on all three faces; a shape added here instead
 * would be a shape the browser cannot draw.
 *
 * The kid screens draw only from here, never `material-icons-core`'s
 * `Icons.Filled.*` (guard 101 again), for the same reason. The vals are the
 * names call sites already read; [named] is how a name a shared rule hands
 * over (`KidState.icon`, `KidSurfaceDef.icon`) becomes a vector.
 */
object YosemiteIcons {
    // The kid's chrome: the tabs, the header, the hold menus.
    val Home: ImageVector by lazy { named("home") }
    val Channels: ImageVector by lazy { named("channels") }
    /** The You tab, and the face a header draws before a profile is picked. */
    val Person: ImageVector by lazy { named("person") }
    val Search: ImageVector by lazy { named("search") }
    /** Mirrored in a right-to-left layout ([IconSet.MIRRORED]): it points where the reader came from. */
    val Back: ImageVector by lazy { named("back") }
    /** Close, and a search field's clear: one shape in Material, one name here. */
    val Close: ImageVector by lazy { named("close") }
    val Check: ImageVector by lazy { named("check") }
    val Favorite: ImageVector by lazy { named("favorite") }
    val FavoriteBorder: ImageVector by lazy { named("favorite-border") }
    val Settings: ImageVector by lazy { named("settings") }
    /** The launcher tile's play triangle, at header scale (AppMarkTile). */
    val Mark: ImageVector by lazy { named("mark") }

    // The kid's shelves.
    val History: ImageVector by lazy { named("history") }
    val WatchLater: ImageVector by lazy { named("watch-later") }
    val UpNext: ImageVector by lazy { named("up-next") }
    val Download: ImageVector by lazy { named("download") }

    // The resting page.
    /** A grown-up holds the key: a pause, a code on the picker, a refusal the page cannot name. */
    val Lock: ImageVector by lazy { named("lock") }
    /** An alarm clock: a wait with an end, a break or a window that is not bedtime. */
    val Break: ImageVector by lazy { named("break") }
    val Moon: ImageVector by lazy { named("moon") }
    /** The day is done; also the Most-watched sort. */
    val Star: ImageVector by lazy { named("star") }
    val PlayArrow: ImageVector by lazy { named("play") }

    // Sorts, rows and the player's controls.
    val Shuffle: ImageVector by lazy { named("shuffle") }
    val Sparkle: ImageVector by lazy { named("sparkle") }
    val Flame: ImageVector by lazy { named("flame") }
    val Sort: ImageVector by lazy { named("sort") }
    val SortAlpha: ImageVector by lazy { named("sort-alpha") }
    val NewRelease: ImageVector by lazy { named("new-release") }
    val Palette: ImageVector by lazy { named("palette") }
    val Dice: ImageVector by lazy { named("dice") }
    val Timer: ImageVector by lazy { named("timer") }
    val ExpandMore: ImageVector by lazy { named("expand-more") }
    val ExpandLess: ImageVector by lazy { named("expand-less") }
    val ChevronRight: ImageVector by lazy { named("chevron-right") }
    /** Back, on a settings sub-page's app bar. The glyph is the whole control
     *  there — no "Back" word — so its contentDescription is the only label. */
    val ChevronLeft: ImageVector by lazy { named("chevron-left") }
    val Playlist: ImageVector by lazy { named("playlist") }
    val Quality: ImageVector by lazy { named("quality") }
    val ClosedCaption: ImageVector by lazy { named("closed-caption") }

    // The parent's rows.
    /** Content screening — the settings hub's row for it. */
    val Shield: ImageVector by lazy { named("shield") }
    /** A phone and a screen: the hub's Devices row. */
    val Devices: ImageVector by lazy { named("devices") }
    /** Save/export — the hub's Backup row. */
    val Save: ImageVector by lazy { named("save") }
    val People: ImageVector by lazy { named("people") }
    /** A chain link: the add sheet's "paste a link" row. */
    val Link: ImageVector by lazy { named("link") }
    /** Six dots: a row a parent can drag to reorder. */
    val DragHandle: ImageVector by lazy { named("drag-handle") }

    /**
     * The vector for an [IconSet] name, built once per name. A name the set
     * lacks falls back to the lock rather than nothing — a blank square where
     * a refusal's icon belongs reads as a broken screen — and IconSetTest
     * fails the build on any name a shared rule hands over that is not there.
     */
    fun named(name: String): ImageVector {
        val key = if (name in IconSet.paths) name else "lock"
        return byName.getOrPut(key) { build(key) }
    }

    private val byName = java.util.concurrent.ConcurrentHashMap<String, ImageVector>()

    private fun build(name: String): ImageVector =
        ImageVector.Builder(
            name = "YosemiteKids.$name",
            defaultWidth = 24.dp, defaultHeight = 24.dp,
            viewportWidth = IconSet.VIEWPORT.toFloat(), viewportHeight = IconSet.VIEWPORT.toFloat(),
            autoMirror = name in IconSet.MIRRORED
        ).addPath(pathData = addPathNodes(IconSet.path(name)), fill = SolidColor(Color.Black)).build()
}
