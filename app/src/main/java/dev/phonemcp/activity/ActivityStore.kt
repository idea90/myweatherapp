package dev.phonemcp.activity

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/** One tool call in the saved activity log. Arguments are never stored: they can hold typed text. */
data class ActivityEntry(val id: Long, val tool: String, val ok: Boolean, val millis: Long, val at: Long, val summary: String)

/**
 * The activity log, kept on the phone (app-private storage) across restarts: one JSON line per tool
 * call in log.jsonl, and a small JPEG of the screen after each action in thumbs/<id>.jpg.
 * Keeps the newest [maxEntries], none older than [maxAgeMs]. Pure Kotlin (java.io), unit tested.
 */
class ActivityStore(
    private val dir: File,
    private val maxEntries: Int = 500,
    private val maxAgeMs: Long = 7L * 24 * 60 * 60_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val log = File(dir, "log.jsonl")
    private val thumbs = File(dir, "thumbs")
    private var nextId = 0L
    private var lines = -1
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun add(tool: String, ok: Boolean, millis: Long, at: Long, summary: String): Long {
        dir.mkdirs()
        if (lines < 0) { val all = readAll(); lines = all.size; nextId = (all.maxOfOrNull { it.id } ?: 0L) + 1 }
        val id = nextId++
        val line = buildJsonObject {
            put("id", id); put("tool", tool); put("ok", ok); put("ms", millis); put("at", at); put("summary", summary.take(200))
        }.toString()
        // After a write cut short (power loss), start on a new line, so this entry isn't joined to the broken one.
        val needsBreak = log.length() > 0 && runCatching {
            java.io.RandomAccessFile(log, "r").use { f -> f.seek(f.length() - 1); f.read() != '\n'.code }
        }.getOrDefault(false)
        log.appendText((if (needsBreak) "\n" else "") + line + "\n")
        lines++
        if (lines > maxEntries + maxEntries / 5) trim()
        return id
    }

    @Synchronized
    fun attachThumbnail(id: Long, jpeg: ByteArray) {
        thumbs.mkdirs()
        File(thumbs, "$id.jpg").writeBytes(jpeg)
    }

    fun thumbnail(id: Long): File? = File(thumbs, "$id.jpg").takeIf { it.exists() }

    /** Newest first. */
    @Synchronized
    fun list(limit: Int = maxEntries): List<ActivityEntry> {
        val cutoff = clock() - maxAgeMs
        return readAll().filter { it.at >= cutoff }.sortedByDescending { it.id }.take(limit)
    }

    @Synchronized
    fun clear() {
        log.delete()
        thumbs.listFiles()?.forEach { it.delete() }
        lines = 0
    }

    /** Drops old entries and their thumbnails. */
    @Synchronized
    fun trim() {
        val cutoff = clock() - maxAgeMs
        val keep = readAll().filter { it.at >= cutoff }.sortedBy { it.id }.takeLast(maxEntries)
        val tmp = File(dir, "log.jsonl.tmp")
        tmp.writeText(keep.joinToString("") { e ->
            buildJsonObject {
                put("id", e.id); put("tool", e.tool); put("ok", e.ok); put("ms", e.millis); put("at", e.at); put("summary", e.summary)
            }.toString() + "\n"
        })
        if (!tmp.renameTo(log)) { log.writeText(tmp.readText()); tmp.delete() }
        lines = keep.size
        val ids = keep.map { it.id }.toSet()
        thumbs.listFiles()?.forEach { f -> if (f.nameWithoutExtension.toLongOrNull() !in ids) f.delete() }
    }

    private fun readAll(): List<ActivityEntry> {
        if (!log.exists()) return emptyList()
        return log.readLines().mapNotNull { line ->
            val o = runCatching { json.parseToJsonElement(line) as JsonObject }.getOrNull() ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            fun l(k: String) = (o[k] as? JsonPrimitive)?.longOrNull
            ActivityEntry(l("id") ?: return@mapNotNull null, s("tool") ?: "?", (o["ok"] as? JsonPrimitive)?.booleanOrNull ?: false,
                l("ms") ?: 0, l("at") ?: 0, s("summary").orEmpty())
        }
    }
}
