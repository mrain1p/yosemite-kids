package io.yosemitekids.app

import io.yosemitekids.app.data.LanServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The address in the pairing QR is one the phone can reach. Addresses are the documentation ranges. */
class LanIpPickTest {
    private val nat = "eth1" to "10.0.2.15"
    private val wifi = "wlan0" to "192.0.2.28"

    @Test fun `wifi beats the emulator's own network, listed either way round`() {
        assertEquals(wifi.second, LanServer.pickLanIp(listOf(nat, wifi)))
        assertEquals(wifi.second, LanServer.pickLanIp(listOf(wifi, nat)))
    }

    @Test fun `the emulator's network is used when it is all there is`() {
        assertEquals(nat.second, LanServer.pickLanIp(listOf(nat)))
        assertNull(LanServer.pickLanIp(emptyList()))
    }

    @Test fun `wifi and ethernet beat an interface nobody has heard of`() {
        assertEquals("192.0.2.5", LanServer.pickLanIp(listOf("rmnet0" to "198.51.100.1", "eth0" to "192.0.2.5")))
    }
}
