package dev.phonemcp.mcp

import io.ktor.http.ContentType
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
import io.ktor.server.response.respondText
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.http.HttpMethod

/**
 * Plain HTTP on 127.0.0.1 only. The tunnel (cloudflared, on the same phone) provides HTTPS.
 * Only POST to /mcp/<secret> is served. Any other path gets an empty 404, so the endpoint
 * can't be found by probing, and the secret never goes into a log.
 */
class HttpServer(
    private val port: Int,
    private val secret: () -> String,
    private val handler: McpHandler,
    private val onRequest: () -> Unit,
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
        if (!Secrets.pathMatches(call.request.path(), secret())) {
            call.respond(HttpStatusCode.NotFound, "")
            return
        }
        onRequest()
        when (call.request.httpMethod) {
            HttpMethod.Post -> {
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

    fun stop() {
        server?.stop(200, 1000)
        server = null
    }
}
