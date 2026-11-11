package io.yosemitekids.app

import io.yosemitekids.app.data.Source
import io.yosemitekids.app.data.SourceKind
import io.yosemitekids.app.ui.KidSurface
import io.yosemitekids.app.ui.NOTHING_HERE_YET
import io.yosemitekids.app.ui.Screen
import io.yosemitekids.app.ui.emptyLineFor
import io.yosemitekids.app.ui.surfaceOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which KidSurface each Screen draws, and what an empty one says. The phone
 * and the television take both from the manifest through surfaceOf and
 * emptyLineFor; this holds that mapping to the manifest's own `screen` field.
 */
class ScreenSurfaceTest {

    private val src = Source("c1", "https://youtube.com/c1", "A channel", null, SourceKind.CHANNEL)

    private val everyScreen: List<Screen> = listOf(
        Screen.Home, Screen.Channels, Screen.Search, Screen.ChannelVideos(src),
        Screen.WatchedVideos(src), Screen.Playlists(src), Screen.Surprise, Screen.Watchlist,
        Screen.WatchLater, Screen.Downloads, Screen.Queue, Screen.History, Screen.You,
        Screen.SearchResults("x")
    )

    @Test
    fun `every screen names the surface the manifest says it draws`() {
        assertEquals(14, everyScreen.map { it::class }.toSet().size)
        everyScreen.filter { it != Screen.Downloads }.forEach { s ->
            assertEquals(s::class.simpleName, surfaceOf(s)?.screen)
        }
        assertNull(surfaceOf(Screen.Downloads))
        assertTrue("Downloads" in KidSurface.NOT_A_SURFACE)
    }

    @Test
    fun `an empty screen says the manifest's line`() {
        mapOf(
            Screen.History to "history",
            Screen.Watchlist to "favorites",
            Screen.WatchLater to "watch-later",
            Screen.Queue to "up-next",
            Screen.SearchResults("x") to "search-results",
            Screen.WatchedVideos(src) to "watched-videos"
        ).forEach { (screen, id) ->
            assertEquals(KidSurface.surface(id).emptyText, emptyLineFor(screen))
        }
        assertEquals(NOTHING_HERE_YET, emptyLineFor(Screen.Surprise))
    }
}
