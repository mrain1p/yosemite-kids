package io.yosemitekids.hub

import io.yosemitekids.app.data.PlaybackCache
import io.yosemitekids.app.data.SyncCadence
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The hub keeps step with a phone, by reading the phone's numbers.
 *
 * Its crawl period and master tick are the device worker's backstop, so its
 * footprint on YouTube is one phone's and its heartbeat is never later; its
 * stream cache lives as long as the player's. Each was a second spelling
 * whose KDoc vouched for the first (guard 106).
 */
class HubCadenceTest {

    @Test
    fun theHubKeepsStepWithAPhone() {
        assertEquals(SyncCadence.BACKSTOP_MS, HubCrawl.PERIOD_MS)
        assertEquals(SyncCadence.BACKSTOP_MS, HubMaster.TICK_MS)
    }

    @Test
    fun theBrowserKeepsAStreamAsLongAsAPhoneDoes() {
        assertEquals(PlaybackCache.TTL_MS, HubStream.URL_TTL_MS)
        assertEquals(PlaybackCache.MAX_ENTRIES, HubStream.MAX_CACHED)
    }
}
