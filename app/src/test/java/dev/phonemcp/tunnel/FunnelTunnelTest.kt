package dev.phonemcp.tunnel

import org.junit.Assert.assertEquals
import org.junit.Test

class FunnelTunnelTest {
    @Test fun hostnameIsMadeDnsSafe() {
        assertEquals("phone-mcp", FunnelTunnel.cleanHostname("phone-mcp"))
        assertEquals("my-pixel-9", FunnelTunnel.cleanHostname("My Pixel 9"))
        assertEquals("phone-mcp", FunnelTunnel.cleanHostname("  "))
        assertEquals("a-b", FunnelTunnel.cleanHostname("-a_b-"))
        assertEquals(63, FunnelTunnel.cleanHostname("x".repeat(100)).length)
    }
}
