package dev.phonemcp.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** One MCP tool. Implementations live in the device package; this file stays Android-free so it can be unit tested. */
interface Tool {
    val name: String
    val title: String
    val description: String
    val inputSchema: JsonObject
    /** MCP tool annotations (readOnlyHint, destructiveHint, ...). */
    val annotations: JsonObject? get() = null
    suspend fun call(args: JsonObject): ToolResult
}

class ToolResult(val content: List<JsonObject>, val isError: Boolean = false) {
    companion object {
        fun text(s: String) = ToolResult(listOf(Content.text(s)))
        fun error(s: String) = ToolResult(listOf(Content.text(s)), isError = true)
    }
}

object Content {
    fun text(s: String) = buildJsonObject { put("type", "text"); put("text", s) }
    fun image(base64: String, mimeType: String) = buildJsonObject {
        put("type", "image"); put("data", base64); put("mimeType", mimeType)
    }
    /** MCP has no content type for video, so it goes as an embedded file. */
    fun video(base64: String) = buildJsonObject {
        put("type", "resource")
        putJsonObject("resource") { put("uri", "phonemcp://screen.mp4"); put("mimeType", "video/mp4"); put("blob", base64) }
    }
}

/** What the HTTP layer should send back. body == null means no body (202). */
data class HttpReply(val status: Int, val body: String?)

/** One entry of the activity log. Arguments are not stored: they can contain typed text. */
data class ToolCallRecord(val tool: String, val ok: Boolean, val millis: Long, val atEpochMs: Long, val summary: String)

/**
 * MCP over Streamable HTTP, answering every request with a single application/json body (no SSE).
 *
 * Serves both protocol eras on one endpoint, as the 2026-07-28 spec allows for a "dual-era" server:
 *  - Modern (2026-07-28): stateless, every request carries its version in params._meta and the
 *    MCP-Protocol-Version header; the server implements server/discover.
 *  - Legacy (2025-03-26 .. 2025-11-25): initialize handshake first. No session id is issued, which
 *    the legacy spec allows.
 */
class McpHandler(
    private val tools: List<Tool>,
    private val serverName: String,
    private val serverVersion: String,
    private val instructions: String,
    private val onToolCall: (ToolCallRecord) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val MODERN = "2026-07-28"
        val LEGACY = listOf("2025-11-25", "2025-06-18", "2025-03-26")
        const val META_VERSION = "io.modelcontextprotocol/protocolVersion"
        const val META_CAPS = "io.modelcontextprotocol/clientCapabilities"
        const val META_SERVER_INFO = "io.modelcontextprotocol/serverInfo"

        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602
        const val HEADER_MISMATCH = -32020
        const val UNSUPPORTED_VERSION = -32022

        private val json = Json { encodeDefaults = true }
    }

    private val toolsByName = tools.associateBy { it.name }

    private val serverInfo = buildJsonObject { put("name", serverName); put("version", serverVersion) }

    suspend fun handlePost(body: String, protocolHeader: String?): HttpReply {
        val msg = try {
            json.parseToJsonElement(body)
        } catch (e: Exception) {
            return error(400, JsonNull, PARSE_ERROR, "Parse error")
        }
        if (msg !is JsonObject) return error(400, JsonNull, INVALID_REQUEST, "Expected a single JSON-RPC object")

        val method = (msg["method"] as? JsonPrimitive)?.contentOrNull
        val id = msg["id"]
        if (method == null) {
            // A JSON-RPC response from the client. We never send server->client requests, so just accept it.
            return if (msg.containsKey("result") || msg.containsKey("error")) HttpReply(202, null)
            else error(400, id ?: JsonNull, INVALID_REQUEST, "Missing method")
        }
        val isNotification = id == null || id is JsonNull
        val params = msg["params"] as? JsonObject ?: JsonObject(emptyMap())
        val meta = params["_meta"] as? JsonObject
        val metaVersion = (meta?.get(META_VERSION) as? JsonPrimitive)?.contentOrNull

        if (isNotification) return HttpReply(202, null)

        // ---- Legacy handshake ----
        if (method == "initialize") {
            val requested = (params["protocolVersion"] as? JsonPrimitive)?.contentOrNull
            val chosen = if (requested != null && requested in LEGACY) requested else LEGACY.first()
            return ok(id, modern = false, buildJsonObject {
                put("protocolVersion", chosen)
                putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
                put("serverInfo", serverInfo)
                put("instructions", instructions)
            })
        }

        // ---- Work out which era this request belongs to ----
        val modern: Boolean
        if (metaVersion != null) {
            if (protocolHeader == null || protocolHeader != metaVersion) {
                return error(400, id, HEADER_MISMATCH,
                    "Header mismatch: MCP-Protocol-Version header '${protocolHeader ?: "(missing)"}' does not match _meta value '$metaVersion'")
            }
            if (metaVersion != MODERN) return unsupported(id, metaVersion)
            if (meta[META_CAPS] !is JsonObject) {
                return error(400, id, INVALID_PARAMS, "Missing required _meta field $META_CAPS")
            }
            modern = true
        } else {
            when {
                protocolHeader == null -> Unit // pre-2025-06-18 client
                protocolHeader == MODERN && method != "server/discover" ->
                    return error(400, id, INVALID_PARAMS, "Missing required _meta field $META_VERSION")
                protocolHeader != MODERN && protocolHeader !in LEGACY -> return unsupported(id, protocolHeader)
            }
            modern = protocolHeader == MODERN
        }

        return when (method) {
            "server/discover" -> ok(id, modern = true, buildJsonObject {
                put("supportedVersions", buildJsonArray { add(JsonPrimitive(MODERN)) })
                putJsonObject("capabilities") { putJsonObject("tools") { } }
                put("instructions", instructions)
            })
            "ping" -> ok(id, modern, JsonObject(emptyMap()))
            "tools/list" -> ok(id, modern, buildJsonObject { put("tools", toolList()) })
            "tools/call" -> callTool(id, modern, params)
            else -> error(if (modern) 404 else 200, id, METHOD_NOT_FOUND, "Method not found: $method")
        }
    }

    private fun toolList(): JsonArray = buildJsonArray {
        for (t in tools) add(buildJsonObject {
            put("name", t.name)
            put("title", t.title)
            put("description", t.description)
            put("inputSchema", t.inputSchema)
            t.annotations?.let { put("annotations", it) }
        })
    }

    private suspend fun callTool(id: JsonElement, modern: Boolean, params: JsonObject): HttpReply {
        val name = (params["name"] as? JsonPrimitive)?.contentOrNull
            ?: return error(200, id, INVALID_PARAMS, "Missing tool name")
        val tool = toolsByName[name] ?: return error(200, id, INVALID_PARAMS, "Unknown tool: $name")
        val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
        val start = clock()
        val result = try {
            tool.call(args)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.error("${e::class.simpleName}: ${e.message}")
        }
        val firstText = result.content.firstOrNull { (it["type"] as? JsonPrimitive)?.contentOrNull == "text" }
            ?.let { (it["text"] as? JsonPrimitive)?.contentOrNull }.orEmpty()
        onToolCall(ToolCallRecord(name, !result.isError, clock() - start, start, firstText.take(140)))
        return ok(id, modern, buildJsonObject {
            put("content", JsonArray(result.content))
            put("isError", result.isError)
        })
    }

    private fun ok(id: JsonElement, modern: Boolean, result: JsonObject): HttpReply {
        val full = if (!modern) result else JsonObject(result + mapOf(
            "resultType" to JsonPrimitive("complete"),
            "_meta" to buildJsonObject { put(META_SERVER_INFO, serverInfo) },
        ))
        val body = buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("result", full) }
        return HttpReply(200, body.toString())
    }

    private fun unsupported(id: JsonElement, requested: String) = HttpReply(400, buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id)
        putJsonObject("error") {
            put("code", UNSUPPORTED_VERSION)
            put("message", "Unsupported protocol version")
            putJsonObject("data") {
                put("supported", buildJsonArray { add(JsonPrimitive(MODERN)); LEGACY.forEach { add(JsonPrimitive(it)) } })
                put("requested", requested)
            }
        }
    }.toString())

    private fun error(status: Int, id: JsonElement, code: Int, message: String) = HttpReply(status, buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id)
        putJsonObject("error") { put("code", code); put("message", message) }
    }.toString())
}
