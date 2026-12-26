package dev.phonemcp.device

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Base64
import android.view.Display
import android.view.Surface
import dev.phonemcp.a11y.A11y
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** [area] is the part of the screen in the image, in screen pixels, when a region was asked for. */
class Screenshot(val jpegBase64: String, val width: Int, val height: Int, val fullWidth: Int, val fullHeight: Int, val looksBlack: Boolean, val area: Area? = null)

class UiNode(val id: Int, val label: String, val cls: String, val clickable: Boolean, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val cx get() = (left + right) / 2
    val cy get() = (top + bottom) / 2
}

/**
 * Everything that touches the phone. Display 0 is the main screen; other ids are the background
 * screen (see BackgroundDisplay). Coordinates and UI-tree ids are remembered per display.
 */
class PhoneDevice(private val context: Context) {

    /** Scale of the most recent screenshot per display; tool coordinates are in that image's pixels. */
    private val scales = java.util.concurrent.ConcurrentHashMap<Int, Float>()
    private val trees = java.util.concurrent.ConcurrentHashMap<Int, List<UiNode>>()

    fun coordScale(display: Int = 0): Float = scales[display] ?: 0.5f


    // ---------- Screen ----------

    /**
     * Screenshot at [scale]. With [crop] (screen pixels) only that part is returned, and the tool
     * coordinates of the screen stay as they were, so taps still use the last full screenshot's pixels.
     */
    suspend fun screenshot(scale: Float, quality: Int, display: Int = 0, crop: Area? = null): Screenshot {
        val (scaled, shot) = picture(scale, display, crop)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(20, 95), out)
        scaled.recycle()
        return Screenshot(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), shot.width, shot.height, shot.fullWidth, shot.fullHeight, shot.looksBlack, shot.area)
    }

    /** The masked, cropped and scaled picture, and its sizes (without JPEG). [forVideo]: captured the fast way, for several a second. */
    suspend fun picture(scale: Float, display: Int, crop: Area?, forVideo: Boolean = false): Pair<Bitmap, Screenshot> = withContext(Dispatchers.IO) {
        val full = maskFloating(if (forVideo && display == 0 && A11y.connected) A11y.screenshot(0) else capture(display), display)
        val area = crop?.let { Frames.clamp(it, full.width, full.height) ?: throw IllegalArgumentException("region is outside the screen") }
        val bmp = if (area == null) full else Bitmap.createBitmap(full, area.left, area.top, area.width, area.height)
        val s = scale.coerceIn(0.1f, 1f)
        val w = (bmp.width * s).roundToInt().coerceAtLeast(1)
        val h = (bmp.height * s).roundToInt().coerceAtLeast(1)
        val scaled = if (s == 1f) bmp else Bitmap.createScaledBitmap(bmp, w, h, true)
        val black = isMostlyBlack(scaled)
        if (area == null) scales[display] = s
        val result = Screenshot("", w, h, full.width, full.height, black, area)
        if (bmp !== scaled) bmp.recycle()
        if (full !== bmp && full !== scaled) full.recycle()
        scaled to result
    }

    /** Small grey copy of the screen for change detection (see [Frames]). */
    suspend fun frame(display: Int = 0): Frame = frameAndThumb(display, thumbnail = false).first

    /** The change-detection frame and, with [thumbnail], a small JPEG of the screen for the activity log, from one capture. */
    suspend fun frameAndThumb(display: Int, thumbnail: Boolean): Pair<Frame, ByteArray?> = withContext(Dispatchers.IO) {
        // Masked like screenshots: the activity log's thumbnail must not show the user's floating windows.
        val bmp = maskFloating(capture(display), display)
        val jpeg = if (!thumbnail) null else {
            val tw = 200
            val th = (tw.toFloat() * bmp.height / bmp.width).roundToInt().coerceAtLeast(1)
            val t = Bitmap.createScaledBitmap(bmp, tw, th, true)
            val out = ByteArrayOutputStream()
            t.compress(Bitmap.CompressFormat.JPEG, 55, out)
            t.recycle()
            out.toByteArray()
        }
        val w = Frames.WIDTH
        val h = (w.toFloat() * bmp.height / bmp.width).roundToInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        val fw = bmp.width; val fh = bmp.height
        small.recycle(); bmp.recycle()
        for (i in px.indices) { val c = px[i]; px[i] = ((c shr 16 and 0xff) * 3 + (c shr 8 and 0xff) * 6 + (c and 0xff)) / 10 }
        Frame(px, w, h, fw, fh) to jpeg
    }

    /** Screen pixels at the edges of the main screen covered by the orange border (with some room for its glow). */
    fun borderEdgePx(): Int = (24 * context.resources.displayMetrics.density).roundToInt()

    private suspend fun capture(display: Int): Bitmap {
        // An agent's screen is drawn into Phone MCP's own image buffer.
        if (display != 0 && dev.phonemcp.agent.AgentHub.isAgentDisplay(display)) return dev.phonemcp.agent.AgentHub.capture(display)
        // screencap only sees physical displays; the background screen is captured by the accessibility service.
        if (display != 0) {
            if (!A11y.connected) throw IllegalStateException("The background screen needs Phone MCP's accessibility service, which isn't running.")
            return A11y.screenshot(display)
        }
        // Claude's cursor is drawn over the screen for a moment after each tap; keep it out of captures.
        if (dev.phonemcp.border.ControlBorder.cursorVisible) {
            dev.phonemcp.border.ControlBorder.clearCursor()
            kotlinx.coroutines.delay(80)
        }
        val png = Shell.readBytes("screencap -p")
        if (png.isEmpty()) throw IllegalStateException("screencap failed (no image)")
        return BitmapFactory.decodeByteArray(png, 0, png.size) ?: throw IllegalStateException("could not decode screenshot")
    }

    /**
     * Paints the user's floating windows (the Claude app as a bubble, picture-in-picture) a plain grey, so
     * Claude never sees them. Android can't capture the screen without one window, so this is a mask.
     */
    private suspend fun maskFloating(bmp: Bitmap, display: Int): Bitmap {
        val windows = floating(display).all
        if (windows.isEmpty()) return bmp
        val m = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true).also { bmp.recycle() }
        val c = android.graphics.Canvas(m)
        val p = android.graphics.Paint().apply { color = 0xFF9E9E9E.toInt() }
        for (w in windows) c.drawRect(android.graphics.Rect(w.bounds), p)
        return m
    }

    private fun isMostlyBlack(b: Bitmap): Boolean {
        val step = maxOf(1, b.width / 20)
        var dark = 0; var total = 0
        for (y in 0 until b.height step step) for (x in 0 until b.width step step) {
            val c = b.getPixel(x, y)
            if ((c shr 16 and 0xff) + (c shr 8 and 0xff) + (c and 0xff) < 30) dark++
            total++
        }
        return total > 0 && dark > total * 0.98
    }

    // ---------- UI tree ----------

    /** UI elements, from the accessibility service when it runs (fast, any display), else uiautomator (main display). */
    suspend fun uiTree(display: Int = 0): List<UiNode> =
        // Android reports a second screen's windows only while it is the screen touched last, and a read
        // there may touch it to take that focus. Two agents reading at once took it from each other and both
        // saw empty screens, so second-screen reads take turns.
        if (display == 0) readTree(display) else secondScreenReads.withLock { readTree(display) }

    private val secondScreenReads = kotlinx.coroutines.sync.Mutex()

    private suspend fun readTree(display: Int): List<UiNode> = withContext(Dispatchers.IO) {
        val nodes = if (A11y.connected) {
            val skip = floating(display).pkgs
            val first = runCatching { A11y.bounded(2_500) { A11y.uiTree(display, skip) } }
            var got: List<UiNode> = first.getOrElse { e -> if (display != 0) throw e; null } ?: run {
                // No answer in time: the app is stuck, or the accessibility read failed.
                if (display != 0) throw IllegalStateException("The app on the ${if (display == 0) "main screen" else "agent's screen"} isn't answering " +
                    "(it may be stuck loading). Use screenshot, or wait a little and look again.")
                dumpTree()
            }
            // A second screen's window list can lag behind (Android updates it lazily, more so with several screens).
            var tries = 0
            while (got.isEmpty() && display != 0 && tries++ < 2) {
                kotlinx.coroutines.delay(250)
                got = A11y.bounded(1_500) { A11y.uiTree(display, emptySet()) } ?: break
            }
            // Android's accessibility reports a second screen's windows only while that screen is the one
            // touched last. Give it focus with a touch that is cancelled at once (it presses nothing), then read again.
            if (got.isEmpty() && display != 0) {
                Shell.exec("input -d $display motionevent DOWN 1 600; input -d $display motionevent CANCEL 1 600")
                tries = 0
                while (got.isEmpty() && tries++ < 3) {
                    kotlinx.coroutines.delay(250)
                    got = A11y.bounded(1_500) { A11y.uiTree(display, emptySet()) } ?: break
                }
            }
            got
        } else {
            if (display != 0) throw IllegalStateException("The background screen needs Phone MCP's accessibility service, which isn't running.")
            dumpTree()
        }
        trees[display] = nodes
        nodes
    }

    private suspend fun dumpTree(): List<UiNode> {
        // Written where both root and the shell user (Shizuku) may write, then read back as bytes.
        val path = "/data/local/tmp/phonemcp-ui.xml"
        var xml = ""
        // uiautomator refuses while the screen is animating ("could not get idle state"); retry a little.
        for (attempt in 0 until 3) {
            xml = Shell.readBytes("uiautomator dump $path >/dev/null && cat $path; rm -f $path", timeoutMs = 20_000).toString(Charsets.UTF_8)
            if (xml.contains("<hierarchy")) break
            kotlinx.coroutines.delay(600)
        }
        if (!xml.contains("<hierarchy")) throw IllegalStateException("uiautomator dump failed (screen may be animating)")
        return parseDump(xml)
    }

    /** Remembers a tree fetched elsewhere (wait_for_text), so tap_element ids match what Claude saw. */
    fun rememberTree(display: Int, nodes: List<UiNode>) { trees[display] = nodes }

    private fun parseDump(xml: String): List<UiNode> {
        val parser = android.util.Xml.newPullParser()
        parser.setInput(xml.reader())
        val nodes = ArrayList<UiNode>()
        val boundsRe = Regex("""\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]""")
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG || parser.name != "node") continue
            fun a(n: String) = parser.getAttributeValue(null, n).orEmpty()
            val password = a("password") == "true"
            val text = if (password) "[password field: content hidden]" else a("text")
            val desc = a("content-desc")
            val resId = a("resource-id").substringAfter(":id/", "")
            val clickable = a("clickable") == "true" || a("long-clickable") == "true" || a("checkable") == "true"
            val editable = a("class").endsWith("EditText")
            if (text.isBlank() && desc.isBlank() && !clickable && !editable) continue
            val m = boundsRe.find(a("bounds")) ?: continue
            val (l, t, rr, b) = m.destructured
            if (rr.toInt() <= l.toInt() || b.toInt() <= t.toInt()) continue
            val label = listOf(text, desc.takeIf { it != text }.orEmpty(), resId.takeIf { text.isBlank() && desc.isBlank() }.orEmpty())
                .filter { it.isNotBlank() }.joinToString(" | ")
            val flags = buildList {
                if (editable) add("editable")
                if (a("checked") == "true") add("checked")
                if (a("selected") == "true") add("selected")
                if (a("enabled") == "false") add("disabled")
            }.joinToString(",")
            nodes += UiNode(nodes.size + 1, label, a("class").substringAfterLast('.') + if (flags.isEmpty()) "" else "[$flags]",
                clickable, l.toInt(), t.toInt(), rr.toInt(), b.toInt())
        }
        return nodes
    }

    fun nodeById(id: Int, display: Int = 0): UiNode? = trees[display]?.firstOrNull { it.id == id }

    // ---------- Input ----------

    fun toScreen(v: Number, display: Int = 0): Int = (v.toFloat() / coordScale(display)).roundToInt()
    fun toImage(v: Int, display: Int = 0): Int = (v * coordScale(display)).roundToInt()

    private fun input(display: Int): String {
        // Checked again right before input, not only when the call began: an approval prompt raised by a
        // parallel call meanwhile must never get Claude's tap.
        if (display == 0 && dev.phonemcp.policy.Approvals.pending.value != null)
            throw IllegalStateException("An approval prompt is showing on the phone. Wait for the user to answer it; don't try to tap it.")
        return if (display == 0) "input" else "input -d $display"
    }

    suspend fun tapScreen(x: Int, y: Int, display: Int = 0) = check(Shell.exec("${input(display)} tap $x $y"))
    suspend fun longPressScreen(x: Int, y: Int, ms: Int, display: Int = 0) = check(Shell.exec("${input(display)} swipe $x $y $x $y $ms"))
    suspend fun swipeScreen(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int, display: Int = 0) =
        check(Shell.exec("${input(display)} swipe $x1 $y1 $x2 $y2 $ms", timeoutMs = 15_000L + ms))
    suspend fun keyEvent(code: Int, display: Int = 0) = check(Shell.exec("${input(display)} keyevent $code"))

    /** Returns how the text was entered. */
    suspend fun typeText(text: String, display: Int = 0): String {
        val plainAscii = text.all { it.code in 0x20..0x7e }
        return if (plainAscii) {
            // `input text` reads %s as a space.
            check(Shell.exec("${input(display)} text ${Shell.quote(text.replace(" ", "%s"))}"))
            "typed"
        } else {
            // `input text` cannot send non-ASCII (Lao, emoji, accents). Paste through the clipboard instead.
            // The user's own clipboard is put back afterwards, so typing doesn't wipe what they copied.
            val cm = context.getSystemService(ClipboardManager::class.java)
            val before = withContext(Dispatchers.Main) { runCatching { cm.primaryClip }.getOrNull() }
            withContext(Dispatchers.Main) { cm.setPrimaryClip(ClipData.newPlainText("Phone MCP", text)) }
            try {
                kotlinx.coroutines.delay(150)
                check(Shell.exec("${input(display)} keyevent 279")) // KEYCODE_PASTE
                kotlinx.coroutines.delay(400)
            } finally {
                withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
                    runCatching { if (before != null) cm.setPrimaryClip(before) else cm.clearPrimaryClip() }
                }
            }
            "pasted via clipboard (non-ASCII text)"
        }
    }

    private fun check(r: ShellResult) {
        if (!r.ok) throw IllegalStateException("command failed (${r.exitCode}): ${r.output.take(300)}")
    }

    // ---------- Apps ----------

    data class AppInfo(val label: String, val pkg: String)

    fun launchableApps(): List<AppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    suspend fun openApp(pkg: String, display: Int = 0) {
        val component = context.packageManager.getLaunchIntentForPackage(pkg)?.component
            ?: throw IllegalArgumentException("no launchable app with package '$pkg' (use list_apps)")
        // On the background screen, ask for full screen: with desktop/freeform windowing on, Android
        // otherwise opens the app as a small floating window there (seen on crDroid).
        if (display == 0) { check(Shell.exec("am start -n ${Shell.quote(component.flattenToString())}")); return }
        // Already open there: nothing to do. A second launch would start another copy, and a second Chrome
        // started next to one still loading can stay on its logo for good.
        if (hasTaskOn(display, pkg)) {
            if (foregroundPackage(display) == pkg) return
            // Open there but behind another app: bring that task to the front. Without MULTIPLE_TASK Android
            // reuses the app's task, and it looks on the screen it was asked for first, so the copy on this
            // screen comes forward (not the user's own copy on the main screen).
            check(Shell.exec("am start --display $display --windowingMode 1 -f 0x10000000 -a android.intent.action.MAIN " +
                "-c android.intent.category.LAUNCHER -n ${Shell.quote(component.flattenToString())}"))
            return
        }
        // On a second screen, start a fresh copy of the app in its own task (NEW_TASK | MULTIPLE_TASK)
        // from its launcher entry. Otherwise Android moves the app's existing task over from the main
        // screen or another agent's: that takes the user's own Chrome tab, can leave the app stuck on its
        // splash screen, and opens whatever page was last on top (Play Store's Play Protect page).
        check(Shell.exec("am start --display $display --windowingMode 1 -f 0x18000000 -a android.intent.action.MAIN " +
            "-c android.intent.category.LAUNCHER -n ${Shell.quote(component.flattenToString())}"))
    }

    /** The app of the top task on a second screen, from the system's task list (for when accessibility sees nothing). */
    suspend fun topTaskOn(display: Int): String? {
        if (display == 0) return null
        val r = Shell.exec("dumpsys activity activities | grep -E 'Display #|\\* Task\\{'")
        return dev.phonemcp.agent.AgentRules.topTask(r.output, display)
    }

    /** Whether [pkg] has a task on [display], from the system's task list (works even when the app is stuck). */
    suspend fun hasTaskOn(display: Int, pkg: String): Boolean {
        val r = Shell.exec("dumpsys activity activities | grep -E 'Display #|\\* Task\\{'")
        return dev.phonemcp.agent.AgentRules.hasTask(r.output, display, pkg)
    }

    fun appLabel(pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    suspend fun closeApp(pkg: String) = check(Shell.exec("am force-stop ${Shell.quote(pkg)}"))

    // ---------- State ----------

    suspend fun foregroundPackage(display: Int = 0): String? {
        // dumpsys reports the top app across all displays, so it can't be trusted once the background
        // screen is on; the accessibility service knows the top window of each display.
        if (A11y.connected) {
            val skip = floating(display).pkgs
            A11y.bounded(1_500) { runCatching { A11y.foregroundPackage(display, skip) }.getOrNull() }?.let { return it }
        }
        if (display != 0) return null
        val r = Shell.exec("dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'")
        return Regex("""([A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+""").find(r.output)?.groupValues?.get(1)
    }

    // ---------- Floating windows ----------

    /**
     * Apps floating over the main screen: app bubbles (like the Claude app opened as a bubble),
     * picture-in-picture and freeform windows. [pkgs] are all such apps, [visible] the windows on screen now.
     * They belong to the user: Claude works in the app under them.
     */
    class Floating(val pkgs: Set<String>, val visible: List<A11y.AppWindow>, val ours: List<A11y.AppWindow> = emptyList()) {
        val isOpen get() = visible.isNotEmpty()
        /** The user's floating windows and Phone MCP's own agents window: masked in screenshots, taps refused. */
        val all get() = visible + ours
        companion object { val NONE = Floating(emptySet(), emptyList()) }
    }

    @Volatile private var floatingCache: Pair<Long, Floating>? = null

    /** Forget the cached floating windows (a window may be opening or closing). */
    fun refreshFloating() { floatingCache = null }

    /**
     * The app in front, read once more after a short wait when it isn't [expected]: while the user opens
     * or closes a floating window (the Claude app as a bubble), Android briefly reports that app as the
     * one in front, before its task shows as floating.
     */
    suspend fun settledForeground(display: Int, expected: String?): String? {
        val first = foregroundPackage(display)
        if (first == expected || expected == null || display != 0) return first
        kotlinx.coroutines.delay(700)
        refreshFloating()
        return foregroundPackage(display)
    }

    suspend fun floating(display: Int = 0): Floating {
        if (display != 0 || !A11y.connected) return Floating.NONE
        val base = appFloating()
        // Phone MCP's agents window belongs to the user too: Claude must never press its Allow buttons.
        val mine = dev.phonemcp.agent.AgentWindow.bounds ?: return base
        return Floating(base.pkgs + context.packageName, base.visible, listOf(A11y.AppWindow(context.packageName, android.graphics.Rect(mine), false)))
    }

    private suspend fun appFloating(): Floating {
        floatingCache?.let { (at, f) -> if (System.currentTimeMillis() - at < 800) return f }
        val windows = A11y.bounded(1_500) { runCatching { A11y.appWindows(0) }.getOrNull() } ?: return Floating.NONE
        // One app on screen (the usual case): nothing floats, and no need to read the task list.
        val f = if (windows.mapNotNull { it.pkg }.distinct().size < 2) Floating.NONE else {
            val tasks = floatingTasks()
            val pkgs = windows.mapNotNull { it.pkg }.filter { it in tasks }.toSet()
            // Every app "floating" means split screen or a freeform desktop: then nothing is in front of anything.
            if (pkgs.isEmpty() || windows.all { it.pkg in pkgs }) Floating.NONE
            else Floating(pkgs, windows.filter { it.pkg in pkgs && tasks[it.pkg] == true })
        }
        floatingCache = System.currentTimeMillis() to f
        return f
    }

    /** Apps whose task on the main display isn't full screen (multi-window, pinned or freeform), and whether it is visible. */
    private suspend fun floatingTasks(): Map<String, Boolean> {
        val r = Shell.exec("dumpsys activity activities | grep -E 'Display #|\\* Task\\{'")
        val out = HashMap<String, Boolean>()
        var onMain = false
        for (raw in r.output.lines()) {
            val line = raw.trim()
            if (line.startsWith("Display #")) { onMain = Regex("""^Display #0\b""").containsMatchIn(line); continue }
            if (!onMain) continue
            val mode = Regex("""\bmode=([a-z-]+)""").find(line)?.groupValues?.get(1) ?: continue
            if (mode !in FLOATING_MODES) continue
            val pkg = Regex("""\b[AI]=(?:\d+:)?([A-Za-z0-9_.]+)""").find(line)?.groupValues?.get(1) ?: continue
            out[pkg] = (out[pkg] ?: false) || line.contains("visible=true")
        }
        return out
    }

    private val FLOATING_MODES = setOf("multi-window", "pinned", "freeform")

    /** The main screen's size in pixels, in the current orientation. */
    fun screenSize(): Pair<Int, Int> {
        val p = android.graphics.Point()
        @Suppress("DEPRECATION")
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(p)
        return p.x to p.y
    }

    fun isLocked() = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
    fun isScreenOn() = context.getSystemService(PowerManager::class.java).isInteractive

    fun stateSummary(foreground: String?): String {
        val bm = context.getSystemService(BatteryManager::class.java)
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val rotation = when (display?.rotation) {
            Surface.ROTATION_90 -> "landscape (90)"; Surface.ROTATION_180 -> "portrait upside-down (180)"
            Surface.ROTATION_270 -> "landscape (270)"; else -> "portrait (0)"
        }
        return buildString {
            appendLine("foreground_app: ${foreground ?: "unknown"}")
            appendLine("screen_on: ${isScreenOn()}")
            appendLine("locked: ${isLocked()}")
            appendLine("orientation: $rotation")
            appendLine("battery: ${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%${if (bm.isCharging) " (charging)" else ""}")
            append("coordinate_scale: ${coordScale(0)} (tool coordinates are pixels in the latest screenshot)")
        }
    }
}
