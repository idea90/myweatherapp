package dev.phonemcp.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpHandlerTest {
    private val calls = mutableListOf<ToolCallRecord>()

    private val echo = object : Tool {
        override val name = "echo"
        override val title = "Echo"
        override val description = "Echoes text"
        override val inputSchema = buildJsonObject { put("type", "object") }
        override suspend fun call(args: JsonObject) = ToolResult.text("echo:" + args["text"]!!.jsonPrimitive.content)
    }
    private val boom = object : Tool {
        override val name = "boom"
        override val title = "Boom"
        override val description = "Throws"
        override val inputSchema = buildJsonObject { put("type", "object") }
        override suspend fun call(args: JsonObject): ToolResult = throw IllegalStateException("kaboom")
    }

    private val handler = McpHandler(listOf(echo, boom), "test", "1.0", "do things", onToolCall = { calls += it }, clock = { 1000L })

    private fun post(body: String, header: String?) = runBlocking { handler.handlePost(body, header) }
    private fun parse(r: HttpReply) = Json.parseToJsonElement(r.body!!).jsonObject

    private val modernMeta = """"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28","io.modelcontextprotocol/clientCapabilities":{}}"""

    // ---- legacy era ----

    @Test fun legacyInitializeNegotiatesRequestedVersion() {
        val r = post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"c","version":"1"}}}""", null)
        assertEquals(200, r.status)
        val result = parse(r)["result"]!!.jsonObject
        assertEquals("2025-06-18", result["protocolVersion"]!!.jsonPrimitive.content)
        assertTrue(result["capabilities"]!!.jsonObject.containsKey("tools"))
        assertFalse(result.containsKey("resultType"))
    }

    @Test fun legacyInitializeWithUnknownVersionOffersLatestLegacy() {
        val r = post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}""", null)
        assertEquals("2025-11-25", parse(r)["result"]!!.jsonObject["protocolVersion"]!!.jsonPrimitive.content)
    }

    @Test fun notificationGets202WithNoBody() {
        val r = post("""{"jsonrpc":"2.0","method":"notifications/initialized"}""", "2025-11-25")
        assertEquals(202, r.status)
        assertNull(r.body)
    }

    @Test fun legacyToolsListAndCall() {
        val list = parse(post("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""", "2025-11-25"))
        val tools = list["result"]!!.jsonObject["tools"]!!.jsonArray
        assertEquals(listOf("echo", "boom"), tools.map { it.jsonObject["name"]!!.jsonPrimitive.content })

        val call = parse(post("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"echo","arguments":{"text":"ສະບາຍດີ"}}}""", "2025-11-25"))
        val result = call["result"]!!.jsonObject
        assertEquals("echo:ສະບາຍດີ", result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("false", result["isError"]!!.jsonPrimitive.content)
        assertEquals(1, calls.size)
        assertTrue(calls[0].ok)
    }

    @Test fun legacyUnknownHeaderVersionRejected() {
        val r = post("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""", "1999-01-01")
        assertEquals(400, r.status)
        assertEquals(McpHandler.UNSUPPORTED_VERSION, parse(r)["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    // ---- modern era ----

    @Test fun modernDiscover() {
        val r = post("""{"jsonrpc":"2.0","id":"d","method":"server/discover","params":{$modernMeta}}""", "2026-07-28")
        assertEquals(200, r.status)
        val result = parse(r)["result"]!!.jsonObject
        assertEquals("complete", result["resultType"]!!.jsonPrimitive.content)
        assertEquals("2026-07-28", result["supportedVersions"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("test", result["_meta"]!!.jsonObject[McpHandler.META_SERVER_INFO]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test fun modernToolCallHasResultType() {
        val r = post("""{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"echo","arguments":{"text":"hi"},$modernMeta}}""", "2026-07-28")
        assertEquals(200, r.status)
        assertEquals("complete", parse(r)["result"]!!.jsonObject["resultType"]!!.jsonPrimitive.content)
    }

    @Test fun modernHeaderMismatchRejected() {
        val r = post("""{"jsonrpc":"2.0","id":5,"method":"tools/list","params":{$modernMeta}}""", "2025-11-25")
        assertEquals(400, r.status)
        assertEquals(McpHandler.HEADER_MISMATCH, parse(r)["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun modernMissingHeaderRejected() {
        val r = post("""{"jsonrpc":"2.0","id":5,"method":"tools/list","params":{$modernMeta}}""", null)
        assertEquals(400, r.status)
    }

    @Test fun modernMissingCapabilitiesRejected() {
        val r = post("""{"jsonrpc":"2.0","id":5,"method":"tools/list","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}""", "2026-07-28")
        assertEquals(400, r.status)
        assertEquals(McpHandler.INVALID_PARAMS, parse(r)["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun modernUnknownVersionListsSupported() {
        val meta = """"_meta":{"io.modelcontextprotocol/protocolVersion":"2030-01-01","io.modelcontextprotocol/clientCapabilities":{}}"""
        val r = post("""{"jsonrpc":"2.0","id":5,"method":"tools/list","params":{$meta}}""", "2030-01-01")
        assertEquals(400, r.status)
        val err = parse(r)["error"]!!.jsonObject
        assertEquals(McpHandler.UNSUPPORTED_VERSION, err["code"]!!.jsonPrimitive.int)
        assertEquals("2030-01-01", err["data"]!!.jsonObject["requested"]!!.jsonPrimitive.content)
    }

    @Test fun modernUnknownMethodIs404() {
        val r = post("""{"jsonrpc":"2.0","id":5,"method":"nope/nope","params":{$modernMeta}}""", "2026-07-28")
        assertEquals(404, r.status)
        assertEquals(McpHandler.METHOD_NOT_FOUND, parse(r)["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    // ---- errors ----

    @Test fun toolExceptionBecomesIsErrorResult() {
        val r = parse(post("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"boom"}}""", null))
        val result = r["result"]!!.jsonObject
        assertEquals("true", result["isError"]!!.jsonPrimitive.content)
        assertTrue(result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.contains("kaboom"))
        assertFalse(calls.last().ok)
    }

    @Test fun unknownToolIsProtocolError() {
        val r = parse(post("""{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"missing"}}""", null))
        assertEquals(McpHandler.INVALID_PARAMS, r["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun badJsonIsParseError() {
        val r = post("{not json", null)
        assertEquals(400, r.status)
        assertEquals(McpHandler.PARSE_ERROR, parse(r)["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test fun batchArrayRejected() {
        assertEquals(400, post("""[{"jsonrpc":"2.0","id":1,"method":"ping"}]""", null).status)
    }
}
