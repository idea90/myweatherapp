package dev.phonemcp.oauth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthServerTest {
    private var now = 1_000_000L
    private val storage = MemoryStorage()
    private fun server() = OAuthServer(storage, clock = { now })
    private val verifier = "a".repeat(20) + "B".repeat(20) + "-._~123"
    private val redirect = "https://claude.ai/api/mcp/auth_callback"

    private fun obj(body: String) = Json.parseToJsonElement(body) as JsonObject
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    private fun register(o: OAuthServer): String {
        val r = o.register("""{"client_name":"Claude <b>","redirect_uris":["$redirect"]}""")
        assertEquals(201, r.status)
        return obj(r.body).s("client_id")!!
    }

    private fun authorize(o: OAuthServer, client: String, extra: Map<String, String> = emptyMap()) = o.authorize(mapOf(
        "response_type" to "code", "client_id" to client, "redirect_uri" to redirect, "state" to "xyz",
        "code_challenge" to OAuthServer.s256(verifier), "code_challenge_method" to "S256",
    ) + extra)

    private fun codeFrom(url: String) = OAuthServer.parseForm(url.substringAfter('?'))["code"]!!

    @Test fun fullFlowWithRefreshAndPersistence() {
        val o = server()
        val client = register(o)
        val pending = authorize(o, client) as AuthorizeOutcome.Pending
        assertEquals(6, pending.request.pairingCode.length)
        assertEquals(AuthStatus.Waiting, o.status(pending.request.id))
        o.decide(pending.request.id, true)
        val approved = o.status(pending.request.id) as AuthStatus.Approved
        assertTrue(approved.redirectUrl.startsWith("$redirect?code="))
        assertTrue(approved.redirectUrl.endsWith("&state=xyz"))
        val code = codeFrom(approved.redirectUrl)

        // Wrong verifier fails, and the code is then used up.
        assertEquals(400, o.token(mapOf("grant_type" to "authorization_code", "code" to code, "code_verifier" to "x".repeat(43))).status)
        assertEquals(400, o.token(mapOf("grant_type" to "authorization_code", "code" to code, "code_verifier" to verifier)).status)

        val p2 = authorize(o, client) as AuthorizeOutcome.Pending
        o.decide(p2.request.id, true)
        val code2 = codeFrom((o.status(p2.request.id) as AuthStatus.Approved).redirectUrl)
        val t = o.token(mapOf("grant_type" to "authorization_code", "code" to code2, "code_verifier" to verifier,
            "client_id" to client, "redirect_uri" to redirect))
        assertEquals(200, t.status)
        val access = obj(t.body).s("access_token")!!
        val refresh = obj(t.body).s("refresh_token")!!
        assertTrue(o.validate("Bearer $access"))
        assertFalse(o.validate("Bearer $refresh"))
        assertFalse(o.validate(access))
        assertEquals(1, o.signedInCount())

        // A restarted server still knows the token (only hashes are stored).
        assertFalse(storage.value!!.contains(access))
        val o2 = server()
        assertTrue(o2.validate("Bearer $access"))

        // Refresh rotates: the old refresh token stops working.
        val r = o2.token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to client))
        assertEquals(200, r.status)
        assertEquals(400, o2.token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh)).status)

        // Access tokens expire.
        now += OAuthServer.ACCESS_TTL_MS + 1
        assertFalse(o2.validate("Bearer ${obj(r.body).s("access_token")}"))

        o2.signOutAll()
        assertEquals(0, o2.signedInCount())
    }

    @Test fun denyAndBadRequests() {
        val o = server()
        val client = register(o)
        val p = authorize(o, client) as AuthorizeOutcome.Pending
        o.decide(p.request.id, false)
        assertTrue((o.status(p.request.id) as AuthStatus.Denied).redirectUrl.contains("error=access_denied"))

        assertTrue(o.authorize(mapOf("client_id" to "nope")) is AuthorizeOutcome.BadRequest)
        assertTrue(authorize(o, client, mapOf("redirect_uri" to "https://evil.example/cb")) is AuthorizeOutcome.BadRequest)
        assertTrue(authorize(o, client, mapOf("code_challenge_method" to "plain")) is AuthorizeOutcome.RedirectError)
        assertTrue(authorize(o, client, mapOf("code_challenge" to "")) is AuthorizeOutcome.RedirectError)
        assertEquals(400, o.register("""{"redirect_uris":["javascript:alert(1)"]}""").status)
        assertEquals(400, o.register("""{"redirect_uris":["http://example.com/cb"]}""").status)
        assertEquals(201, o.register("""{"redirect_uris":["http://localhost:33418/callback"]}""").status)
    }

    @Test fun limitsWaitingSignInsAndExpiresThem() {
        val o = server()
        val client = register(o)
        val a = authorize(o, client) as AuthorizeOutcome.Pending
        authorize(o, client) as AuthorizeOutcome.Pending
        assertTrue(authorize(o, client) is AuthorizeOutcome.RedirectError) // two already waiting
        now += OAuthServer.REQUEST_TTL_MS + 1
        assertEquals(AuthStatus.Expired, o.status(a.request.id))
    }

    @Test fun metadataPointsAtThisServer() {
        val o = server()
        val pr = obj(o.protectedResourceMetadata("https://p.example.com").body)
        assertEquals("https://p.example.com/mcp", pr.s("resource"))
        val asm = obj(o.authorizationServerMetadata("https://p.example.com").body)
        assertEquals("https://p.example.com/token", asm.s("token_endpoint"))
        assertEquals("Bearer resource_metadata=\"https://p.example.com/.well-known/oauth-protected-resource\"", o.challenge("https://p.example.com"))
    }

    @Test fun pagesEscapeClientNames() {
        val r = AuthRequest("ar_1", "c", "<script>x</script>", redirect, null, "c".repeat(43), null, "123456", 0)
        val html = OAuthPages.waiting(r)
        assertFalse(html.contains("<script>x</script>"))
        assertTrue(html.contains("&lt;script&gt;"))
        assertTrue(html.contains("123 456"))
    }
}
