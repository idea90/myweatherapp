package dev.phonemcp.oauth

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Where the OAuth state (registered clients, token hashes) is kept: one JSON string. */
interface OAuthStorage {
    fun load(): String?
    fun save(state: String)
}

class MemoryStorage : OAuthStorage {
    @Volatile var value: String? = null
    override fun load() = value
    override fun save(state: String) { value = state }
}

/** A sign-in waiting for the user's OK on the phone. [code] is shown in the browser and on the phone so they can compare. */
data class AuthRequest(
    val id: String,
    val clientId: String,
    val clientName: String,
    val redirectUri: String,
    val state: String?,
    val codeChallenge: String,
    val resource: String?,
    val pairingCode: String,
    val createdAt: Long,
)

sealed class AuthorizeOutcome {
    /** Show the waiting page; ask the user on the phone. */
    data class Pending(val request: AuthRequest) : AuthorizeOutcome()
    /** Send the browser back to the client with an OAuth error. */
    data class RedirectError(val url: String) : AuthorizeOutcome()
    /** The request can't even be sent back (unknown client or redirect address): show an error page. */
    data class BadRequest(val message: String) : AuthorizeOutcome()
}

sealed class AuthStatus {
    object Waiting : AuthStatus()
    data class Approved(val redirectUrl: String) : AuthStatus()
    data class Denied(val redirectUrl: String) : AuthStatus()
    object Expired : AuthStatus()
    object Unknown : AuthStatus()
}

/** An HTTP answer: status, content type, body. */
data class OAuthReply(val status: Int, val body: String, val contentType: String = "application/json")

/**
 * A small OAuth 2.1 authorization server built into Phone MCP, so Claude's custom connectors can sign in
 * instead of carrying a secret in the URL. It implements what MCP clients use: protected resource
 * metadata (RFC 9728), authorization server metadata (RFC 8414), dynamic client registration (RFC 7591),
 * the authorization code flow with PKCE (S256 only) and refresh tokens.
 *
 * There are no passwords: the user approves each sign-in on the phone itself, after checking that the
 * code in the browser matches the one in the prompt. Tokens are random 256-bit strings; only their
 * SHA-256 hashes are stored. Pure Kotlin, unit tested; the HTTP layer and the phone prompt are outside.
 */
class OAuthServer(
    private val storage: OAuthStorage,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    companion object {
        const val ACCESS_TTL_MS = 24 * 60 * 60_000L
        const val REFRESH_TTL_MS = 90L * 24 * 60 * 60_000L
        const val CODE_TTL_MS = 5 * 60_000L
        const val REQUEST_TTL_MS = 3 * 60_000L
        const val MAX_CLIENTS = 50
        const val MAX_PENDING = 2
        const val MAX_AUTHORIZE_PER_HOUR = 10
        const val MAX_REGISTER_PER_HOUR = 30
        private val json = Json { ignoreUnknownKeys = true }

        fun sha256Hex(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        fun s256(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        /** Parses application/x-www-form-urlencoded text (also a query string). */
        fun parseForm(body: String): Map<String, String> = body.split('&').filter { it.isNotEmpty() }.associate { part ->
            val k = part.substringBefore('=')
            val v = part.substringAfter('=', "")
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        /** A redirect address a client may register: https anywhere, or http on this computer (CLI clients). */
        fun validRedirect(uri: String): Boolean {
            if (uri.length > 500 || '#' in uri || uri.any { it.isWhitespace() }) return false
            if (uri.startsWith("https://") && uri.length > "https://".length + 2) return true
            val local = Regex("""^http://(localhost|127\.0\.0\.1|\[::1])(:\d{1,5})?(/.*)?$""")
            return local.matches(uri)
        }
    }

    private class Client(val id: String, val name: String, val redirects: List<String>, val createdAt: Long)
    private class Token(val clientId: String, val refresh: Boolean, val expiresAt: Long)
    private class Code(val request: AuthRequest, val expiresAt: Long)
    private class Pending(val request: AuthRequest, var decision: Boolean?, var code: String? = null)

    private val lock = Any()
    private val clients = LinkedHashMap<String, Client>()
    private val tokens = HashMap<String, Token>()
    private val codes = HashMap<String, Code>()
    private val pending = LinkedHashMap<String, Pending>()
    private val recentAuthorize = ArrayDeque<Long>()
    private val recentRegister = ArrayDeque<Long>()

    init { load() }

    // ---------- metadata ----------

    fun protectedResourceMetadata(base: String): OAuthReply = OAuthReply(200, buildJsonObject {
        put("resource", "$base/mcp")
        putJsonArray("authorization_servers") { add(JsonPrimitive(base)) }
        putJsonArray("bearer_methods_supported") { add(JsonPrimitive("header")) }
        put("resource_name", "Phone MCP")
    }.toString())

    fun authorizationServerMetadata(base: String): OAuthReply = OAuthReply(200, buildJsonObject {
        put("issuer", base)
        put("authorization_endpoint", "$base/authorize")
        put("token_endpoint", "$base/token")
        put("registration_endpoint", "$base/register")
        putJsonArray("response_types_supported") { add(JsonPrimitive("code")) }
        putJsonArray("grant_types_supported") { add(JsonPrimitive("authorization_code")); add(JsonPrimitive("refresh_token")) }
        putJsonArray("code_challenge_methods_supported") { add(JsonPrimitive("S256")) }
        putJsonArray("token_endpoint_auth_methods_supported") { add(JsonPrimitive("none")) }
        putJsonArray("scopes_supported") { add(JsonPrimitive("phone")) }
    }.toString())

    /** The WWW-Authenticate value for a 401 from the MCP endpoint. */
    fun challenge(base: String) = "Bearer resource_metadata=\"$base/.well-known/oauth-protected-resource\""

    // ---------- registration ----------

    fun register(body: String): OAuthReply {
        val o = runCatching { json.parseToJsonElement(body) as JsonObject }.getOrNull()
            ?: return error(400, "invalid_client_metadata", "Expected a JSON object")
        val redirects = (o["redirect_uris"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        if (redirects.isEmpty() || redirects.size > 10) return error(400, "invalid_redirect_uri", "Give one to ten redirect_uris")
        redirects.firstOrNull { !validRedirect(it) }?.let { return error(400, "invalid_redirect_uri", "Not allowed: $it") }
        val name = ((o["client_name"] as? JsonPrimitive)?.contentOrNull ?: "Unnamed app").take(80)
        val now = clock()
        val c = Client("pmc_" + randomToken(16), name, redirects, now)
        synchronized(lock) {
            // Anyone who finds the address can register: limit how often, and never push out a client that
            // is signed in (that would sign the user's real connector out).
            while (recentRegister.isNotEmpty() && now - recentRegister.first() > 60 * 60_000L) recentRegister.removeFirst()
            if (recentRegister.size >= MAX_REGISTER_PER_HOUR) return error(429, "temporarily_unavailable", "Too many registrations. Try again later.")
            expireLocked(now)
            val signedIn = tokens.values.map { it.clientId }.toSet()
            if (clients.size >= MAX_CLIENTS) {
                val spare = clients.keys.firstOrNull { it !in signedIn }
                    ?: return error(429, "temporarily_unavailable", "Too many apps are signed in to Phone MCP.")
                clients.remove(spare)
            }
            recentRegister.addLast(now)
            clients[c.id] = c
            save()
        }
        return OAuthReply(201, buildJsonObject {
            put("client_id", c.id)
            put("client_name", c.name)
            put("client_id_issued_at", c.createdAt / 1000)
            putJsonArray("redirect_uris") { redirects.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("grant_types") { add(JsonPrimitive("authorization_code")); add(JsonPrimitive("refresh_token")) }
            putJsonArray("response_types") { add(JsonPrimitive("code")) }
            put("token_endpoint_auth_method", "none")
        }.toString())
    }

    // ---------- authorization ----------

    fun authorize(q: Map<String, String>): AuthorizeOutcome {
        val client = synchronized(lock) { clients[q["client_id"].orEmpty()] }
            ?: return AuthorizeOutcome.BadRequest("This app isn't registered with Phone MCP. Remove the connector in Claude and add it again.")
        val redirect = q["redirect_uri"] ?: client.redirects.singleOrNull()
            ?: return AuthorizeOutcome.BadRequest("The app didn't say where to send you back (redirect_uri).")
        if (redirect !in client.redirects) return AuthorizeOutcome.BadRequest("The app asked to send you back to an address it didn't register.")
        val state = q["state"]
        fun fail(err: String, desc: String) = AuthorizeOutcome.RedirectError(withParams(redirect,
            listOfNotNull("error" to err, "error_description" to desc, state?.let { "state" to it })))
        if (q["response_type"] != "code") return fail("unsupported_response_type", "Only response_type=code is supported")
        val challenge = q["code_challenge"].orEmpty()
        if (challenge.length !in 43..128) return fail("invalid_request", "PKCE code_challenge is required")
        if ((q["code_challenge_method"] ?: "plain") != "S256") return fail("invalid_request", "Only code_challenge_method=S256 is supported")
        val now = clock()
        synchronized(lock) {
            expireLocked(now)
            while (recentAuthorize.isNotEmpty() && now - recentAuthorize.first() > 60 * 60_000L) recentAuthorize.removeFirst()
            if (recentAuthorize.size >= MAX_AUTHORIZE_PER_HOUR || pending.values.count { it.decision == null && now - it.request.createdAt <= REQUEST_TTL_MS } >= MAX_PENDING)
                return fail("temporarily_unavailable", "Too many sign-in attempts. Try again later.")
            recentAuthorize.addLast(now)
            val req = AuthRequest("ar_" + randomToken(16), client.id, client.name, redirect, state, challenge, q["resource"],
                pairingCode(), now)
            pending[req.id] = Pending(req, null)
            return AuthorizeOutcome.Pending(req)
        }
    }

    /** The user answered on the phone. */
    fun decide(id: String, approved: Boolean) {
        synchronized(lock) {
            val p = pending[id] ?: return
            if (p.decision != null) return
            p.decision = approved
            if (approved) {
                val code = randomToken(32)
                p.code = code
                codes[code] = Code(p.request, clock() + CODE_TTL_MS)
            }
        }
    }

    fun status(id: String): AuthStatus {
        synchronized(lock) {
            expireLocked(clock())
            val p = pending[id] ?: return AuthStatus.Unknown
            val r = p.request
            return when (p.decision) {
                null -> if (clock() - r.createdAt > REQUEST_TTL_MS) AuthStatus.Expired else AuthStatus.Waiting
                true -> AuthStatus.Approved(withParams(r.redirectUri, listOfNotNull("code" to p.code!!, r.state?.let { "state" to it })))
                false -> AuthStatus.Denied(withParams(r.redirectUri, listOfNotNull("error" to "access_denied",
                    "error_description" to "The user said no on the phone", r.state?.let { "state" to it })))
            }
        }
    }

    // ---------- tokens ----------

    fun token(form: Map<String, String>): OAuthReply {
        val now = clock()
        return when (form["grant_type"]) {
            "authorization_code" -> synchronized(lock) {
                expireLocked(now)
                val code = codes.remove(form["code"].orEmpty()) ?: return error(400, "invalid_grant", "Unknown or used code")
                val r = code.request
                if (form["client_id"] != null && form["client_id"] != r.clientId) return error(400, "invalid_grant", "Code was issued to another client")
                if (form["redirect_uri"] != null && form["redirect_uri"] != r.redirectUri) return error(400, "invalid_grant", "redirect_uri doesn't match")
                val verifier = form["code_verifier"].orEmpty()
                if (verifier.length !in 43..128 || s256(verifier) != r.codeChallenge) return error(400, "invalid_grant", "PKCE verification failed")
                if (clients[r.clientId] == null) return error(400, "invalid_client", "Client no longer registered")
                issueLocked(r.clientId, now)
            }
            "refresh_token" -> synchronized(lock) {
                expireLocked(now)
                val hash = sha256Hex(form["refresh_token"].orEmpty())
                val t = tokens[hash]?.takeIf { it.refresh } ?: return error(400, "invalid_grant", "Unknown or expired refresh token")
                if (form["client_id"] != null && form["client_id"] != t.clientId) return error(400, "invalid_grant", "Token was issued to another client")
                if (clients[t.clientId] == null) return error(400, "invalid_client", "Client no longer registered")
                tokens.remove(hash) // rotate
                issueLocked(t.clientId, now)
            }
            else -> error(400, "unsupported_grant_type", "Use authorization_code or refresh_token")
        }
    }

    private fun issueLocked(clientId: String, now: Long): OAuthReply {
        val access = randomToken(32)
        val refresh = randomToken(32)
        tokens[sha256Hex(access)] = Token(clientId, false, now + ACCESS_TTL_MS)
        tokens[sha256Hex(refresh)] = Token(clientId, true, now + REFRESH_TTL_MS)
        save()
        return OAuthReply(200, buildJsonObject {
            put("access_token", access)
            put("token_type", "Bearer")
            put("expires_in", ACCESS_TTL_MS / 1000)
            put("refresh_token", refresh)
            put("scope", "phone")
        }.toString())
    }

    /** True when the Authorization header carries a valid access token. */
    fun validate(authorization: String?): Boolean {
        val v = authorization?.trim() ?: return false
        if (!v.startsWith("Bearer ", ignoreCase = true)) return false
        val token = v.substring(7).trim()
        if (token.length < 20) return false
        val t = synchronized(lock) { tokens[sha256Hex(token)] } ?: return false
        return !t.refresh && t.expiresAt > clock()
    }

    /** Forgets every client and token: every connector has to sign in again. */
    fun signOutAll() = synchronized(lock) {
        clients.clear(); tokens.clear(); codes.clear(); pending.clear()
        save()
    }

    /** Apps holding a valid refresh token. */
    fun signedInCount(): Int = synchronized(lock) {
        val now = clock()
        tokens.values.filter { it.refresh && it.expiresAt > now }.map { it.clientId }.toSet().size
    }

    // ---------- helpers ----------

    private fun expireLocked(now: Long) {
        codes.entries.removeAll { it.value.expiresAt < now }
        pending.entries.removeAll { now - it.value.request.createdAt > REQUEST_TTL_MS + CODE_TTL_MS }
        if (tokens.entries.removeAll { it.value.expiresAt < now }) save()
    }

    private fun randomToken(bytes: Int): String {
        val b = ByteArray(bytes); random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    private fun pairingCode(): String = (random.nextInt(900_000) + 100_000).toString()

    private fun withParams(uri: String, params: List<Pair<String, String>>): String =
        uri + (if ('?' in uri) "&" else "?") + params.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

    private fun error(status: Int, code: String, description: String) = OAuthReply(status, buildJsonObject {
        put("error", code); put("error_description", description)
    }.toString())

    private fun save() {
        val o = buildJsonObject {
            put("clients", buildJsonArray {
                clients.values.forEach { c ->
                    add(buildJsonObject {
                        put("id", c.id); put("name", c.name); put("at", c.createdAt)
                        putJsonArray("redirects") { c.redirects.forEach { add(JsonPrimitive(it)) } }
                    })
                }
            })
            put("tokens", buildJsonArray {
                tokens.forEach { (hash, t) ->
                    add(buildJsonObject { put("h", hash); put("c", t.clientId); put("r", t.refresh); put("e", t.expiresAt) })
                }
            })
        }
        storage.save(o.toString())
    }

    private fun load() {
        val raw = storage.load() ?: return
        val o = runCatching { json.parseToJsonElement(raw) as JsonObject }.getOrNull() ?: return
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        fun JsonObject.l(k: String) = (this[k] as? JsonPrimitive)?.longOrNull
        (o["clients"] as? JsonArray)?.forEach { e ->
            val c = e as? JsonObject ?: return@forEach
            val id = c.s("id") ?: return@forEach
            clients[id] = Client(id, c.s("name") ?: "", (c["redirects"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(), c.l("at") ?: 0)
        }
        (o["tokens"] as? JsonArray)?.forEach { e ->
            val t = e as? JsonObject ?: return@forEach
            val h = t.s("h") ?: return@forEach
            tokens[h] = Token(t.s("c") ?: return@forEach, t.s("r") == "true", t.l("e") ?: 0)
        }
    }
}
