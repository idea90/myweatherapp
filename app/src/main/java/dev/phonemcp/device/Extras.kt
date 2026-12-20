package dev.phonemcp.device

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure helpers for the files, shell, logcat and settings tools. No Android code, so they are unit tested.
 */

/** Which files Claude may see: shared storage only, never app data or other apps' private folders. */
object FilePaths {
    const val PRIMARY = "/storage/emulated/0"
    private val sdCard = Regex("""^/storage/[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}(/.*)?$""")

    /** What Claude typed, made absolute: a relative path or `/sdcard/...` means shared storage. */
    fun absolute(input: String): String {
        val p = input.trim().ifEmpty { "/" }
        return when {
            p == "~" || p == "/sdcard" || p == "/sdcard/" -> PRIMARY
            p.startsWith("/sdcard/") -> PRIMARY + p.removePrefix("/sdcard")
            p.startsWith("/") -> p
            else -> "$PRIMARY/$p"
        }.trimEnd('/').ifEmpty { "/" }
    }

    /** Null when [canonical] (symlinks and ".." already resolved) may be used, else why not. */
    fun refusal(canonical: String): String? {
        val root = when {
            canonical == PRIMARY || canonical.startsWith("$PRIMARY/") -> PRIMARY
            sdCard.matches(canonical) -> canonical.split('/').take(3).joinToString("/")
            else -> return "Only files in the phone's shared storage (/sdcard) and SD cards can be used, not $canonical."
        }
        val rest = canonical.removePrefix(root).trimStart('/')
        val first = rest.split('/')
        if (first.size >= 2 && first[0].equals("Android", ignoreCase = true) && first[1].lowercase() in setOf("data", "obb", "media"))
            // Shared storage ignores letter case, so android/DATA is Android/data too.
            return "Android/${first[1].lowercase()} holds other apps' private files, so Phone MCP doesn't open it."
        return null
    }

    fun displayPath(canonical: String): String =
        if (canonical == PRIMARY) "/sdcard" else if (canonical.startsWith("$PRIMARY/")) "/sdcard" + canonical.removePrefix(PRIMARY) else canonical

    private val imageExt = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    fun isImage(path: String) = path.substringAfterLast('.', "").lowercase() in imageExt

    fun mimeType(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"
        "heic", "heif" -> "image/heif"; "pdf" -> "application/pdf"; "txt", "log", "md", "csv" -> "text/plain"
        "mp4" -> "video/mp4"; "mp3" -> "audio/mpeg"; "zip" -> "application/zip"; "apk" -> "application/vnd.android.package-archive"
        else -> "*/*"
    }
}

/** One line of `stat -c '%F|%s|%Y|%n'`. */
data class FileEntry(val name: String, val isDir: Boolean, val size: Long, val modifiedSec: Long)

object FileListing {
    fun parse(output: String): List<FileEntry> = output.lines().mapNotNull { line ->
        val parts = line.split('|', limit = 4)
        if (parts.size < 4) return@mapNotNull null
        val size = parts[1].toLongOrNull() ?: return@mapNotNull null
        val mod = parts[2].toLongOrNull() ?: return@mapNotNull null
        FileEntry(parts[3], parts[0].contains("directory"), size, mod)
    }

    fun humanSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }

    /** Folders first, then files, newest first within each. */
    fun format(entries: List<FileEntry>, limit: Int = 500): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val sorted = entries.sortedWith(compareBy<FileEntry> { !it.isDir }.thenByDescending { it.modifiedSec })
        val lines = sorted.take(limit).map { e ->
            val time = fmt.format(Date(e.modifiedSec * 1000))
            if (e.isDir) "${e.name}/  $time" else "${e.name}  ${humanSize(e.size)}  $time"
        }
        val more = if (sorted.size > limit) "\n… and ${sorted.size - limit} more" else ""
        return lines.joinToString("\n") + more
    }
}

object TextOut {
    /** True when the bytes look like a binary file rather than text. */
    fun looksBinary(b: ByteArray): Boolean {
        if (b.isEmpty()) return false
        val n = minOf(b.size, 4096)
        var nul = 0; var control = 0
        for (i in 0 until n) {
            val c = b[i].toInt() and 0xff
            if (c == 0) nul++
            else if (c < 0x09 || (c in 0x0e..0x1f)) control++
        }
        return nul > 0 || control > n / 10
    }

    /** Cuts [s] to [max] characters, saying how much was left out. */
    fun cap(s: String, max: Int): String =
        if (s.length <= max) s else s.take(max) + "\n[… ${s.length - max} more characters cut]"

    /** Removes [secrets] (the connector secret, a tunnel token) from text before it leaves the phone or is shown. */
    fun redact(s: String, secrets: List<String>): String {
        var out = s
        for (secret in secrets) if (secret.length >= 8) out = out.replace(secret, "[secret]")
        return out
    }
}

/** A change to a phone setting, checked before anything runs. */
sealed class SettingChange {
    data class Wifi(val on: Boolean) : SettingChange()
    data class Bluetooth(val on: Boolean) : SettingChange()
    /** [percent] 0..100. */
    data class Brightness(val percent: Int) : SettingChange()
    data class AutoBrightness(val on: Boolean) : SettingChange()
    data class Volume(val stream: String, val level: Int) : SettingChange()
    /** [mode]: off, priority, alarms or total_silence. */
    data class DoNotDisturb(val mode: String) : SettingChange()

    fun describe(): String = when (this) {
        is Wifi -> "turn Wi-Fi ${if (on) "on" else "off"}"
        is Bluetooth -> "turn Bluetooth ${if (on) "on" else "off"}"
        is Brightness -> "set brightness to $percent%"
        is AutoBrightness -> "turn adaptive brightness ${if (on) "on" else "off"}"
        is Volume -> "set $stream volume to $level"
        is DoNotDisturb -> if (mode == "off") "turn Do Not Disturb off" else "turn Do Not Disturb on ($mode)"
    }

    companion object {
        val SETTINGS = listOf("wifi", "bluetooth", "brightness", "auto_brightness", "volume_media", "volume_ring",
            "volume_alarm", "volume_notification", "volume_call", "do_not_disturb")
        val DND_MODES = listOf("off", "priority", "alarms", "total_silence")

        private fun onOff(v: String): Boolean = when (v.trim().lowercase()) {
            "on", "true", "1", "enable", "enabled", "yes" -> true
            "off", "false", "0", "disable", "disabled", "no" -> false
            else -> throw IllegalArgumentException("value must be \"on\" or \"off\"")
        }

        /** Parses the tool's arguments; throws IllegalArgumentException with a message for Claude. */
        fun parse(setting: String, value: String): SettingChange = when (setting.trim().lowercase()) {
            "wifi" -> Wifi(onOff(value))
            "bluetooth" -> Bluetooth(onOff(value))
            "auto_brightness" -> AutoBrightness(onOff(value))
            "brightness" -> Brightness(value.trim().removeSuffix("%").toDoubleOrNull()?.toInt()?.takeIf { it in 0..100 }
                ?: throw IllegalArgumentException("brightness is a percent from 0 to 100"))
            "volume_media", "volume_ring", "volume_alarm", "volume_notification", "volume_call" ->
                Volume(setting.trim().lowercase().removePrefix("volume_"), value.trim().toDoubleOrNull()?.toInt()?.takeIf { it >= 0 }
                    ?: throw IllegalArgumentException("volume is a level from 0 to the maximum get_settings shows"))
            "do_not_disturb", "dnd" -> DoNotDisturb(value.trim().lowercase().let { v ->
                when (v) { "on" -> "priority"; "none", "silence" -> "total_silence"; else -> v }
            }.takeIf { it in DND_MODES } ?: throw IllegalArgumentException("do_not_disturb is one of ${DND_MODES.joinToString(", ")} (or on)"))
            else -> throw IllegalArgumentException("setting must be one of ${SETTINGS.joinToString(", ")}")
        }
    }
}
