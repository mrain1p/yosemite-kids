package io.yosemitekids.app.ui

/**
 * The parent palette as CSS custom properties, served at `/parent-tokens.css`.
 *
 * Written by `:hub:generateParentTokensCss` at build time and never checked
 * in, for the reasons [kidTokensCss] gives. A media query and not an
 * attribute, unlike the kid's sheet: a kid picks a look, while the console
 * follows the parent's own system.
 */
fun parentTokensCss(): String = buildString {
    append("/* GENERATED FILE - do not edit, and do not check a copy in.\n")
    append(" * Written by :hub:generateParentTokensCss from\n")
    append(" * core/src/main/kotlin/io/yosemitekids/app/ui/ParentTokens.kt, the table\n")
    append(" * the app's Settings is drawn from. Change a colour there. */\n")
    append(":root {\n  color-scheme: light dark;\n")
    appendParentLook(PARENT_LIGHT, "  ")
    append("}\n@media (prefers-color-scheme: dark) {\n  :root {\n")
    appendParentLook(PARENT_DARK, "    ")
    append("  }\n}\n")
}

private fun StringBuilder.appendParentLook(look: ParentLook, indent: String) {
    for ((name, argb) in look.roles()) append("$indent--$name: ${Argb.css(argb)};\n")
}

/** `<out file>` - the one argument, so the Gradle task owns the path. */
fun main(args: Array<String>) {
    require(args.size == 1) { "usage: ParentTokensCss <output .css path>" }
    val out = java.io.File(args[0])
    out.parentFile?.mkdirs()
    out.writeText(parentTokensCss())
}
