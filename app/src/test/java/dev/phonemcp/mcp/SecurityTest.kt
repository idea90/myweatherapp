package dev.phonemcp.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityTest {
    @Test fun secretIs256BitUrlSafe() {
        val s = Secrets.newSecret()
        assertEquals(43, s.length)
        assertTrue(s.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertNotEquals(s, Secrets.newSecret())
    }

    @Test fun onlyExactPathMatches() {
        val s = Secrets.newSecret()
        assertTrue(Secrets.pathMatches("/mcp/$s", s))
        assertTrue(Secrets.pathMatches("/mcp/$s/", s))
        assertTrue(Secrets.pathMatches("/mcp/$s?x=1", s))
        assertFalse(Secrets.pathMatches("/mcp/", s))
        assertFalse(Secrets.pathMatches("/mcp/${s.dropLast(1)}", s))
        assertFalse(Secrets.pathMatches("/mcp/${s}x", s))
        assertFalse(Secrets.pathMatches("/.well-known/oauth-protected-resource/mcp/$s", s))
        assertFalse(Secrets.pathMatches("/MCP/$s", s))
    }

    @Test fun shortSecretNeverMatches() {
        assertFalse(Secrets.pathMatches("/mcp/abc", "abc"))
        assertFalse(Secrets.pathMatches("/mcp/", ""))
    }

    @Test fun guardBlocksDefaultsAndSelf() {
        val g = AppGuard.default("dev.phonemcp")
        assertNotNull(g.reasonBlocked("dev.phonemcp"))
        assertNotNull(g.reasonBlocked("com.topjohnwu.magisk"))
        assertNotNull(g.reasonBlocked("com.x8bit.bitwarden"))
        assertNotNull(g.reasonBlocked("com.beemdevelopment.aegis"))
        assertNotNull(g.reasonBlocked("com.android.settings"))
        assertNull(g.reasonBlocked("org.lichess.mobileV2"))
        assertNull(g.reasonBlocked(null))
    }
}
