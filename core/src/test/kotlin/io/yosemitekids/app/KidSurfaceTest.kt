package io.yosemitekids.app

import io.yosemitekids.app.ui.KidFace
import io.yosemitekids.app.ui.KidSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The manifest as values: its caps, its television list and its empty lines.
 * Guard 111 holds the faces to what this file proves the manifest says.
 */
class KidSurfaceTest {

    @Test
    fun `every cap is named for itself and bounds a surface`() {
        val caps = listOf(
            KidSurface.ROW_PREVIEW to "ROW_PREVIEW",
            KidSurface.HISTORY_MAX to "HISTORY_MAX",
            KidSurface.SAVED_MAX to "SAVED_MAX",
            KidSurface.YOU_PAGE_MAX to "YOU_PAGE_MAX",
            KidSurface.QUEUE_MAX to "QUEUE_MAX"
        )
        val bounding = KidSurface.surfaces.flatMap { it.caps }.toSet()
        caps.forEach { (cap, name) ->
            // Guard 111 reads the declaration by that name.
            assertEquals(name, cap.name)
            assertTrue("$name bounds no surface", cap in bounding)
        }
    }

    @Test
    fun `the television's list is the app's surfaces less what it skips`() {
        val tv = KidSurface.forTv()
        val ids = tv.map { it.id }
        assertTrue(ids.containsAll(listOf("home", "channels", "you", "search-page")))
        assertFalse(tv.any { it.face == KidFace.WEB || !it.onTv })
        assertFalse("time-today" in ids)
    }

    @Test
    fun `an empty line splits into what is missing and the gesture that fills it`() {
        val search = KidSurface.surface("search-results")
        assertEquals("Nothing with that name in your channels.", search.emptyHeadline)
        assertEquals("Try another word.", search.emptyHint)
        KidSurface.surfaces.filter { it.emptyText.isNotBlank() }.forEach { s ->
            val joined = if (s.emptyHint.isBlank()) s.emptyHeadline else s.emptyHeadline + " " + s.emptyHint
            assertEquals(s.id, s.emptyText, joined)
        }
    }

    @Test
    fun `every shelf a child fills says the gesture that fills it`() {
        (KidSurface.YOU_SHELVES + listOf("search-results", "watched-videos")).forEach { id ->
            assertTrue("$id names no gesture", KidSurface.surface(id).emptyHint.isNotBlank())
        }
    }
}
