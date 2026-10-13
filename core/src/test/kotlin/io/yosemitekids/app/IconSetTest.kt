package io.yosemitekids.app

import io.yosemitekids.app.ui.IconSet
import io.yosemitekids.app.ui.KidSurface
import io.yosemitekids.app.ui.kidTokensCss
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The icon set every face draws from: a name the set lacks is a failed test
 * here, not a blank square on one face.
 */
class IconSetTest {

    @Test
    fun `paths are svg path data and names are kebab-case`() {
        for ((name, path) in IconSet.paths) {
            assertTrue("$name is not kebab-case", Regex("[a-z]+(-[a-z]+)*").matches(name))
            assertTrue("$name's path does not start with a move", path.first() == 'M' || path.first() == 'm')
            assertTrue(
                "$name's path holds something that is not path data",
                Regex("[MmLlHhVvCcSsQqTtAaZz0-9., -]+").matches(path)
            )
        }
        assertEquals(IconSet.paths.size, IconSet.names.size)
        assertTrue(IconSet.MIRRORED.all { it in IconSet.names })
    }

    @Test
    fun `the moon is the shape the app has always drawn`() {
        // YosemiteIcons.Moon's path before it moved here, verbatim.
        assertEquals(
            "M12 3c-4.97 0-9 4.03-9 9s4.03 9 9 9 9-4.03 9-9c0-.46-.04-.92-.1-1.36-.98 1.37-2.58 2.26-4.4 2.26-2.98 0-5.4-2.42-5.4-5.4 0-1.81.89-3.42 2.26-4.4-.44-.06-.9-.1-1.36-.1z",
            IconSet.path("moon")
        )
        assertEquals("M8 5v14l11-7z", IconSet.path("play"))
    }

    @Test
    fun `the css url is a quiet data uri`() {
        val url = IconSet.cssUrl("lock")
        assertTrue(url.startsWith("url(\"data:image/svg+xml,"))
        assertTrue(url.contains(IconSet.path("lock")))
        assertFalse("a # ends a data URI early", url.contains('#'))
        assertFalse("raw markup in a url()", url.contains('<') || url.contains('>'))
        assertEquals("only the url's own two quotes", 2, url.count { it == '"' })
    }

    @Test
    fun `every surface's icon is a name in the set`() {
        // A shelf's icon used to be an emoji, a different picture in every
        // font a device ships. Now it is a name, and a name the set lacks
        // would be a blank square on the browser and the lock on the app.
        for (s in KidSurface.surfaces) {
            if (s.icon.isNotBlank()) assertTrue("${s.id}'s icon ${s.icon} is not in IconSet", s.icon in IconSet.names)
        }
        assertEquals("favorite", KidSurface.surface("favorites").icon)
    }

    @Test
    fun `the shapes the kid chrome took from material-icons-core are Material's`() {
        // Transcribed from Material's own path data; the house and the heart
        // are the two a child sees on every screen, so they are pinned.
        assertEquals("M10 20v-6h4v6h5v-8h3L12 3 2 12h3v8z", IconSet.path("home"))
        assertTrue(IconSet.path("favorite").startsWith("M12 21.35l-1.45-1.32"))
        // ic_launcher.xml's triangle on the 24 grid: 0.38, 0.28 / 0.76, 0.5 / 0.38, 0.72.
        assertEquals("M9.12 6.72L18.24 12 9.12 17.28z", IconSet.path("mark"))
        assertEquals(setOf("back"), IconSet.MIRRORED)
    }

    @Test
    fun `the stylesheet carries every icon`() {
        val css = kidTokensCss()
        for (name in IconSet.names) {
            assertTrue("kid-tokens.css has no --yk-icon-$name", "--yk-icon-$name: url(" in css)
        }
    }
}
