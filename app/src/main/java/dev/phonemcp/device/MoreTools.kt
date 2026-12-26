package dev.phonemcp.device

import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import androidx.core.content.FileProvider
import dev.phonemcp.clip.Clipboard
import dev.phonemcp.link.Caller
import dev.phonemcp.link.callerName
import dev.phonemcp.mcp.Content
import dev.phonemcp.mcp.Tool
import dev.phonemcp.mcp.ToolResult
import dev.phonemcp.notify.ActionResult
import dev.phonemcp.notify.Notifications
import dev.phonemcp.policy.Access
import dev.phonemcp.policy.AppMode
import dev.phonemcp.policy.Approvals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Tools added in 0.7.0: notification buttons and replies, clipboard, files, shell, logcat and settings.
 * Each keeps the app's safety model: pause, the lock screen, the block list and app access, approval
 * prompts, and an Off / Ask / Allow switch in the app for the risky ones.
 */

// ---------- shared checks ----------

/** Off: refuse. Ask: prompt on the phone ([sessionKey] lets the user allow it until the server stops). Allow: go ahead. */
internal suspend fun PhoneTools.access(level: Access, what: String, title: String, detail: String, sessionKey: String?): ToolResult? =
    when (level) {
        Access.OFF -> ToolResult.error("The user has turned off $what in Phone MCP (What Claude may do). " +
            "Tell them, and they can turn it on there if they want; don't try another way.")
        Access.ALLOW -> null
        Access.ASK -> approval(title, detail, sessionKey)
    }

/** Paused, locked, or an approval prompt on screen: the checks for tools that don't act on a particular app. */
internal fun PhoneTools.basicGate(needsUnlocked: Boolean = true, needsPromptFree: Boolean = true): ToolResult? {
    if (settings.paused) return pausedResult()
    if (needsUnlocked && device.isLocked()) return ToolResult.error("The phone is locked. Ask the user to unlock it.")
    if (needsPromptFree && Approvals.pending.value != null) return ToolResult.error("An approval prompt is showing on the phone. Wait for the user to answer it.")
    return null
}

internal fun PhoneTools.redact(s: String) = TextOut.redact(s, settings.redactions)

// ---------- Notification buttons and replies ----------

internal fun PhoneTools.notificationAction(): Tool = tool("notification_action", "Press a notification button",
    "Presses one of a notification's buttons, by its key and button number from list_notifications (e.g. \"Mark as read\", \"Archive\"). " +
        "For a button that takes a reply (Reply on a message), pass reply: it is sent as the user's message, like typing it in the notification. " +
        "The user may have asked to approve this on the phone.",
    schema(listOf("key", "button")) {
        prop("key", "string", "Key from list_notifications")
        prop("button", "integer", "Button number from list_notifications (0 is the first)")
        prop("reply", "string", "Text to send, for a button that takes a reply")
    }, readOnly = false, destructive = true) { args ->
    basicGate()?.let { return@tool it }
    if (!settings.notificationsAllowed) return@tool ToolResult.error("The user turned off notification access in Phone MCP.")
    if (!Notifications.connected && !Notifications.ensureAccess(context)) return@tool ToolResult.error("Phone MCP couldn't get notification access.")
    val key = args.str("key") ?: throw IllegalArgumentException("missing 'key'")
    val index = args.num("button")?.toInt() ?: throw IllegalArgumentException("missing 'button'")
    val reply = args.str("reply")?.takeIf { it.isNotEmpty() }
    val n = Notifications.list().firstOrNull { it.key == key }
        ?: return@tool ToolResult.error("No notification with that key now. Call list_notifications again.")
    appAccess(n.pkg, 0)?.let { return@tool it }
    val action = n.actions.getOrNull(index)
        ?: return@tool ToolResult.error("That notification has no button $index. It has: " +
            n.actions.mapIndexed { i, a -> "$i \"${a.title}\"" }.joinToString(", ").ifEmpty { "no buttons" } + ".")
    if (policy.askBeforeNotificationActions || currentCoroutineContext()[Caller] != null) {
        val title = if (reply != null) "Let ${callerName()} send this reply?" else "Let ${callerName()} press \"${action.title}\"?"
        val detail = buildString {
            append("${n.appLabel}: ${n.title}".take(150))
            if (reply != null) append("\n\nReply:\n${reply.take(300)}${if (reply.length > 300) "…" else ""}")
        }
        approval(title, detail, null)?.let { return@tool it }
    }
    mainUsed(acting = true)
    when (Notifications.act(key, index, reply)) {
        ActionResult.DONE -> ToolResult.text(if (reply != null) "Sent the reply through the ${n.appLabel} notification's \"${action.title}\" button."
            else "Pressed \"${action.title}\" on the ${n.appLabel} notification.")
        ActionResult.NO_NOTIFICATION -> ToolResult.error("The notification is gone. Call list_notifications again.")
        ActionResult.NO_ACTION -> ToolResult.error("That button is no longer there. Call list_notifications again.")
        ActionResult.NO_REPLY_FIELD -> ToolResult.error("\"${action.title}\" doesn't take a reply. Call it again without reply.")
        ActionResult.NEEDS_TEXT -> ToolResult.error("\"${action.title}\" takes a reply: pass the text as reply.")
        ActionResult.FAILED -> ToolResult.error("The app didn't accept the button press (its notification may have changed).")
    }
}

// ---------- Clipboard ----------

internal fun PhoneTools.getClipboard(): Tool = tool("get_clipboard", "Read clipboard",
    "Returns the text the user last copied. Phone MCP opens an invisible window for a moment to read it (Android only lets the app in front read the clipboard). " +
        "Text an app marked as sensitive (like a copied password) is never returned. The user may have to approve this on the phone.",
    schema {}, readOnly = true) { _ ->
    basicGate()?.let { return@tool it }
    access(policy.clipboardRead, "reading the clipboard", "Let ${callerName()} read your clipboard?",
        "${callerName()} wants to read what you last copied.", "clipboard")?.let { return@tool it }
    val c = Clipboard.read(context) ?: return@tool ToolResult.error("Couldn't read the clipboard (Phone MCP's window didn't get focus). Try again.")
    when {
        c.sensitive -> ToolResult.error("The clipboard holds something the app marked as sensitive (like a password), so Phone MCP doesn't read it.")
        c.text == null -> ToolResult.text(if (c.hasNonText) "The clipboard holds something that isn't text (an image or a file)." else "The clipboard is empty.")
        else -> ToolResult.text("Clipboard:\n" + TextOut.cap(redact(c.text), 10_000))
    }
}

internal fun PhoneTools.setClipboard(): Tool = tool("set_clipboard", "Set clipboard",
    "Puts text on the clipboard, so the user (or a paste) can use it. Replaces what the user copied before.",
    schema(listOf("text")) { prop("text", "string", "Text to copy") }, readOnly = false) { args ->
    if (settings.paused) return@tool pausedResult()
    val text = args.str("text") ?: throw IllegalArgumentException("missing 'text'")
    Clipboard.write(context, text)
    ToolResult.text("Copied ${text.length} characters to the clipboard.")
}

// ---------- Files ----------

private suspend fun PhoneTools.filesGate(): ToolResult? {
    basicGate(needsPromptFree = false)?.let { return it }
    return access(policy.files, "file access", "Let ${callerName()} use your files?",
        "${callerName()} wants to list, read or share files in your phone's storage (not apps' private data).", "files")
}

/** Resolves [input] to a real path inside shared storage, or explains why not. */
private suspend fun resolvePath(input: String): Pair<String?, String?> {
    val abs = FilePaths.absolute(input)
    val r = Shell.exec("realpath ${Shell.quote(abs)}")
    val real = r.output.trim().lines().lastOrNull()?.trim().orEmpty()
    if (!r.ok || !real.startsWith("/")) return null to "There's no file or folder at ${FilePaths.displayPath(abs)}."
    FilePaths.refusal(real)?.let { return null to it }
    return real to null
}

/** (type, size) of a path, from stat. */
private suspend fun statOf(path: String): Pair<String, Long>? {
    val r = Shell.exec("stat -c '%F|%s' ${Shell.quote(path)}")
    if (!r.ok) return null
    val line = r.output.trim().lines().lastOrNull() ?: return null
    return line.substringBefore('|') to (line.substringAfter('|').trim().toLongOrNull() ?: 0L)
}

internal fun PhoneTools.listFiles(): Tool = tool("list_files", "List files",
    "Lists a folder in the phone's shared storage (/sdcard: Download, DCIM, Pictures, Documents...). Paths may be relative to /sdcard. " +
        "Other apps' private folders (Android/data, Android/obb) and system folders can't be opened.",
    schema { prop("path", "string", "Folder, e.g. \"Download\" or \"/sdcard/DCIM/Camera\". Default /sdcard.") }, readOnly = true) { args ->
    filesGate()?.let { return@tool it }
    val (path, why) = resolvePath(args.str("path") ?: "/sdcard")
    if (path == null) return@tool ToolResult.error(why!!)
    val type = statOf(path)?.first
    if (type?.contains("directory") != true) return@tool ToolResult.error("${FilePaths.displayPath(path)} is a file, not a folder. Use read_file.")
    val q = Shell.quote(path)
    val r = Shell.exec("cd $q && for f in * .*; do [ \"\$f\" = . ] || [ \"\$f\" = .. ] || [ ! -e \"\$f\" ] || stat -c '%F|%s|%Y|%n' -- \"\$f\"; done", timeoutMs = 20_000)
    val entries = FileListing.parse(r.output)
    if (entries.isEmpty()) return@tool ToolResult.text("${FilePaths.displayPath(path)} is empty" + if (!r.ok) " or can't be read." else ".")
    ToolResult.text("${FilePaths.displayPath(path)} (${entries.size} items, folders first, newest first):\n" + FileListing.format(entries))
}

internal fun PhoneTools.readFile(): Tool = tool("read_file", "Read file",
    "Reads a file from shared storage. Text comes back as text (64 KB at a time; use offset for more). Pictures (jpg, png, webp, gif, heic) come back as an image. " +
        "Other binary files are described, not returned: use share_file to send them somewhere.",
    schema(listOf("path")) {
        prop("path", "string", "File path, e.g. \"Download/notes.txt\"")
        prop("offset", "integer", "Text files: byte to start at. Default 0.")
        prop("max_bytes", "integer", "Text files: how much to read, default 65536, max 262144.")
    }, readOnly = true) { args ->
    filesGate()?.let { return@tool it }
    val (path, why) = resolvePath(args.str("path") ?: throw IllegalArgumentException("missing 'path'"))
    if (path == null) return@tool ToolResult.error(why!!)
    val (type, size) = statOf(path) ?: return@tool ToolResult.error("Can't read ${FilePaths.displayPath(path)}.")
    if (!type.contains("regular")) return@tool ToolResult.error("${FilePaths.displayPath(path)} isn't a regular file ($type). Use list_files for folders.")
    val shown = FilePaths.displayPath(path)
    if (FilePaths.isImage(path)) {
        if (size > 30L * 1024 * 1024) return@tool ToolResult.error("$shown is ${FileListing.humanSize(size)}, too big to show.")
        val bytes = Shell.readBytes("cat ${Shell.quote(path)}", timeoutMs = 30_000)
        val jpeg = withContext(Dispatchers.Default) { shrinkImage(bytes, 1280) }
            ?: return@tool ToolResult.error("$shown couldn't be decoded as a picture.")
        return@tool ToolResult(listOf(Content.text("$shown (${FileListing.humanSize(size)}), shown at most 1280 px on its long side."),
            Content.image(jpeg, "image/jpeg")))
    }
    val offset = (args.num("offset") ?: 0.0).toLong().coerceAtLeast(0)
    val maxBytes = (args.num("max_bytes") ?: 65_536.0).toInt().coerceIn(1, 262_144)
    if (offset >= size && size > 0) return@tool ToolResult.error("offset $offset is past the end of $shown (${size} bytes).")
    val bytes = Shell.readBytes("tail -c +${offset + 1} ${Shell.quote(path)} | head -c $maxBytes", timeoutMs = 30_000, maxBytes = maxBytes)
    if (TextOut.looksBinary(bytes)) return@tool ToolResult.text("$shown is a binary file (${FileListing.humanSize(size)}, ${FilePaths.mimeType(path)}). " +
        "It can't be shown as text; share_file can send it to an app.")
    val end = offset + bytes.size
    val more = if (end < size) " More follows: call again with offset=$end." else ""
    ToolResult.text("$shown, bytes $offset to $end of $size.$more\n\n" + redact(bytes.toString(Charsets.UTF_8)))
}

/** A JPEG (base64) of the picture, at most [maxSide] px on its long side. */
private fun shrinkImage(bytes: ByteArray, maxSide: Int): String? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val k = maxSide.toFloat() / max(bmp.width, bmp.height)
    val scaled = if (k < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * k).roundToInt().coerceAtLeast(1), (bmp.height * k).roundToInt().coerceAtLeast(1), true) else bmp
    val out = ByteArrayOutputStream()
    scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
    if (scaled !== bmp) scaled.recycle()
    bmp.recycle()
    return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}

internal fun PhoneTools.shareFile(): Tool = tool("share_file", "Share file",
    "Opens Android's share sheet on the phone with a file from shared storage, so it can be sent to an app (a chat, email, Drive...). " +
        "The sheet shows on the main screen; then pick the app as the user asked, or let the user pick. Up to 50 MB.",
    schema(listOf("path")) {
        prop("path", "string", "File path, e.g. \"DCIM/Camera/PXL_1234.jpg\"")
        prop("text", "string", "Optional message to go with the file")
    }, readOnly = false) { args ->
    filesGate()?.let { return@tool it }
    basicGate()?.let { return@tool it }
    val (path, why) = resolvePath(args.str("path") ?: throw IllegalArgumentException("missing 'path'"))
    if (path == null) return@tool ToolResult.error(why!!)
    val (type, size) = statOf(path) ?: return@tool ToolResult.error("Can't read ${FilePaths.displayPath(path)}.")
    if (!type.contains("regular")) return@tool ToolResult.error("Only files can be shared, not folders.")
    if (size > 50L * 1024 * 1024) return@tool ToolResult.error("${FilePaths.displayPath(path)} is ${FileListing.humanSize(size)}; the limit is 50 MB.")
    val dir = File(context.cacheDir, "share").apply { mkdirs() }
    dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 60 * 60_000L) it.delete() }
    val name = path.substringAfterLast('/').replace(Regex("""[^\w.\- ]"""), "_").ifEmpty { "file" }
    val copy = File(dir, name)
    val bytes = Shell.readBytes("cat ${Shell.quote(path)}", timeoutMs = 60_000, maxBytes = 51 * 1024 * 1024)
    if (bytes.size.toLong() != size) return@tool ToolResult.error("Couldn't read all of ${FilePaths.displayPath(path)}.")
    withContext(Dispatchers.IO) { copy.writeBytes(bytes) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
    val send = Intent(Intent.ACTION_SEND).apply {
        this.type = FilePaths.mimeType(path)
        putExtra(Intent.EXTRA_STREAM, uri)
        args.str("text")?.let { putExtra(Intent.EXTRA_TEXT, it) }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    mainUsed(acting = true)
    withContext(Dispatchers.Main) {
        context.startActivity(Intent.createChooser(send, "Share ${copy.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    delay(600)
    actionResult("The share sheet for ${copy.name} is open on the main screen. Pick the app with get_ui_tree and tap_element, or let the user choose.", args, 0, null)
}

// ---------- Shell and logcat ----------

internal fun PhoneTools.runShell(): Tool = tool("run_shell", "Run shell command",
    "Runs a shell command on the phone and returns its output (stdout and stderr, up to 16 KB) and exit code. " +
        "It runs as root or as the shell user, depending on how Phone MCP was started (see get_device_state). " +
        "Off unless the user turned it on; by default every command is shown to the user to approve first. Prefer the dedicated tools when one fits.",
    schema(listOf("command")) {
        prop("command", "string", "The command, run with sh, e.g. \"dumpsys battery\"")
        prop("timeout_seconds", "number", "Default 20, max 40.")
    }, readOnly = false, destructive = true) { args ->
    basicGate()?.let { return@tool it }
    val command = args.str("command")?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("missing 'command'")
    access(policy.shell, "shell commands", "Let ${callerName()} run this command?",
        "${command.take(600)}${if (command.length > 600) "…" else ""}\n\nIt runs as ${Shell.describe().lowercase()}" +
            (if (Shell.backend == Backend.ROOT) ", so it can change anything on the phone." else "."), null)?.let { return@tool it }
    val timeout = ((args.num("timeout_seconds") ?: 20.0).coerceIn(1.0, 40.0) * 1000).toLong()
    val r = Shell.exec(command, timeoutMs = timeout)
    ToolResult(listOf(Content.text("exit code: ${r.exitCode}\n" + TextOut.cap(redact(r.output), 16_000))), isError = false)
}

internal fun PhoneTools.readLogcat(): Tool = tool("read_logcat", "Read system log",
    "Reads recent lines of the system log (logcat), newest last. Filter by app package, level or text. Logs from blocked apps can't be read on their own.",
    schema {
        prop("lines", "integer", "How many lines, default 100, max 500")
        putJsonObject("level") {
            put("type", "string")
            put("enum", buildJsonArray { listOf("verbose", "debug", "info", "warn", "error").forEach { add(JsonPrimitive(it)) } })
            put("description", "Lowest level to include, default info")
        }
        prop("package", "string", "Only lines from this app's running process")
        prop("query", "string", "Only lines containing this text (case-insensitive)")
    }, readOnly = true) { args ->
    basicGate()?.let { return@tool it }
    access(policy.logcat, "reading the system log", "Let ${callerName()} read the system log?",
        "${callerName()} wants to read the phone's recent log messages, which can include details from any app.", "logcat")?.let { return@tool it }
    val lines = (args.num("lines") ?: 100.0).toInt().coerceIn(1, 500)
    val level = when (args.str("level")?.lowercase()) { "verbose" -> "V"; "debug" -> "D"; "warn" -> "W"; "error" -> "E"; else -> "I" }
    val pkg = args.str("package")?.takeIf { it.isNotBlank() }
    val query = args.str("query")?.takeIf { it.isNotBlank() }
    var pidArg = ""
    if (pkg != null) {
        if (guard.reasonBlocked(pkg) != null) return@tool ToolResult.error("$pkg is on Phone MCP's block list, so its log lines can't be read on their own.")
        if (policy.mode(pkg) == AppMode.BLOCK) return@tool ToolResult.error("The user doesn't let Claude use ${device.appLabel(pkg)}.")
        val pid = Shell.exec("pidof ${Shell.quote(pkg)}").output.trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull()
            ?: return@tool ToolResult.error("$pkg isn't running, so it has no log lines to show.")
        pidArg = " --pid=$pid"
    }
    // With a text filter, read far back so a rare line (an error from earlier) is still found. Crashes are in their own buffer.
    // The filtering happens on the phone, so only matching lines come back.
    val base = "logcat -d -b main,system,crash -v time$pidArg '*:$level'"
    val cmd = if (query != null) "$base | grep -i -F -e ${Shell.quote(query)} | tail -n $lines" else "$base | tail -n ${lines + 5}"
    val r = Shell.exec(cmd, timeoutMs = 25_000)
    var out = r.output.lines().filter { it.isNotBlank() && !it.startsWith("--------- beginning of") }
    if (query != null) out = out.filter { it.contains(query, ignoreCase = true) }
    out = out.takeLast(lines)
    if (out.isEmpty()) return@tool ToolResult.text("No matching log lines.")
    ToolResult.text("${out.size} log line(s):\n" + TextOut.cap(redact(out.joinToString("\n")), 40_000))
}

// ---------- Settings ----------

private val volumeStreams = linkedMapOf(
    "media" to AudioManager.STREAM_MUSIC, "ring" to AudioManager.STREAM_RING, "notification" to AudioManager.STREAM_NOTIFICATION,
    "alarm" to AudioManager.STREAM_ALARM, "call" to AudioManager.STREAM_VOICE_CALL,
)

private suspend fun settingValue(ns: String, name: String): String? =
    Shell.exec("settings get $ns $name").output.trim().takeIf { it.isNotEmpty() && it != "null" }

internal fun PhoneTools.getSettings(): Tool = tool("get_settings", "Get settings",
    "Wi-Fi, Bluetooth, brightness, volume levels (with their maximum) and Do Not Disturb. Change them with change_setting.",
    schema {}, readOnly = true) { _ ->
    if (settings.paused) return@tool pausedResult()
    val audio = context.getSystemService(AudioManager::class.java)
    val nm = context.getSystemService(NotificationManager::class.java)
    val dnd = when (nm.currentInterruptionFilter) {
        NotificationManager.INTERRUPTION_FILTER_ALL -> "off"
        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "on (priority only)"
        NotificationManager.INTERRUPTION_FILTER_ALARMS -> "on (alarms only)"
        NotificationManager.INTERRUPTION_FILTER_NONE -> "on (total silence)"
        else -> "unknown"
    }
    val brightness = settingValue("system", "screen_brightness")?.toIntOrNull()
    val auto = settingValue("system", "screen_brightness_mode") == "1"
    val text = buildString {
        appendLine("wifi: ${if (settingValue("global", "wifi_on").let { it != null && it != "0" }) "on" else "off"}${if (onWifi()) " (Phone MCP's connection uses it)" else ""}")
        appendLine("bluetooth: ${if (settingValue("global", "bluetooth_on").let { it != null && it != "0" }) "on" else "off"}")
        appendLine("brightness: ${brightness?.let { "${(it * 100 / 255.0).roundToInt()}%" } ?: "unknown"}, adaptive ${if (auto) "on" else "off"}")
        for ((name, stream) in volumeStreams) appendLine("volume_$name: ${audio.getStreamVolume(stream)} of ${audio.getStreamMaxVolume(stream)}")
        append("do_not_disturb: $dnd")
    }
    ToolResult.text(text)
}

private fun PhoneTools.onWifi(): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
}

internal fun PhoneTools.changeSetting(): Tool = tool("change_setting", "Change setting",
    "Changes one setting. setting: ${SettingChange.SETTINGS.joinToString(", ")}. value: on/off; brightness as a percent 0-100; " +
        "volume as a level (see get_settings for the maximum); do_not_disturb as ${SettingChange.DND_MODES.joinToString(", ")}. " +
        "Wi-Fi can't be turned off while Phone MCP's own connection uses it. The user may have to approve on the phone.",
    schema(listOf("setting", "value")) {
        putJsonObject("setting") {
            put("type", "string"); put("enum", buildJsonArray { SettingChange.SETTINGS.forEach { add(JsonPrimitive(it)) } })
        }
        prop("value", "string", "New value")
    }, readOnly = false) { args ->
    basicGate()?.let { return@tool it }
    val change = SettingChange.parse(args.str("setting") ?: throw IllegalArgumentException("missing 'setting'"),
        args.str("value") ?: throw IllegalArgumentException("missing 'value'"))
    if (change is SettingChange.Wifi && !change.on && onWifi())
        return@tool ToolResult.error("Phone MCP's connection runs over Wi-Fi, so turning it off would cut you off. Ask the user to do it.")
    access(policy.settingsChange, "changing settings", "Let ${callerName()} change settings?",
        "First change: ${change.describe()}. Allowing for the session also covers later changes to Wi-Fi, Bluetooth, brightness, volume and Do Not Disturb.",
        "settings")?.let { return@tool it }
    val ok: Boolean = when (change) {
        is SettingChange.Wifi -> Shell.exec("cmd wifi set-wifi-enabled ${if (change.on) "enabled" else "disabled"}").ok
        is SettingChange.Bluetooth -> {
            val verb = if (change.on) "enable" else "disable"
            Shell.exec("cmd bluetooth_manager $verb").ok || Shell.exec("svc bluetooth $verb").ok
        }
        is SettingChange.Brightness -> Shell.exec("settings put system screen_brightness_mode 0 && " +
            "settings put system screen_brightness ${(change.percent * 255 / 100.0).roundToInt().coerceIn(1, 255)}").ok
        is SettingChange.AutoBrightness -> Shell.exec("settings put system screen_brightness_mode ${if (change.on) 1 else 0}").ok
        is SettingChange.Volume -> {
            val stream = volumeStreams[change.stream] ?: throw IllegalArgumentException("unknown volume ${change.stream}")
            val audio = context.getSystemService(AudioManager::class.java)
            val maxLevel = audio.getStreamMaxVolume(stream)
            if (change.level > maxLevel) throw IllegalArgumentException("${change.stream} volume goes up to $maxLevel")
            runCatching { audio.setStreamVolume(stream, change.level, AudioManager.FLAG_SHOW_UI); true }.getOrDefault(false) ||
                Shell.exec("cmd media_session volume --stream $stream --set ${change.level}").ok
        }
        is SettingChange.DoNotDisturb -> Shell.exec("cmd notification set_dnd ${if (change.mode == "total_silence") "none" else change.mode}").ok
    }
    if (!ok) return@tool ToolResult.error("The phone didn't accept the change (${change.describe()}).")
    ToolResult.text("Done: ${change.describe()}.")
}
