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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

class Screenshot(val jpegBase64: String, val width: Int, val height: Int, val fullWidth: Int, val fullHeight: Int, val looksBlack: Boolean)

class UiNode(val id: Int, val label: String, val cls: String, val clickable: Boolean, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val cx get() = (left + right) / 2
    val cy get() = (top + bottom) / 2
}

/** Everything that touches the phone. Main display only in this demo. */
class PhoneDevice(private val context: Context) {

    /** Scale of the most recent screenshot; tool coordinates are in that image's pixels. */
    @Volatile var coordScale: Float = 0.5f
        private set
    @Volatile private var lastTree: List<UiNode> = emptyList()

    private val shotFile = File(context.cacheDir, "shot.png")
    private val dumpFile = File(context.cacheDir, "ui.xml")
    private val uid = android.os.Process.myUid()

    // ---------- Screen ----------

    suspend fun screenshot(scale: Float, quality: Int, rememberScale: Boolean = true): Screenshot = withContext(Dispatchers.IO) {
        val bmp = capture()
        val s = scale.coerceIn(0.1f, 1f)
        val w = (bmp.width * s).roundToInt().coerceAtLeast(1)
        val h = (bmp.height * s).roundToInt().coerceAtLeast(1)
        val scaled = if (s == 1f) bmp else Bitmap.createScaledBitmap(bmp, w, h, true)
        val black = isMostlyBlack(scaled)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(20, 95), out)
        if (rememberScale) coordScale = s
        val result = Screenshot(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), w, h, bmp.width, bmp.height, black)
        if (scaled !== bmp) scaled.recycle()
        bmp.recycle()
        result
    }

    /** Small grayscale thumbnail for change detection. */
    suspend fun thumbnail(): IntArray = withContext(Dispatchers.IO) {
        val bmp = capture()
        val small = Bitmap.createScaledBitmap(bmp, 48, (48f * bmp.height / bmp.width).roundToInt().coerceAtLeast(1), true)
        val px = IntArray(small.width * small.height)
        small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
        small.recycle(); bmp.recycle()
        IntArray(px.size) { i -> val c = px[i]; ((c shr 16 and 0xff) * 3 + (c shr 8 and 0xff) * 6 + (c and 0xff)) / 10 }
    }

    private suspend fun capture(): Bitmap {
        val path = shotFile.absolutePath
        val r = RootShell.exec("screencap -p ${RootShell.quote(path)} && chown $uid:$uid ${RootShell.quote(path)} && chmod 600 ${RootShell.quote(path)}")
        if (!r.ok) throw IllegalStateException("screencap failed: ${r.output.take(300)}")
        return BitmapFactory.decodeFile(path) ?: throw IllegalStateException("could not decode screenshot")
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

    suspend fun uiTree(): List<UiNode> = withContext(Dispatchers.IO) {
        val path = RootShell.quote(dumpFile.absolutePath)
        var r = ShellResult(1, "")
        // uiautomator refuses while the screen is animating ("could not get idle state"); retry a little.
        for (attempt in 0 until 3) {
            r = RootShell.exec("uiautomator dump $path >/dev/null && chown $uid:$uid $path && chmod 600 $path", timeoutMs = 20_000)
            if (r.ok && dumpFile.length() > 0) break
            kotlinx.coroutines.delay(600)
        }
        if (!r.ok) throw IllegalStateException("uiautomator dump failed (screen may be animating): ${r.output.take(200)}")
        val nodes = parseDump(dumpFile.readText())
        lastTree = nodes
        nodes
    }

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

    fun nodeById(id: Int): UiNode? = lastTree.firstOrNull { it.id == id }

    // ---------- Input ----------

    fun toScreen(v: Number): Int = (v.toFloat() / coordScale).roundToInt()
    fun toImage(v: Int): Int = (v * coordScale).roundToInt()

    suspend fun tapScreen(x: Int, y: Int) = check(RootShell.exec("input tap $x $y"))
    suspend fun longPressScreen(x: Int, y: Int, ms: Int) = check(RootShell.exec("input swipe $x $y $x $y $ms"))
    suspend fun swipeScreen(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) =
        check(RootShell.exec("input swipe $x1 $y1 $x2 $y2 $ms", timeoutMs = 15_000L + ms))
    suspend fun keyEvent(code: Int) = check(RootShell.exec("input keyevent $code"))

    /** Returns how the text was entered. */
    suspend fun typeText(text: String): String {
        val plainAscii = text.all { it.code in 0x20..0x7e }
        return if (plainAscii) {
            // `input text` reads %s as a space.
            check(RootShell.exec("input text ${RootShell.quote(text.replace(" ", "%s"))}"))
            "typed"
        } else {
            // `input text` cannot send non-ASCII (Lao, emoji, accents). Paste through the clipboard instead.
            withContext(Dispatchers.Main) {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("Phone MCP", text))
            }
            kotlinx.coroutines.delay(150)
            check(RootShell.exec("input keyevent 279")) // KEYCODE_PASTE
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

    suspend fun openApp(pkg: String) {
        val component = context.packageManager.getLaunchIntentForPackage(pkg)?.component
            ?: throw IllegalArgumentException("no launchable app with package '$pkg' (use list_apps)")
        check(RootShell.exec("am start -n ${RootShell.quote(component.flattenToString())}"))
    }

    suspend fun closeApp(pkg: String) = check(RootShell.exec("am force-stop ${RootShell.quote(pkg)}"))

    // ---------- State ----------

    suspend fun foregroundPackage(): String? {
        val r = RootShell.exec("dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'")
        return Regex("""([A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+""").find(r.output)?.groupValues?.get(1)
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
            append("coordinate_scale: $coordScale (tool coordinates are pixels in the latest screenshot)")
        }
    }

    companion object {
        /** Mean absolute difference between two thumbnails, 0..255. */
        fun diff(a: IntArray, b: IntArray): Double {
            if (a.size != b.size) return 255.0
            var sum = 0L
            for (i in a.indices) sum += abs(a[i] - b[i])
            return sum.toDouble() / a.size
        }
    }
}
