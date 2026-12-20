package dev.phonemcp.macro

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * Macros: a sequence of Claude's actions, recorded once and replayed later in one call, so a routine
 * task (open an app, tap through to a screen) doesn't cost a screenshot per step. Coordinates are
 * screen pixels, so they don't depend on the screenshot scale. Pure Kotlin, unit tested.
 */
sealed class MacroStep {
    /** "main" or "background". */
    abstract val display: String

    data class Tap(val x: Int, val y: Int, override val display: String = "main") : MacroStep()
    data class LongPress(val x: Int, val y: Int, val ms: Int, override val display: String = "main") : MacroStep()
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val ms: Int, override val display: String = "main") : MacroStep()
    data class Type(val text: String, val submit: Boolean, override val display: String = "main") : MacroStep()
    data class Key(val key: String, override val display: String = "main") : MacroStep()
    data class OpenApp(val pkg: String, override val display: String = "main") : MacroStep()
    data class WaitText(val text: String, val timeoutSec: Int, override val display: String = "main") : MacroStep()

    /** How long to let the screen settle after this step when replaying. */
    val settleMs: Long get() = when (this) {
        is OpenApp -> 1500
        is WaitText -> 0
        is Type -> 400
        else -> 700
    }

    fun describe(): String = when (this) {
        is Tap -> "tap ($x, $y)"
        is LongPress -> "long press ($x, $y) for ${ms}ms"
        is Swipe -> "swipe ($x1, $y1) to ($x2, $y2) in ${ms}ms"
        is Type -> "type \"${text.take(40)}${if (text.length > 40) "…" else ""}\"" + if (submit) " and Enter" else ""
        is Key -> "press $key"
        is OpenApp -> "open $pkg"
        is WaitText -> "wait for \"$text\" (up to ${timeoutSec}s)"
    } + if (display == "main") "" else " on the background screen"
}

/** [screenW], [screenH]: the main screen's size in pixels when recorded (it changes with rotation). */
data class Macro(val name: String, val createdAt: Long, val screenW: Int, val screenH: Int, val steps: List<MacroStep>)

object MacroJson {
    private val json = Json { prettyPrint = false }

    fun encode(m: Macro): String = buildJsonObject {
        put("version", 1)
        put("name", m.name)
        put("created_at", m.createdAt)
        put("screen_w", m.screenW)
        put("screen_h", m.screenH)
        put("steps", buildJsonArray { m.steps.forEach { add(step(it)) } })
    }.toString()

    private fun step(s: MacroStep): JsonObject = buildJsonObject {
        put("display", s.display)
        when (s) {
            is MacroStep.Tap -> { put("type", "tap"); put("x", s.x); put("y", s.y) }
            is MacroStep.LongPress -> { put("type", "long_press"); put("x", s.x); put("y", s.y); put("ms", s.ms) }
            is MacroStep.Swipe -> { put("type", "swipe"); put("x1", s.x1); put("y1", s.y1); put("x2", s.x2); put("y2", s.y2); put("ms", s.ms) }
            is MacroStep.Type -> { put("type", "type"); put("text", s.text); put("submit", s.submit) }
            is MacroStep.Key -> { put("type", "key"); put("key", s.key) }
            is MacroStep.OpenApp -> { put("type", "open_app"); put("package", s.pkg) }
            is MacroStep.WaitText -> { put("type", "wait_text"); put("text", s.text); put("timeout", s.timeoutSec) }
        }
    }

    fun decode(text: String): Macro {
        val o = json.parseToJsonElement(text) as JsonObject
        fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.longOrNull?.toInt() ?: throw IllegalArgumentException("bad macro: $k")
        val steps = (o["steps"] as? JsonArray ?: JsonArray(emptyList())).map { e: JsonElement ->
            val st = e as JsonObject
            val d = st.s("display") ?: "main"
            when (st.s("type")) {
                "tap" -> MacroStep.Tap(st.i("x"), st.i("y"), d)
                "long_press" -> MacroStep.LongPress(st.i("x"), st.i("y"), st.i("ms"), d)
                "swipe" -> MacroStep.Swipe(st.i("x1"), st.i("y1"), st.i("x2"), st.i("y2"), st.i("ms"), d)
                "type" -> MacroStep.Type(st.s("text") ?: "", (st["submit"] as? JsonPrimitive)?.booleanOrNull ?: false, d)
                "key" -> MacroStep.Key(st.s("key") ?: throw IllegalArgumentException("bad macro: key"), d)
                "open_app" -> MacroStep.OpenApp(st.s("package") ?: throw IllegalArgumentException("bad macro: package"), d)
                "wait_text" -> MacroStep.WaitText(st.s("text") ?: "", st.i("timeout"), d)
                else -> throw IllegalArgumentException("bad macro: step type ${st.s("type")}")
            }
        }
        return Macro(o.s("name") ?: "macro", (o["created_at"] as? JsonPrimitive)?.longOrNull ?: 0L, o.i("screen_w"), o.i("screen_h"), steps)
    }

    private val nameRe = Regex("""^[\p{L}\p{N} _.-]{1,40}$""")
    fun validName(name: String) = nameRe.matches(name) && name.isNotBlank() && !name.startsWith(".")
}

/** Collects Claude's actions between macro start and stop. */
class MacroRecorder(private val maxSteps: Int = 200) {
    private var name: String? = null
    private var w = 0
    private var h = 0
    private val steps = ArrayList<MacroStep>()

    val recordingName: String? @Synchronized get() = name
    val size: Int @Synchronized get() = steps.size

    @Synchronized fun start(name: String, screenW: Int, screenH: Int) {
        this.name = name; w = screenW; h = screenH; steps.clear()
    }

    /** Adds a step while recording. Returns false when not recording or full. */
    @Synchronized fun add(step: MacroStep): Boolean {
        if (name == null || steps.size >= maxSteps) return false
        steps += step
        return true
    }

    @Synchronized fun stop(now: Long = System.currentTimeMillis()): Macro? {
        val n = name ?: return null
        val m = Macro(n, now, w, h, steps.toList())
        name = null; steps.clear()
        return m
    }

    @Synchronized fun cancel() { name = null; steps.clear() }
}

/** Macros saved as one JSON file each. */
class MacroStore(private val dir: File) {
    private fun file(name: String) = File(dir, name.replace(' ', '_') + ".json")

    fun save(m: Macro) {
        require(MacroJson.validName(m.name)) { "invalid macro name" }
        dir.mkdirs()
        // "a b" and "a_b" share a file name: never let one silently replace the other.
        val other = file(m.name).takeIf { it.exists() }?.let { runCatching { MacroJson.decode(it.readText()).name }.getOrNull() }
        require(other == null || other == m.name) { "a macro named \"$other\" already uses that name; pick another" }
        val tmp = File(dir, ".tmp-${System.nanoTime()}")
        tmp.writeText(MacroJson.encode(m))
        if (!tmp.renameTo(file(m.name))) { file(m.name).writeText(tmp.readText()); tmp.delete() }
    }

    fun load(name: String): Macro? = file(name).takeIf { MacroJson.validName(name) && it.exists() }?.let {
        runCatching { MacroJson.decode(it.readText()) }.getOrNull()?.takeIf { m -> m.name == name }
    }

    fun list(): List<Macro> = (dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: emptyArray())
        .mapNotNull { runCatching { MacroJson.decode(it.readText()) }.getOrNull() }
        .sortedByDescending { it.createdAt }

    fun delete(name: String): Boolean = MacroJson.validName(name) && file(name).delete()
}
