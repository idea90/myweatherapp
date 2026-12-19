package dev.phonemcp.tunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class NamedTunnelConfigTest {
    private val token = Base64.getEncoder().encodeToString(
        """{"a":"0123456789abcdef0123456789abcdef","t":"11111111-2222-3333-4444-555555555555","s":"c2VjcmV0c2VjcmV0c2VjcmV0c2VjcmV0"}""".toByteArray())

    @Test fun cleansHostnames() {
        assertEquals("phone.example.com", NamedTunnelConfig.cleanHostname("https://Phone.Example.com/mcp"))
        assertEquals("a.b.co", NamedTunnelConfig.cleanHostname(" a.b.co "))
        assertEquals("", NamedTunnelConfig.cleanHostname("localhost"))
        assertEquals("", NamedTunnelConfig.cleanHostname("bad_host.com"))
    }

    @Test fun readsTheTunnelIdFromATokenOrAnInstallCommand() {
        assertEquals("11111111-2222-3333-4444-555555555555", NamedTunnelConfig.tunnelId(token))
        assertEquals(token, NamedTunnelConfig.extractToken("sudo cloudflared service install $token"))
        assertEquals("11111111-2222-3333-4444-555555555555", NamedTunnelConfig.tunnelId("cloudflared.exe service install $token"))
        assertNull(NamedTunnelConfig.tunnelId("not a token"))
        assertNull(NamedTunnelConfig.tunnelId(Base64.getEncoder().encodeToString("""{"a":"x"}""".repeat(5).toByteArray())))
    }
}
