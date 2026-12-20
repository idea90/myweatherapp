package dev.phonemcp.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import dev.phonemcp.device.Shell
import dev.phonemcp.display.BackgroundDisplay
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/** Marks a tool call made by a sub-agent, so approvals and the agents window know whose it is. */
class AgentCall(val name: String) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<AgentCall>
}

/**
 * Sub-agents: up to [MAX] Claude sessions, each working on its own hidden screen.
 *
 * Each agent gets a virtual display that Phone MCP creates itself, drawn into an ImageReader: that is
 * where screenshots come from and what the agents window shows live. Apps start on it with
 * `am start --display` (root or Shizuku), input goes there with `input -d`, and the UI tree comes
 * from the accessibility service. An agent passes its name with each call (`agent`), so its taps and
 * screen reads only touch its own display.
 */
object AgentHub {
    const val MAX = 4
    // Same size in dp as a 720x1600 screen at 320 dpi (apps lay out the same), with 44% fewer pixels to draw and copy.
    const val WIDTH = 540
    const val HEIGHT = 1200
    const val DPI = 240
    /** Agent screens are capped at this many frames a second (Android 14+), so they cost the phone far less. */
    private const val FPS = 20f

    enum class CursorKind { TAP, HOLD, DRAG }

    /** Where an agent last acted, as fractions of its screen, for the cursor in its pane. */
    data class Cursor(val x: Float, val y: Float, val x2: Float, val y2: Float, val kind: CursorKind, val at: Long)

    /** What the agents window shows for one agent. */
    data class AgentUi(
        val name: String, val index: Int, val displayId: Int, val status: String?, val preview: Bitmap?,
        val cursor: Cursor?, val hidden: Boolean,
    )

    private class Agent(val name: String, val index: Int, val display: VirtualDisplay, val reader: ImageReader, val thread: HandlerThread) {
        val displayId: Int get() = display.display.displayId
        val handler = Handler(thread.looper)
        val lock = Any()
        /** The newest frame not yet copied (frames are copied at most every [intervalFor]). */
        var pending: android.media.Image? = null
        var scheduled = false
        /** A screenshot is waiting: copy the next frame at once. */
        @Volatile var wantFull = false
        var wide: Bitmap? = null
        var tmp: ByteBuffer? = null
        @Volatile var hasFrame = false
        @Volatile var lastCopy = 0L
        @Volatile var lastPreview = 0L
        @Volatile var preview: Bitmap? = null
        @Volatile var status: String? = null
        @Volatile var cursor: Cursor? = null
        @Volatile var hidden = false
        val messages = java.util.Collections.synchronizedList(ArrayList<String>())
    }

    private val agents = ConcurrentHashMap<String, Agent>()
    private val lock = Mutex()
    private var savedResizable: String? = null
    private var changedResizable = false

    private val _ui = MutableStateFlow<List<AgentUi>>(emptyList())
    val ui: StateFlow<List<AgentUi>> = _ui

    val count get() = agents.size
    val names: List<String> get() = agents.values.sortedBy { it.index }.map { it.name }

    private fun key(name: String) = name.trim().lowercase()

    fun displayOf(name: String): Int? = agents[key(name)]?.displayId
    fun nameOf(displayId: Int): String? = agents.values.firstOrNull { it.displayId == displayId }?.name
    fun isAgentDisplay(displayId: Int) = agents.values.any { it.displayId == displayId }

    /** Starts [name]'s screen (or returns the one it has) and returns its display id. */
    suspend fun start(context: Context, name: String): Int = lock.withLock {
        val clean = name.trim().take(24)
        require(clean.isNotEmpty()) { "name is empty" }
        require(clean.all { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' }) { "name can only have letters, digits, spaces, - and _" }
        agents[key(clean)]?.let { return@withLock it.displayId }
        if (agents.size >= MAX) throw IllegalStateException("There are already $MAX agents (${names.joinToString()}). Stop one first.")

        if (agents.isEmpty() && !BackgroundDisplay.isOn) {
            // Some apps say they can't run in resizable windows; without this Android refuses to put them on a second display.
            savedResizable = Shell.exec("settings get global force_resizable_activities").output.trim().takeIf { it.isNotEmpty() && it != "null" }
            changedResizable = Shell.exec("settings put global force_resizable_activities 1").ok
        }

        val index = (0 until MAX).first { i -> agents.values.none { it.index == i } }
        val reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 3)
        val thread = HandlerThread("agent-$clean").apply { start() }
        val dm = context.getSystemService(DisplayManager::class.java)
        val base = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        // Hidden flags: supports touch (1 << 6) and remove its apps when it goes (1 << 8). Older builds may refuse them.
        val withHidden = base or (1 shl 6) or (1 shl 8)
        val display = (if (android.os.Build.VERSION.SDK_INT >= 34) runCatching { capped(dm, clean, reader, withHidden) }.getOrNull()
            ?: runCatching { capped(dm, clean, reader, base) }.getOrNull() else null)
            ?: runCatching { dm.createVirtualDisplay("Phone MCP: $clean", WIDTH, HEIGHT, DPI, reader.surface, withHidden) }.getOrNull()
            ?: runCatching { dm.createVirtualDisplay("Phone MCP: $clean", WIDTH, HEIGHT, DPI, reader.surface, base) }.getOrNull()
        if (display == null) {
            reader.close(); thread.quitSafely()
            restoreIfEmpty()
            throw IllegalStateException("Android didn't create a screen for the agent.")
        }
        val agent = Agent(clean, index, display, reader, thread)
        reader.setOnImageAvailableListener({ r -> onFrame(agent, r) }, agent.handler)
        agents[key(clean)] = agent
        publish()
        agent.displayId
    }

    @androidx.annotation.RequiresApi(34)
    private fun capped(dm: DisplayManager, name: String, reader: ImageReader, flags: Int): VirtualDisplay? {
        val config = android.hardware.display.VirtualDisplayConfig.Builder("Phone MCP: $name", WIDTH, HEIGHT, DPI)
            .setSurface(reader.surface).setFlags(flags).setRequestedRefreshRate(FPS).build()
        return dm.createVirtualDisplay(config, null, null)
    }

    suspend fun stop(name: String): Boolean = lock.withLock {
        val a = agents.remove(key(name)) ?: return@withLock false
        release(a)
        restoreIfEmpty()
        publish()
        true
    }

    suspend fun stopAll() = lock.withLock {
        val all = agents.values.toList()
        agents.clear()
        all.forEach { release(it) }
        restoreIfEmpty()
        publish()
    }

    private fun release(a: Agent) {
        a.handler.removeCallbacksAndMessages(null)
        a.handler.post { synchronized(a.lock) { runCatching { a.pending?.close() }; a.pending = null } }
        runCatching { a.display.release() }
        runCatching { a.reader.close() }
        a.thread.quitSafely()
    }

    private suspend fun restoreIfEmpty() {
        if (agents.isNotEmpty() || !changedResizable || BackgroundDisplay.isOn) return
        val v = savedResizable
        Shell.exec(if (v == null) "settings delete global force_resizable_activities" else "settings put global force_resizable_activities ${Shell.quote(v)}")
        changedResizable = false
        savedResizable = null
    }

    // ---------- frames ----------

    /**
     * Frames come as fast as the agent's app draws. Copying each one (and scaling it for the pane) is
     * what made the phone stutter with two agents, so only the newest frame is kept, and it is copied
     * every 250 ms while its pane is on screen, and otherwise only when a screenshot needs it.
     */
    private fun onFrame(a: Agent, r: ImageReader) {
        val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return
        synchronized(a.lock) { runCatching { a.pending?.close() }; a.pending = img }
        if (a.wantFull) { process(a); return }
        // Hidden or folded: keep only the newest frame, and copy it when a screenshot asks for it.
        if (!shown(a)) return
        val due = a.lastCopy + 250
        if (SystemClock.uptimeMillis() >= due) process(a)
        else if (!a.scheduled) { a.scheduled = true; a.handler.postAtTime({ a.scheduled = false; process(a) }, due) }
    }

    private fun shown(a: Agent) = !a.hidden && AgentWindow.size.value != AgentWindow.Size.MINI && AgentWindow.bounds != null

    private fun process(a: Agent) {
        synchronized(a.lock) {
            val img = a.pending ?: return
            a.pending = null
            try {
                val now = SystemClock.uptimeMillis()
                a.lastCopy = now
                val plane = img.planes[0]
                val rowPx = plane.rowStride / plane.pixelStride
                var wide = a.wide
                if (wide == null || wide.width != rowPx) { wide = Bitmap.createBitmap(rowPx, HEIGHT, Bitmap.Config.ARGB_8888); a.wide = wide }
                val need = rowPx * HEIGHT * 4
                var tmp = a.tmp
                if (tmp == null || tmp.capacity() != need) { tmp = ByteBuffer.allocateDirect(need); a.tmp = tmp }
                tmp.clear()
                val src = plane.buffer
                src.rewind()
                if (src.remaining() > need) src.limit(src.position() + need)
                tmp.put(src)
                tmp.rewind()
                wide.copyPixelsFromBuffer(tmp)
                a.hasFrame = true
                a.wantFull = false
                if (shown(a)) {
                    val p = Bitmap.createBitmap(PREVIEW_W, PREVIEW_H, Bitmap.Config.ARGB_8888)
                    Canvas(p).drawBitmap(wide, Rect(0, 0, WIDTH, HEIGHT), Rect(0, 0, PREVIEW_W, PREVIEW_H), previewPaint)
                    a.preview = p
                    publish()
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { img.close() }
            }
        }
    }

    private const val PREVIEW_W = 270
    private const val PREVIEW_H = 600
    private val previewPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** A copy of the agent's screen as it is now, at full size. Black until something has drawn on it. */
    suspend fun capture(displayId: Int): Bitmap {
        val a = agents.values.firstOrNull { it.displayId == displayId } ?: throw IllegalStateException("That agent's screen is gone.")
        // Copy the newest frame now, if one is waiting (a still screen sends none, and the last copy is current).
        val asked = SystemClock.uptimeMillis()
        a.wantFull = true
        a.handler.post { process(a) }
        val deadline = asked + 1_500
        while ((!a.hasFrame || a.lastCopy < asked) && SystemClock.uptimeMillis() < deadline) {
            delay(50)
            if (a.hasFrame && a.pending == null && SystemClock.uptimeMillis() - asked > 200) break
        }
        synchronized(a.lock) {
            val wide = a.wide
            if (!a.hasFrame || wide == null) return Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF000000.toInt()) }
            return Bitmap.createBitmap(wide, 0, 0, WIDTH, HEIGHT).copy(Bitmap.Config.ARGB_8888, true)
        }
    }

    // ---------- status, cursor, messages ----------

    /** What the agent is doing now ("Tapping"), or null when its call ended. */
    fun status(name: String, text: String?) {
        val a = agents[key(name)] ?: return
        a.status = text
        publish()
    }

    fun cursor(displayId: Int, kind: CursorKind, x: Int, y: Int, x2: Int = x, y2: Int = y) {
        val a = agents.values.firstOrNull { it.displayId == displayId } ?: return
        a.cursor = Cursor(x / WIDTH.toFloat(), y / HEIGHT.toFloat(), x2 / WIDTH.toFloat(), y2 / HEIGHT.toFloat(), kind, SystemClock.uptimeMillis())
        publish()
    }

    fun setHidden(name: String, hidden: Boolean) {
        val a = agents[key(name)] ?: return
        a.hidden = hidden
        // Coming back into view: show its screen as it is now, not as it was when hidden.
        if (!hidden) a.handler.post { a.lastCopy = 0; if (a.pending != null) process(a) else refreshPreview(a) }
        publish()
    }

    /** Remakes the pane picture from the last copy (when a pane comes back and the screen hasn't changed since). */
    private fun refreshPreview(a: Agent) = synchronized(a.lock) {
        val wide = a.wide ?: return@synchronized
        if (!a.hasFrame || !shown(a)) return@synchronized
        val p = Bitmap.createBitmap(PREVIEW_W, PREVIEW_H, Bitmap.Config.ARGB_8888)
        Canvas(p).drawBitmap(wide, Rect(0, 0, WIDTH, HEIGHT), Rect(0, 0, PREVIEW_W, PREVIEW_H), previewPaint)
        a.preview = p
        publish()
    }

    /** The agents window changed size (folded or opened): refresh pictures that may be out of date. */
    fun windowChanged() { agents.values.forEach { a -> a.handler.post { refreshPreview(a) } } }

    /** A message from the user, delivered with the agent's next tool result. [to] null: every agent. */
    fun send(to: String?, text: String) {
        val t = text.trim().take(2000)
        if (t.isEmpty()) return
        val targets = if (to == null) agents.values.toList() else listOfNotNull(agents[key(to)])
        targets.forEach { it.messages.add(t) }
    }

    fun takeMessages(name: String): List<String> {
        val a = agents[key(name)] ?: return emptyList()
        synchronized(a.messages) {
            val out = ArrayList(a.messages)
            a.messages.clear()
            return out
        }
    }

    private fun publish() {
        _ui.value = agents.values.sortedBy { it.index }.map {
            AgentUi(it.name, it.index, it.displayId, it.status, it.preview, it.cursor, it.hidden)
        }
        AgentWindow.sync(_ui.value.isNotEmpty())
    }
}
