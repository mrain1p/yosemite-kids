package io.yosemitekids.app.ui

/**
 * The kid palette, written out as CSS custom properties.
 *
 * `:hub:generateKidTokensCss` runs [main] at build time and drops the result
 * into the hub's resources, where it is served at `/kid-tokens.css`. Nothing
 * else may produce that file: a checked-in copy would be a second palette
 * that agrees with `DesignTokens.kt` right up until somebody changes a colour
 * and only the app moves. Guard 48 enforces it.
 *
 * **Derived, not canonical, and here is the honest reason.** The four signal
 * hues are each stated once and then moved by [Argb.legibleOn] until they
 * carry text on the ground they land on: coral reads at 4.85:1 on the dark
 * ground and only 3.67:1 on paper, so the light look gets a darker coral. The
 * two ways to give a browser that are (a) ship the canonical hue and repeat
 * the derivation in JavaScript, or (b) ship the answer. This ships the answer,
 * for the two grounds the app has as constants, because (a) would be a third
 * implementation of a loop over an Oklab blend — and the second one, right
 * here in Kotlin, already needed a test in `:app` pinning it to Compose byte
 * for byte before it could be trusted. A JavaScript third would have no such
 * pin and would drift the moment either side was touched.
 *
 * What that costs, stated plainly: the per-kid tinted grounds are NOT in this
 * file. `kidColorScheme` moves the ground a few percent toward a colour the
 * kid picked at runtime, and no build-time table can enumerate that. When the
 * player learns about "My colour", the hub has to compute that kid's tokens
 * with [kidTokenRoles] and send them as inline custom properties overriding
 * these — same function, one implementation. The canonical hues are exported
 * alongside the derived ones so that path is available without another table.
 */
fun kidTokensCss(): String {
    val sb = StringBuilder()
    sb.append(
        """
        |/* GENERATED FILE - do not edit, and do not check a copy in.
        | *
        | * Written by :hub:generateKidTokensCss from
        | * core/src/main/kotlin/io/yosemitekids/app/ui/DesignTokens.kt, which is
        | * the same table Theme.kt and KidTokens.kt build the Android app from.
        | * Change a colour there and the browser changes with it; edit this file
        | * and the next build throws your edit away.
        | *
        | * Sizes are in px at the browser's default scale, which is what the
        | * app's sp values come to at a font scale of 1. A page that wants to
        | * respect the reader's own text size should scale from these, not
        | * replace them.
        | */
        |
        """.trimMargin()
    )

    sb.append("\n/* The dark look: the app's default, and this stylesheet's. */\n")
    sb.append(":root {\n")
    sb.append("  color-scheme: dark;\n")
    appendLook(sb, KID_DARK)
    sb.append("\n")
    sb.append("  /* Fixed in every look. The mark, and two borrowed conventions. */\n")
    sb.append("  --yk-brand: ${Argb.css(KidBrand.TEAL)};\n")
    sb.append("  --yk-on-brand: ${Argb.css(KidBrand.ON_TEAL)};\n")
    sb.append("  --yk-watched-progress: ${Argb.css(KidBrand.WATCHED_PROGRESS)};\n")
    sb.append("  --yk-watched-track: ${Argb.css(KidBrand.WATCHED_TRACK)};\n")
    sb.append("  --yk-sponsor-segment: ${Argb.css(KidBrand.SPONSOR_SEGMENT)};\n")
    sb.append("\n")
    sb.append("  /* The canonical signal hues, before any ground moves them. Here so\n")
    sb.append("     a server that knows a kid's own ground can re-derive with\n")
    sb.append("     kidTokenRoles() rather than inventing a second table. */\n")
    sb.append("  --yk-canonical-action: ${Argb.css(KidHues.ACTION)};\n")
    sb.append("  --yk-canonical-time-warning: ${Argb.css(KidHues.TIME_WARNING)};\n")
    sb.append("  --yk-canonical-watched: ${Argb.css(KidHues.WATCHED)};\n")
    sb.append("  --yk-canonical-offline: ${Argb.css(KidHues.OFFLINE)};\n")
    sb.append("\n")
    sb.append("  /* The type scale. */\n")
    for (t in KidType.all) {
        sb.append("  --yk-font-${t.css}-size: ${t.sizeSp}px;\n")
        sb.append("  --yk-font-${t.css}-line: ${t.lineHeightSp}px;\n")
        t.weight?.let { sb.append("  --yk-font-${t.css}-weight: $it;\n") }
    }
    sb.append("\n")
    sb.append("  /* The geometry. Fixed in every look: a card is not a different\n")
    sb.append("     shape in the dark. dp on Android, px here - the same identity\n")
    sb.append("     the type scale above already relies on. */\n")
    for ((name, value) in KidGeometry.roles()) {
        sb.append("  --yk-$name: ${value}px;\n")
    }
    // Unitless on purpose: it multiplies an opacity, and "0.48px" is nothing.
    sb.append("  --yk-watched-dim: ${KidGeometry.WATCHED_DIM_PERCENT / 100.0};\n")
    sb.append("\n")
    sb.append("  /* How far the \"My colour\" light reaches (KidWash), in vmin: the CSS\n")
    sb.append("     spelling of Compose's size.minDimension. The colours themselves\n")
    sb.append("     arrive with a kid's theme, since only \"My colour\" has them. */\n")
    sb.append("  --yk-wash-left-reach: ${KidWash.LEFT_REACH}vmin;\n")
    sb.append("  --yk-wash-right-reach: ${KidWash.RIGHT_REACH}vmin;\n")
    sb.append("  --yk-wash-right-drop: ${KidWash.RIGHT_DROP}%;\n")
    sb.append("  --yk-wash-floor-from: ${KidWash.FLOOR_FROM}%;\n")
    sb.append("\n")
    sb.append("  /* The icon set (IconSet in :core) as masks; the page tints them with\n")
    sb.append("     currentColor, as Compose's Icon tints. One shape on every face. */\n")
    for (name in IconSet.names) {
        sb.append("  --yk-icon-$name: ${IconSet.cssUrl(name)};\n")
    }
    sb.append("}\n")

    // A media query cannot read a custom property, so the feed's breakpoint
    // cannot be a --yk-* value the page uses. The generator writes the whole
    // rule from KidGeometry instead, and the page draws --yk-feed-columns
    // without ever stating the width (guard 63(d)).
    sb.append("\n/* The home feed, as the phone's PhoneHomeGrid lays it: one card a row\n")
    sb.append("   on a phone, tiles at least ${KidGeometry.FEED_MIN_WIDTH}px wide above. */\n")
    sb.append(":root { --yk-feed-columns: 1fr; }\n")
    sb.append("@media (min-width: ${KidGeometry.FEED_ONE_UP_BELOW}px) {\n")
    sb.append("  :root { --yk-feed-columns: repeat(auto-fill, minmax(${KidGeometry.FEED_MIN_WIDTH}px, 1fr)); }\n")
    sb.append("}\n")

    sb.append("\n/* The light look. A kid's pick, not the operating system's, so it is\n")
    sb.append("   an attribute on the root element rather than a media query. */\n")
    sb.append("[data-yk-theme=\"light\"] {\n")
    sb.append("  color-scheme: light;\n")
    appendLook(sb, KID_LIGHT)
    sb.append("}\n")
    return sb.toString()
}

private fun appendLook(sb: StringBuilder, scheme: KidScheme) {
    for ((name, argb) in scheme.roles()) {
        sb.append("  --yk-$name: ${Argb.css(argb)};\n")
    }
    for ((name, argb) in kidTokenRoles(scheme.background)) {
        sb.append("  --yk-$name: ${Argb.css(argb)};\n")
    }
}

/** `<out file>` — the one argument, so the Gradle task owns the path. */
fun main(args: Array<String>) {
    require(args.size == 1) { "usage: KidTokensCss <output .css path>" }
    val out = java.io.File(args[0])
    out.parentFile?.mkdirs()
    out.writeText(kidTokensCss())
}
