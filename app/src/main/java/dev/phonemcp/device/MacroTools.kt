package dev.phonemcp.device

import dev.phonemcp.display.BackgroundDisplay
import dev.phonemcp.macro.MacroJson
import dev.phonemcp.macro.MacroStep
import dev.phonemcp.mcp.Tool
import dev.phonemcp.mcp.ToolResult
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val RUN_BUDGET_MS = 35_000L

internal fun PhoneTools.macro(): Tool = tool("macro", "Record or manage macros",
    "Macros save a sequence of your actions to replay later in one call with run_macro (e.g. open an app and tap through to a screen). " +
        "action \"start\" with a name begins recording: then do the steps with tap, tap_element, long_press, swipe, type_text, press_key, open_app and wait_for_text. " +
        "\"stop\" saves it, \"cancel\" drops it. \"list\" shows saved macros, \"show\" one macro's steps, \"delete\" removes one. " +
        "Positions are saved, not elements, so a macro works while the screens look the same. Use wait_for_text while recording where the replay should wait.",
    schema(listOf("action")) {
        putJsonObject("action") {
            put("type", "string")
            put("enum", buildJsonArray { listOf("start", "stop", "cancel", "list", "show", "delete").forEach { add(JsonPrimitive(it)) } })
        }
        prop("name", "string", "Macro name (letters, digits, spaces, - _ .), for start, show and delete")
    }, readOnly = false) { args ->
    if (settings.paused) return@tool pausedResult()
    val name = args.str("name")?.trim()
    fun needName(): String = name?.takeIf { MacroJson.validName(it) }
        ?: throw IllegalArgumentException("give a name: up to 40 letters, digits, spaces, - _ or .")
    when (args.str("action")) {
        "start" -> {
            val n = needName()
            recorder.recordingName?.let { return@tool ToolResult.error("Already recording \"$it\". Stop or cancel it first.") }
            val (w, h) = device.screenSize()
            recorder.start(n, w, h)
            val replace = if (macroStore.load(n) != null) " A saved macro with this name is replaced when you stop." else ""
            ToolResult.text("Recording macro \"$n\". Do the steps now, then call macro {\"action\": \"stop\"}.$replace")
        }
        "stop" -> {
            if (recorder.recordingName == null) return@tool ToolResult.error("Not recording a macro.")
            val m = recorder.stop()!!
            if (m.steps.isEmpty()) return@tool ToolResult.error("Nothing was recorded, so \"${m.name}\" wasn't saved.")
            macroStore.save(m)
            ToolResult.text("Saved macro \"${m.name}\" with ${m.steps.size} steps:\n" + stepList(m.steps))
        }
        "cancel" -> {
            val n = recorder.recordingName ?: return@tool ToolResult.error("Not recording a macro.")
            recorder.cancel()
            ToolResult.text("Stopped recording \"$n\" without saving.")
        }
        "list" -> {
            val all = macroStore.list()
            val rec = recorder.recordingName?.let { "\nRecording now: \"$it\" (${recorder.size} steps so far)." } ?: ""
            if (all.isEmpty()) return@tool ToolResult.text("No saved macros.$rec")
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            ToolResult.text(all.joinToString("\n") { "\"${it.name}\": ${it.steps.size} steps, saved ${fmt.format(Date(it.createdAt))}" } + rec)
        }
        "show" -> {
            val m = macroStore.load(needName()) ?: return@tool ToolResult.error("No macro named \"$name\".")
            ToolResult.text("Macro \"${m.name}\" (recorded on a ${m.screenW}x${m.screenH} screen, positions in screen pixels):\n" + stepList(m.steps))
        }
        "delete" -> {
            val n = needName()
            if (!macroStore.delete(n)) return@tool ToolResult.error("No macro named \"$n\".")
            ToolResult.text("Deleted macro \"$n\".")
        }
        else -> throw IllegalArgumentException("action must be start, stop, cancel, list, show or delete")
    }
}

private fun stepList(steps: List<MacroStep>) = steps.mapIndexed { i, s -> "${i + 1}. ${s.describe()}" }.joinToString("\n")

internal fun PhoneTools.runMacro(): Tool = tool("run_macro", "Run macro",
    "Replays a saved macro step by step. Every step goes through the same checks as doing it by hand (blocked apps, approvals, pause). " +
        "It stops at the first step that fails, and after about 35 s; then call it again with from_step to go on. " +
        "Check the result with a screenshot (screenshot_after) since screens can differ from when it was recorded.",
    schema(listOf("name")) {
        prop("name", "string", "Macro name, see macro {\"action\": \"list\"}")
        prop("from_step", "integer", "Step to start at (1 is the first). Default 1.")
        screenshotAfterProp()
    }, readOnly = false) { args ->
    if (settings.paused) return@tool pausedResult()
    recorder.recordingName?.let { return@tool ToolResult.error("A macro (\"$it\") is being recorded. Stop or cancel it before running one.") }
    val name = args.str("name")?.trim() ?: throw IllegalArgumentException("missing 'name'")
    val m = macroStore.load(name) ?: return@tool ToolResult.error("No macro named \"$name\". See macro {\"action\": \"list\"}.")
    val (w, h) = device.screenSize()
    if (m.steps.any { it.display == "main" } && (w != m.screenW || h != m.screenH))
        return@tool ToolResult.error("\"${m.name}\" was recorded on a ${m.screenW}x${m.screenH} screen, and the screen is ${w}x$h now " +
            "(rotated?). Its positions wouldn't match.")
    val from = ((args.num("from_step") ?: 1.0).toInt() - 1).coerceAtLeast(0)
    if (from >= m.steps.size) return@tool ToolResult.error("\"${m.name}\" has only ${m.steps.size} steps.")
    val tools = all.associateBy { it.name }
    val started = System.currentTimeMillis()
    var lastDisplay = 0
    for (i in from until m.steps.size) {
        if (System.currentTimeMillis() - started > RUN_BUDGET_MS)
            return@tool ToolResult.text("Ran steps ${from + 1} to $i of ${m.steps.size}; that's as much as one call allows. " +
                "Call run_macro again with from_step=${i + 1} to go on.")
        val step = m.steps[i]
        val (toolName, callArgs) = callFor(step)
        val result = tools.getValue(toolName).call(callArgs)
        val text = result.content.firstOrNull()?.let { (it["text"] as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val failed = result.isError || (step is MacroStep.WaitText && text.startsWith("status: still_waiting"))
        if (failed) {
            val why = if (step is MacroStep.WaitText && !result.isError) "\"${step.text}\" didn't appear in time." else text
            return@tool ToolResult.error("Stopped at step ${i + 1} of ${m.steps.size} (${step.describe()}): $why " +
                "The steps before it ran. Sort it out, then call run_macro with from_step=${i + 1} to go on.")
        }
        lastDisplay = if (step.display == "main") 0 else if (step.display.startsWith("agent:")) dev.phonemcp.agent.AgentHub.displayOf(step.display.removePrefix("agent:")) ?: 0 else BackgroundDisplay.displayId ?: 0
        delay(step.settleMs)
    }
    actionResult("Ran macro \"${m.name}\" (steps ${from + 1} to ${m.steps.size}).", args, lastDisplay, null)
}

/** The tool and its arguments for one step; positions go back to tool coordinates of that screen. */
private fun PhoneTools.callFor(step: MacroStep): Pair<String, JsonObject> {
    val displayId = if (step.display == "main") 0 else if (step.display.startsWith("agent:")) dev.phonemcp.agent.AgentHub.displayOf(step.display.removePrefix("agent:")) ?: 0 else BackgroundDisplay.displayId ?: 0
    val k = device.coordScale(displayId).toDouble()
    fun c(v: Int) = v * k
    return when (step) {
        is MacroStep.Tap -> "tap" to buildJsonObject { put("x", c(step.x)); put("y", c(step.y)); put("display", step.display) }
        is MacroStep.LongPress -> "long_press" to buildJsonObject {
            put("x", c(step.x)); put("y", c(step.y)); put("duration_ms", step.ms); put("display", step.display)
        }
        is MacroStep.Swipe -> "swipe" to buildJsonObject {
            put("x1", c(step.x1)); put("y1", c(step.y1)); put("x2", c(step.x2)); put("y2", c(step.y2))
            put("duration_ms", step.ms); put("display", step.display)
        }
        is MacroStep.Type -> "type_text" to buildJsonObject { put("text", step.text); put("submit", step.submit); put("display", step.display) }
        is MacroStep.Key -> "press_key" to buildJsonObject { put("key", step.key); put("display", step.display) }
        is MacroStep.OpenApp -> "open_app" to buildJsonObject { put("package", step.pkg); put("display", step.display) }
        is MacroStep.WaitText -> "wait_for_text" to buildJsonObject {
            put("text", step.text); put("timeout_seconds", step.timeoutSec.coerceAtMost(30)); put("display", step.display)
        }
    }
}
