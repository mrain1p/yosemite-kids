package io.yosemitekids.app.ui

/*
 * The parent-facing palette, stated once, for the two faces that draw it: the
 * app's Settings and the hub's console.
 *
 * The console had a palette of its own, picked by hand, so the same control
 * was #8FCFBE on the phone and #5ec5b6 in the browser. This is the kid
 * palette's answer (DesignTokens.kt) applied to the parent's side: the values
 * live here, `Theme.kt` binds them to Compose, and
 * `:hub:generateParentTokensCss` writes them out as `/parent-tokens.css`.
 * Guard 116 fails if either face states one of its own.
 *
 * Still a different table from the kid's, on purpose: a parent's console is a
 * different product surface, near-black and neutral where a child's is not.
 */

/** The settings design handoff's token table (docs/design/parent-settings/README.md). */
object ParentPalette {
    // The accent: things a parent can press, and nothing else.
    val ACCENT = 0xFF8FCFBE.toInt()
    val ON_ACCENT = 0xFF0F2A24.toInt()
    /** A selected chip's fill: the accent at 16% over the card. */
    val ACCENT_TINT = 0x298FCFBE
    val ACCENT_CONTAINER = 0xFF23514B.toInt()
    val ON_ACCENT_CONTAINER = 0xFFCCE8E3.toInt()
    val SECONDARY = 0xFFAEBFBC.toInt()
    val ON_SECONDARY = 0xFF1C2A28.toInt()
    val SECONDARY_CONTAINER = 0xFF3A4B49.toInt()
    val ON_SECONDARY_CONTAINER = 0xFFDCE7E5.toInt()
    val TERTIARY = 0xFF9FC6C0.toInt()

    // The ground, and the steps above it.
    val PAGE = 0xFF101014.toInt()
    val CARD = 0xFF17161C.toInt()
    val CARD_ELEVATED = 0xFF1E1D24.toInt()
    val PRESSED = 0xFF25242C.toInt()

    // A card or field border; the divider between rows inside one, darker so
    // the card reads as one block; and buttons, a step above a card border.
    val BORDER = 0xFF2E2B36.toInt()
    val DIVIDER = 0xFF252430.toInt()
    val STRONG_BORDER = 0xFF3A3744.toInt()

    // Text, brightest first.
    val TEXT = 0xFFEDEBF0.toInt()
    val TEXT_SECONDARY = 0xFFA5A1AD.toInt()
    val TEXT_TERTIARY = 0xFF8B8794.toInt()
    val PLACEHOLDER = 0xFF6D6979.toInt()

    // States. Amber needs a look, red is destructive, green is fine.
    val DANGER = 0xFFE38C7E.toInt()
    val WARNING = 0xFFE0B77E.toInt()
    val WARNING_SURFACE = 0xFF221D14.toInt()
    val WARNING_BORDER = 0xFF5A4A30.toInt()
    val ON_WARNING = 0xFF231B10.toInt()
    val SUCCESS = 0xFF7FC8A9.toInt()

    // The device chips' own fills.
    val CHIP_HUB = 0xFF1E2A26.toInt()
    val CHIP_PARENT = 0xFF2E1A1C.toInt()
    val CHIP_NEUTRAL = 0xFF1C1B21.toInt()
}

/**
 * The roles the console draws with, in one look.
 *
 * [roles] is the whole of it: guard 116 counts the two against each other,
 * because a role left out is a `var()` that quietly falls back to nothing.
 */
data class ParentLook(
    val bg: Int,
    val card: Int,
    /** A well inside a card: a chip, a track, a switch that is off. */
    val sunk: Int,
    val line: Int,
    val text: Int,
    val dim: Int,
    val brand: Int,
    val brandInk: Int,
    val danger: Int,
    val warn: Int
) {
    fun roles(): List<Pair<String, Int>> = listOf(
        "bg" to bg,
        "card" to card,
        "sunk" to sunk,
        "line" to line,
        "text" to text,
        "dim" to dim,
        "brand" to brand,
        "brand-ink" to brandInk,
        "danger" to danger,
        "warn" to warn
    )
}

/** The app's own look: every value is [ParentPalette]'s. */
val PARENT_DARK = ParentLook(
    bg = ParentPalette.PAGE,
    card = ParentPalette.CARD,
    sunk = ParentPalette.CARD_ELEVATED,
    line = ParentPalette.BORDER,
    text = ParentPalette.TEXT,
    dim = ParentPalette.TEXT_TERTIARY,
    brand = ParentPalette.ACCENT,
    brandInk = ParentPalette.ON_ACCENT,
    danger = ParentPalette.DANGER,
    warn = ParentPalette.WARNING
)

/**
 * The console's daylight look, and the console's alone.
 *
 * A decision and not an omission: the app's Settings is dark by its design,
 * while the console is a web page opened on a laptop at noon, where following
 * the system's light mode is what every other page does.
 */
val PARENT_LIGHT = ParentLook(
    bg = 0xFFF6F7F8.toInt(),
    card = 0xFFFFFFFF.toInt(),
    sunk = 0xFFEEF1F3.toInt(),
    line = 0xFFDFE3E6.toInt(),
    text = 0xFF16191C.toInt(),
    dim = 0xFF5D666E.toInt(),
    brand = 0xFF2F8F83.toInt(),
    brandInk = 0xFFFFFFFF.toInt(),
    danger = 0xFFB3261E.toInt(),
    warn = 0xFF8A5A00.toInt()
)
