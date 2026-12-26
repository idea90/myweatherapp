package dev.phonemcp.mcp

import dev.phonemcp.link.Caller
import dev.phonemcp.link.LinkBook
import dev.phonemcp.oauth.AuthRequest
import dev.phonemcp.oauth.AuthStatus
import dev.phonemcp.oauth.AuthorizeOutcome
import dev.phonemcp.oauth.OAuthPages
import dev.phonemcp.oauth.OAuthReply
import dev.phonemcp.oauth.OAuthServer
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Plain HTTP on 127.0.0.1 only. The tunnel (cloudflared or the Tailscale helper, on the same phone) provides HTTPS.
 *
 * Secret mode (default): only POST to /mcp/<secret> is served. Any other path gets an empty 404, so the
 * endpoint can't be found by probing, and the secret never goes into a log.
 *
 * Sign-in mode ([oauth] set): the MCP endpoint is /mcp and needs a Bearer token from the built-in OAuth
 * server, which also answers the discovery, registration, authorize and token endpoints.
 *
 * Apps connected on this phone ([links] set) use /local with the pass they were given, in either mode.
 */
class HttpServer(
    private val port: Int,
    private val secret: () -> String,
    private val handler: McpHandler,
    private val onRequest: () -> Unit,
    private val oauth: OAuthServer? = null,
    /** The public https base URL (no path) once the tunnel knows it. */
    private val publicBase: () -> String? = { null },
    /** A sign-in started: ask the user on the phone, then call [OAuthServer.decide]. */
    private val onAuthorize: (AuthRequest) -> Unit = {},
    private val links: LinkBook? = null,
    /** Answers connected apps; the argument says whether the AI watches video instead of screenshots. */
    private val appHandler: (video: Boolean) -> McpHandler = { handler },
) {
    private var server: EmbeddedServer<*, *>? = null

    fun start() {
        server = embeddedServer(CIO, port = port, host = "127.0.0.1") {
            routing {
                route("{...}") {
                    handle { serve(call) }
                }
            }
        }.start(wait = false)
    }

    private suspend fun serve(call: ApplicationCall) {
        if (links != null && call.request.path() == LinkBook.PATH && LinkBook.isLocalHost(call.request.headers["Host"])) return serveApp(call, links)
        val o = oauth
        if (o != null) return serveSignIn(call, o)
        if (!Secrets.pathMatches(call.request.path(), secret())) {
            call.respond(HttpStatusCode.NotFound, "")
            return
        }
        serveMcp(call)
    }

    /** Refuses a body bigger than [max] bytes (by its declared length), so one request can't use up the memory. */
    private suspend fun tooBig(call: ApplicationCall, max: Long): Boolean {
        val len = call.request.headers["Content-Length"]?.toLongOrNull() ?: return false
        if (len <= max) return false
        call.respondText("""{"error":"too_large"}""", ContentType.Application.Json, HttpStatusCode.PayloadTooLarge)
        return true
    }

    private suspend fun serveApp(call: ApplicationCall, links: LinkBook) {
        val app = links.appFor(call.request.headers["Authorization"])
        if (app == null) {
            call.response.header("WWW-Authenticate", "Bearer")
            call.respond(HttpStatusCode.Unauthorized, "")
            return
        }
        val video = call.request.queryParameters["view"] == "video"
        withContext(Caller(app.pkg, app.name, video)) { serveMcp(call, appHandler(video)) }
    }

    private suspend fun serveMcp(call: ApplicationCall, handler: McpHandler = this.handler) {
        onRequest()
        when (call.request.httpMethod) {
            HttpMethod.Post -> {
                if (tooBig(call, 8L * 1024 * 1024)) return
                val reply = handler.handlePost(call.receiveText(), call.request.headers["MCP-Protocol-Version"])
                if (reply.body == null) call.respond(HttpStatusCode.fromValue(reply.status), "")
                else call.respondText(reply.body, ContentType.Application.Json, HttpStatusCode.fromValue(reply.status))
            }
            // No server-to-client stream: GET is not offered (allowed by the spec). DELETE: there are no sessions.
            else -> {
                call.response.header("Allow", "POST")
                call.respond(HttpStatusCode.MethodNotAllowed, "")
            }
        }
    }

    private fun baseUrl(call: ApplicationCall): String {
        publicBase()?.let { return it.trimEnd('/') }
        val host = call.request.headers["Host"] ?: "127.0.0.1:$port"
        val local = host.startsWith("127.0.0.1") || host.startsWith("localhost")
        return (if (local) "http://" else "https://") + host
    }

    private suspend fun reply(call: ApplicationCall, r: OAuthReply) {
        call.response.header("Cache-Control", "no-store")
        call.respondText(r.body, ContentType.parse(r.contentType), HttpStatusCode.fromValue(r.status))
    }

    private suspend fun html(call: ApplicationCall, status: Int, body: String) {
        call.response.header("Cache-Control", "no-store")
        call.response.header("X-Frame-Options", "DENY")
        call.respondText(body, ContentType.Text.Html.withParameter("charset", "utf-8"), HttpStatusCode.fromValue(status))
    }

    private suspend fun serveSignIn(call: ApplicationCall, o: OAuthServer) {
        val path = call.request.path().removeSuffix("/").ifEmpty { "/" }
        val method = call.request.httpMethod
        val base = baseUrl(call)
        when {
            method == HttpMethod.Get && (path == "/.well-known/oauth-protected-resource" || path == "/.well-known/oauth-protected-resource/mcp") ->
                reply(call, o.protectedResourceMetadata(base))
            method == HttpMethod.Get && path == "/.well-known/oauth-authorization-server" ->
                reply(call, o.authorizationServerMetadata(base))
            method == HttpMethod.Post && path == "/register" -> { if (tooBig(call, 64 * 1024)) return; reply(call, o.register(call.receiveText())) }
            method == HttpMethod.Get && path == "/authorize" -> {
                val q = call.request.queryParameters.entries().associate { it.key to it.value.firstOrNull().orEmpty() }
                when (val r = o.authorize(q)) {
                    is AuthorizeOutcome.Pending -> { onAuthorize(r.request); html(call, 200, OAuthPages.waiting(r.request)) }
                    is AuthorizeOutcome.RedirectError -> call.respondRedirect(r.url, permanent = false)
                    is AuthorizeOutcome.BadRequest -> html(call, 400, OAuthPages.error(r.message))
                }
            }
            method == HttpMethod.Get && path == "/authorize/status" -> {
                val s = o.status(call.request.queryParameters["id"].orEmpty())
                val body = buildJsonObject {
                    when (s) {
                        AuthStatus.Waiting -> put("status", "waiting")
                        is AuthStatus.Approved -> { put("status", "approved"); put("redirect", s.redirectUrl) }
                        is AuthStatus.Denied -> { put("status", "denied"); put("redirect", s.redirectUrl) }
                        AuthStatus.Expired -> put("status", "expired")
                        AuthStatus.Unknown -> put("status", "unknown")
                    }
                }.toString()
                reply(call, OAuthReply(200, body))
            }
            method == HttpMethod.Post && path == "/token" -> { if (tooBig(call, 64 * 1024)) return; reply(call, o.token(OAuthServer.parseForm(call.receiveText()))) }
            path == "/mcp" -> {
                if (!o.validate(call.request.headers["Authorization"])) {
                    call.response.header("WWW-Authenticate", o.challenge(base))
                    call.respondText("""{"error":"invalid_token"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                } else serveMcp(call)
            }
            else -> call.respond(HttpStatusCode.NotFound, "")
        }
    }

    fun stop() {
        server?.stop(200, 1000)
        server = null
    }
}
