package dev.phonemcp.device

import dev.phonemcp.a11y.A11y
import dev.phonemcp.link.Caller
import dev.phonemcp.link.RiskyButton
import dev.phonemcp.mcp.Content
import dev.phonemcp.mcp.Tool
import dev.phonemcp.mcp.ToolResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/*
 * What is different for apps connected on this phone (see the link package): fewer tools, a question before each
 * app and before buttons that look like send, buy or delete, and video instead of screenshots for AIs that can watch it.
 */

/** Not offered to connected apps: too powerful for a chat app's AI, or made for several Claude sessions at once. */
private val NOT_FOR_APPS = setOf("run_shell", "read_logcat", "macro", "run_macro", "agent")

internal fun PhoneTools.forApps(video: Boolean): List<Tool> = all.filter { it.name !in NOT_FOR_APPS }.map { tool ->
    object : Tool by tool {
        override val description =
            if (video && tool.name == "screenshot") "Records a short video of a screen (MP4, no sound). The last picture is the screen as it is now. " +
                "Later tool coordinates for that screen are pixels in this video. Video is the expensive part of using the phone, and it stays in the " +
                "conversation: use get_ui_tree for text and buttons, and region for one part."
            else tool.description
        override val inputSchema = withoutAgent(tool.inputSchema, video && tool.name == "screenshot")
        override suspend fun call(args: JsonObject): ToolResult {
            fun text(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            // Those screens belong to other sessions.
            if (text("agent").isNotBlank() || text("display").startsWith("agent:")) return ToolResult.error("Agent screens aren't available here. Leave out \"agent\".")
            return tool.call(args)
        }
    }
}

private fun withoutAgent(schema: JsonObject, seconds: Boolean): JsonObject {
    val props = schema["properties"] as? JsonObject ?: return schema
    val kept = JsonObject(props - "agent" + if (seconds) mapOf("seconds" to buildJsonObject {
        put("type", "number"); put("description", "How long to record, 1 to 10. Default 2. Longer costs more.")
    }) else emptyMap())
    return JsonObject(schema + ("properties" to kept))
}

/** The server's instructions, for the AI of a connected app. */
fun appInstructions(backend: String, video: Boolean): String {
    val lines = serverInstructions(backend).lines().filterNot { it.startsWith("Sub-agents:") || it.startsWith("Macros:") }
    val text = lines.joinToString("\n")
        .replace(", read_logcat, run_shell.", ".")
        .replace("a floating window (the Claude app as a bubble)", "a floating window")
        .replace("show the user that Claude is in control", "show the user that you are in control")
    return text + "\nThe user started this from a chat app on the same phone. That app is off limits: if a tool says it is in front, use open_app to go to the app you need. " +
        "The phone asks the user before you use each app, and before buttons that look like send, buy or delete. Before any step that sends, pays, buys, posts or deletes, " +
        "be sure the user asked for exactly that." +
        if (video) "\nYou get short videos instead of screenshots: screenshot, screenshot_after and include_screenshot all return one. Its last picture is the screen as it is now." else ""
}

/** For a connected app: asks the user before a press on something labelled send, buy, delete and the like. [label] is what the UI tree called it. */
internal suspend fun PhoneTools.riskCheck(display: Int, pkg: String?, x: Int, y: Int, label: String? = null): ToolResult? {
    val caller = currentCoroutineContext()[Caller] ?: return null
    // The screen may have changed since the AI read it, so what is there now counts too.
    suspend fun now() = if (!A11y.connected) null else device.floating(display).pkgs.let { skip ->
        A11y.bounded(1_500) { runCatching { A11y.labelAt(display, skip, x, y) }.getOrNull() }
    }
    val before = now()
    val risky = listOfNotNull(before, label).firstNotNullOfOrNull(RiskyButton::find) ?: return null
    val where = pkg?.let { device.appLabel(it) } ?: "the ${screenName(display)}"
    approval("Let ${caller.name} press \"$risky\"?", "In $where. This looks like a button that sends, pays or deletes.", null)?.let { return it }
    return backInFront(display, pkg) ?: if (now() != before) ToolResult.error("The screen changed while the user was asked, so nothing was pressed. Look again.") else null
}

/** For a connected app: whether Enter needs the user's OK. It does unless the field only searches, opens an address or moves on. */
internal suspend fun PhoneTools.enterIsRisky(display: Int): Boolean {
    if (currentCoroutineContext()[Caller] == null) return false
    if (display != 0) return true
    return !harmlessEnter(Shell.exec("dumpsys input_method | grep -m1 -o 'imeOptions=0x[0-9a-fA-F]*'").output)
}

/** Reads the keyboard's `imeOptions`: Go (2), Search (3), Next (5) and Previous (7) send nothing. */
internal fun harmlessEnter(dump: String): Boolean {
    val options = dump.substringAfter("0x", "").trim().toLongOrNull(16) ?: return false
    return (options and 0xff).toInt() in setOf(2, 3, 5, 7)
}

/** After a prompt was answered: waits until the app it covered is back. */
internal suspend fun PhoneTools.backInFront(display: Int, pkg: String?): ToolResult? {
    if (display != 0 || pkg == null) return null
    repeat(10) {
        delay(300)
        if (device.foregroundPackage(0) == pkg) return null
    }
    return ToolResult.error("Another app came to the front while the user was asked, so nothing was done. Look again.")
}

/** A short video of a screen. Every picture is checked and masked like a screenshot; if an app the AI may not see comes up, nothing is returned. */
internal suspend fun PhoneTools.clipContent(display: Int, before: String?, area: Area?, scale: Float, seconds: Double): ToolResult {
    val pictures = ArrayList<ScreenClip.Picture>()
    try {
        val start = System.currentTimeMillis()
        val end = start + (seconds.coerceIn(1.0, 10.0) * 1000).toLong()
        var size: Screenshot? = null
        do {
            if (settings.paused) return pausedResult()
            val began = System.currentTimeMillis()
            val (bitmap, shot) = device.picture(scale, display, area, forVideo = true)
            // The rotated screen has another size, and one video can't hold both: keep the newer pictures.
            if (pictures.isNotEmpty() && (pictures[0].bitmap.width != bitmap.width || pictures[0].bitmap.height != bitmap.height)) {
                pictures.forEach { it.bitmap.recycle() }
                pictures.clear()
            }
            pictures += ScreenClip.Picture(bitmap, began)
            size = shot
            recheck(display, before)?.let { return it }
            delay((began + FRAME_MS - System.currentTimeMillis()).coerceAtLeast(0))
        } while (System.currentTimeMillis() < end)
        val file = java.io.File.createTempFile("clip", ".mp4", context.cacheDir)
        val video = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ScreenClip.encode(pictures, file) }
        val length = (pictures.last().atMs - pictures[0].atMs) / 1000.0
        val note = shotNote(display, size!!).replaceFirst("Screenshot of", "Video of").replace("image pixel", "video pixel") +
            " It shows ${"%.1f".format(java.util.Locale.US, length)} s; the last picture is the screen now."
        return ToolResult(listOf(Content.text(note), Content.video(java.util.Base64.getEncoder().encodeToString(video))))
    } finally {
        pictures.forEach { it.bitmap.recycle() }
    }
}

/** Android gives an accessibility service at most one picture every third of a second. */
private const val FRAME_MS = 350L
