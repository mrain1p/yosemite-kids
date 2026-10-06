package io.yosemitekids.app.ui

/**
 * The icon set, by name: Material Symbols path data on a 24-unit grid.
 *
 * **In `:core` because three faces draw from it and a browser cannot read a
 * Compose file.** `YosemiteIcons` on the app builds its vectors from these
 * paths, and `kidTokensCss` writes each one into `/kid-tokens.css` as a
 * `--yk-icon-NAME` mask that the kid page tints with its own text colour, as
 * Compose's `Icon` tints. So the alarm clock beside a break is one shape on
 * the television, the phone and the tablet, and a name the set lacks is a
 * failed test rather than a blank square on one face.
 *
 * Emoji are content - an avatar, a shelf's own glyph, the one inside a
 * `KidWords` sentence - and never chrome. The first names here are the resting
 * page's (`KidState.icon`: lock, break, moon, star) and the hero's play; the
 * rest of the app's chrome joins the set as it moves off `material-icons-core`.
 */
object IconSet {

    /** The grid every path is drawn on. */
    const val VIEWPORT = 24

    /** Names drawn mirrored in a right-to-left layout. None yet: nothing here points a way. */
    val MIRRORED: Set<String> = emptySet()

    val paths: Map<String, String> = linkedMapOf(
        // Material "lock": a refusal a grown-up holds the key to (a pause,
        // a code on the picker, anything the page cannot name).
        "lock" to "M18 8h-1V6c0-2.76-2.24-5-5-5S7 3.24 7 6v2H6c-1.1 0-2 .9-2 2v10c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V10c0-1.1-.9-2-2-2zm-6 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zm3.1-9H8.9V6c0-1.71 1.39-3.1 3.1-3.1 1.71 0 3.1 1.39 3.1 3.1v2z",
        // Material "alarm": a wait with an end - a break, a window that is not bedtime.
        "break" to "M22 5.72l-4.6-3.86-1.29 1.53 4.6 3.86L22 5.72zM7.88 3.39L6.6 1.86 2 5.71l1.29 1.53 4.59-3.85zM12.5 8H11v6l4.75 2.85.75-1.23-4-2.37V8zM12 4c-4.97 0-9 4.03-9 9s4.02 9 9 9c4.97 0 9-4.03 9-9s-4.03-9-9-9zm0 16c-3.87 0-7-3.13-7-7s3.13-7 7-7 7 3.13 7 7-3.13 7-7 7z",
        // Material Symbols "bedtime", as YosemiteIcons.Moon has drawn it.
        "moon" to "M12 3c-4.97 0-9 4.03-9 9s4.03 9 9 9 9-4.03 9-9c0-.46-.04-.92-.1-1.36-.98 1.37-2.58 2.26-4.4 2.26-2.98 0-5.4-2.42-5.4-5.4 0-1.81.89-3.42 2.26-4.4-.44-.06-.9-.1-1.36-.1z",
        // Material "star": the day is done, and it was a good one.
        "star" to "M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z",
        "play" to "M8 5v14l11-7z"
    )

    val names: Set<String> get() = paths.keys

    /** The path for [name]; a name the set lacks is a programming error, caught by IconSetTest. */
    fun path(name: String): String = paths[name] ?: error("IconSet has no icon named \"$name\"")

    /**
     * [name] as a CSS `url()` of an SVG data URI, for a mask. No fill and no
     * colour: a mask needs only alpha, and the page tints it with
     * `currentColor` (guard 61: the page states no colour of its own). The
     * markup is percent-escaped and the attributes single-quoted, so the
     * value sits inside the stylesheet's double quotes untouched.
     */
    fun cssUrl(name: String): String =
        "url(\"data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 $VIEWPORT $VIEWPORT'%3E" +
            "%3Cpath d='${path(name)}'/%3E%3C/svg%3E\")"
}
