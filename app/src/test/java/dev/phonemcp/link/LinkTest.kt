package dev.phonemcp.link

import dev.phonemcp.device.ScreenClip
import dev.phonemcp.device.appInstructions
import dev.phonemcp.device.harmlessEnter
import dev.phonemcp.mcp.AppGuard
import dev.phonemcp.mcp.HttpServer
import dev.phonemcp.mcp.McpHandler
import dev.phonemcp.mcp.Secrets
import dev.phonemcp.mcp.Tool
import dev.phonemcp.mcp.ToolResult
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket

class LinkTest {
    private class Memory(var value: String? = null) : LinkStorage {
        override fun load() = value
        override fun save(state: String) { value = state }
    }

    private val hoppi = LinkedApp("app.aichatbot", "aa", "Hoppi")

    @Test fun `only the app with the same certificate is known`() {
        val memory = Memory()
        LinkBook(memory).add(hoppi)
        val book = LinkBook(memory) // read back from storage
        assertEquals(hoppi, book.find(listOf("app.aichatbot" to "aa")))
        assertNull(book.find(listOf("app.aichatbot" to "bb")))
        assertNull(book.find(listOf("other" to "aa")))
    }

    @Test fun `a pass works until the next one, a restart or a disconnect`() {
        val memory = Memory()
        val book = LinkBook(memory).apply { add(hoppi) }
        assertNull(book.issue(hoppi)) // the server is off
        book.open(5000)
        val (url, first) = book.issue(hoppi)!!
        assertEquals("http://127.0.0.1:5000/local", url)
        assertEquals(hoppi, book.appFor("Bearer $first"))
        assertFalse(first in memory.value!!)
        val second = book.issue(hoppi)!!.second
        assertNull(book.appFor("Bearer $first"))
        assertNotNull(book.appFor("Bearer $second"))
        book.close(); book.open(5001)
        assertNull(book.appFor("Bearer $second"))
        val third = book.issue(hoppi)!!.second
        book.remove(hoppi.pkg)
        assertNull(book.appFor("Bearer $third"))
        assertNull(book.issue(hoppi))
        assertNull(book.appFor(null))
        assertNull(book.appFor("Bearer "))
    }

    @Test fun `connected apps can't be controlled`() {
        val book = LinkBook(Memory())
        val guard = AppGuard.default("dev.phonemcp", book::packages)
        assertNull(guard.reasonBlocked(hoppi.pkg))
        book.add(hoppi)
        assertNotNull(guard.reasonBlocked(hoppi.pkg))
    }

    private fun request(port: Int, path: String, host: String, pass: String?): String = Socket("127.0.0.1", port).use { s ->
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"who","arguments":{}}}"""
        s.getOutputStream().write(("POST $path HTTP/1.1\r\nHost: $host\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n" +
            (pass?.let { "Authorization: Bearer $it\r\n" } ?: "") + "\r\n" + body).toByteArray())
        s.getInputStream().readBytes().decodeToString()
    }

    @Test fun `the local address needs a pass and a request from this phone`() {
        val who = object : Tool {
            override val name = "who"; override val title = ""; override val description = ""; override val inputSchema = JsonObject(emptyMap())
            override suspend fun call(args: JsonObject) = ToolResult.text("I am ${callerName()}, video ${kotlin.coroutines.coroutineContext[Caller]?.video}")
        }
        val secret = Secrets.newSecret()
        val port = ServerSocket(0).use { it.localPort }
        val book = LinkBook(Memory()).apply { add(hoppi); open(port) }
        val pass = book.issue(hoppi)!!.second
        val server = HttpServer(port, { secret }, McpHandler(listOf(who), "t", "1", ""), {}, links = book)
        server.start()
        try {
            val here = "127.0.0.1:$port"
            assertTrue("I am Hoppi, video false" in request(port, "/local", here, pass))
            assertTrue("I am Hoppi, video true" in request(port, "/local?view=video", here, pass))
            assertTrue(request(port, "/local", here, null).startsWith("HTTP/1.1 401"))
            assertTrue(request(port, "/local", here, "wrong").startsWith("HTTP/1.1 401"))
            // Through a tunnel, the address doesn't seem to exist.
            assertTrue(request(port, "/local", "phone.example.com", pass).startsWith("HTTP/1.1 404"))
            assertTrue("I am Claude" in request(port, "/mcp/$secret", here, null))
        } finally {
            server.stop()
        }
    }

    @Test fun `local host`() {
        assertTrue(LinkBook.isLocalHost("127.0.0.1:80"))
        listOf(null, "", "phone.example.com", "127.0.0.1.evil.com", "localhost.evil.com:80").forEach { assertFalse("$it", LinkBook.isLocalHost(it)) }
    }

    @Test fun `risky buttons`() {
        listOf("Send", "SEND", "Pay $5.00", "Place order", "Buy now", "Delete chat?", "send_button", "btnSend", "photo | Delete", "ສົ່ງ", "ลบ", "发送", "Löschen", "Xóa")
            .forEach { assertNotNull(it, RiskyButton.find(it)) }
        listOf("", "Settings", "Orders", "Sender", "Back", "Search", "Hey, can you send me the photos from yesterday please", "Next", "Posts")
            .forEach { assertNull(it, RiskyButton.find(it)) }
        assertEquals("Delete", RiskyButton.find("photo | Delete"))
    }

    @Test fun `enter in a search or address field is harmless`() {
        assertTrue(harmlessEnter("imeOptions=0x3\n"))
        assertTrue(harmlessEnter("imeOptions=0x2000002"))
        listOf("imeOptions=0x4", "imeOptions=0x6", "imeOptions=0x0", "", "nonsense").forEach { assertFalse(it, harmlessEnter(it)) }
    }

    @Test fun `apps get instructions that fit their tools`() {
        val text = appInstructions("root", video = true)
        listOf("Sub-agents:", "Macros:", "run_shell", "read_logcat", "Claude").forEach { assertFalse(it, it in text) }
        assertTrue("short videos" in text)
        assertFalse("short videos" in appInstructions("root", video = false))
    }

    @Test fun `video sizes are whole blocks`() {
        assertEquals(432, ScreenClip.padded(432))
        assertEquals(976, ScreenClip.padded(970))
    }
}
