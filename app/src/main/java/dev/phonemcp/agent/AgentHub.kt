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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
        /** The newest frame, kept open for screenshots. Frames stay on the graphics chip: nothing is copied. */
        var latest: android.media.Image? = null
        /** The frame the pane shows now (kept open while it is on screen). */
        var shownImage: android.media.Image? = null
        @Volatile var lastPublish = 0L
        @Volatile var hasFrame = false
        var scheduled = false
        @Volatile var preview: Bitmap? = null
        @Volatile var status: String? = null
        @Volatile var cursor: Cursor? = null
        @Volatile var hidden = false
        /** Calls running now for this agent (an agent may make several at once), and when it last made one. */
        val busy = java.util.concurrent.atomic.AtomicInteger(0)
        @Volatile var lastUsed = SystemClock.uptimeMillis()
        @Volatile var released = false
        val messages = java.util.Collections.synchronizedList(ArrayList<String>())
    }

    private val agents = ConcurrentHashMap<String, Agent>()
    private val lock = Mutex()
    private var savedResizable: String? = null
    private var changedResizable = false
    private var prefs: android.content.SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watchdog: Job? = null
    /** Why recently closed agents went away, so their next call says so instead of "no such agent". */
    private val closed = ConcurrentHashMap<String, String>()

    private val _ui = MutableStateFlow<List<AgentUi>>(emptyList())
    val ui: StateFlow<List<AgentUi>> = _ui

    val count get() = agents.size
    val names: List<String> get() = agents.values.sortedBy { it.index }.map { it.name }

    private fun key(name: String) = name.trim().lowercase()

    fun displayOf(name: String): Int? = agents[key(name)]?.displayId

    /** Why the agent [name] isn't there any more, if Phone MCP closed it (idle, or the server stopped). */
    fun closedReason(name: String): String? = closed[key(name)]
    fun nameOf(displayId: Int): String? = agents.values.firstOrNull { it.displayId == displayId }?.name
    fun isAgentDisplay(displayId: Int) = agents.values.any { it.displayId == displayId }

    /** Starts [name]'s screen (or returns the one it has) and returns its display id. */
    suspend fun start(context: Context, name: String): Int = lock.withLock {
        val clean = name.trim().take(24)
        require(clean.isNotEmpty()) { "name is empty" }
        require(clean.all { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' }) { "name can only have letters, digits, spaces, - and _" }
        agents[key(clean)]?.let { it.lastUsed = SystemClock.uptimeMillis(); return@withLock it.displayId }
        if (agents.size >= MAX) throw IllegalStateException("There are already $MAX agents (${names.joinToString()}). Stop one first.")
        if (prefs == null) prefs = context.applicationContext.getSharedPreferences("agents", Context.MODE_PRIVATE)

        if (agents.isEmpty() && !BackgroundDisplay.isOn && !changedResizable) {
            // Some apps say they can't run in resizable windows; without this Android refuses to put them on a second display.
            savedResizable = Shell.exec("settings get global force_resizable_activities").output.trim().takeIf { it.isNotEmpty() && it != "null" }
            changedResizable = Shell.exec("settings put global force_resizable_activities 1").ok
            // Kept on disk too: if Phone MCP is killed with agents open, the user's own value comes back on the next start.
            if (changedResizable) prefs?.edit()?.putString(SAVED_KEY, savedResizable ?: NONE)?.apply()
        }

        val index = (0 until MAX).first { i -> agents.values.none { it.index == i } }
        val reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 4, android.hardware.HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
        val thread = HandlerThread("agent-$clean").apply { start() }
        // Listen before the screen exists, so no early frame sits unread in the reader's queue.
        var made: Agent? = null
        reader.setOnImageAvailableListener({ r ->
            val a = made
            if (a != null) onFrame(a, r) else runCatching { r.acquireLatestImage()?.close() }
        }, Handler(thread.looper))
        val dm = context.getSystemService(DisplayManager::class.java)
        val base = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        // Hidden flags: supports touch (1 << 6) and remove its apps when it goes (1 << 8). Older builds may refuse them.
        val withHidden = base or (1 shl 6) or (1 shl 8)
        // No frame-rate cap: Chrome stayed on its logo on a capped screen in 0.8.7, and the pane rate is set separately.
        val display = runCatching { dm.createVirtualDisplay("Phone MCP: $clean", WIDTH, HEIGHT, DPI, reader.surface, withHidden) }.getOrNull()
            ?: runCatching { dm.createVirtualDisplay("Phone MCP: $clean", WIDTH, HEIGHT, DPI, reader.surface, base) }.getOrNull()
        if (display == null) {
            reader.close(); thread.quitSafely()
            restoreIfEmpty()
            throw IllegalStateException("Android didn't create a screen for the agent.")
        }
        val agent = Agent(clean, index, display, reader, thread)
        made = agent
        agents[key(clean)] = agent
        closed.remove(key(clean))
        startWatchdog()
        publish()
        agent.displayId
    }

    /** Marks the start of one of [name]'s calls: its pane shows [text], and it doesn't count as idle. */
    fun begin(name: String, text: String?) {
        val a = agents[key(name)] ?: return
        a.busy.incrementAndGet()
        a.lastUsed = SystemClock.uptimeMillis()
        if (text != null) a.status = text
        publish()
    }

    /** Ends a call started with [begin]. The status clears only when the agent's last running call ends. */
    fun end(name: String) {
        val a = agents[key(name)] ?: return
        a.lastUsed = SystemClock.uptimeMillis()
        if (a.busy.decrementAndGet() <= 0) { a.busy.set(0); a.status = null }
        publish()
    }

    /**
     * Closes agents that nobody has used for a while. When an agent's Claude session ends without stopping
     * it (the chat closed, the connection dropped), its screen and the apps on it would otherwise run forever.
     */
    private fun startWatchdog() {
        if (watchdog?.isActive == true) return
        watchdog = scope.launch {
            while (true) {
                delay(60_000)
                if (agents.isEmpty()) continue
                val now = SystemClock.uptimeMillis()
                val idle = AgentRules.idle(now, agents.mapValues { it.value.lastUsed }, agents.mapValues { it.value.busy.get() })
                idle.forEach { k ->
                    val a = agents[k] ?: return@forEach
                    if (stop(a.name)) closed[k] = "${a.name}'s screen was closed after ${AgentRules.IDLE_MS / 60_000} minutes without use."
                }
            }
        }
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
        all.forEach { release(it); closed[key(it.name)] = "${it.name}'s screen was closed because Phone MCP stopped." }
        restoreIfEmpty()
        publish()
    }

    private fun release(a: Agent) {
        a.released = true
        // Its open approval requests have no one to answer them now: refuse them, so the call ends.
        dev.phonemcp.policy.Approvals.requests.value.filter { it.agent.equals(a.name, ignoreCase = true) }
            .forEach { dev.phonemcp.policy.Approvals.decide(it.id, dev.phonemcp.policy.Decision.DENY) }
        a.handler.removeCallbacksAndMessages(null)
        // Stop drawing first, then close the frames and the reader on the agent's own thread, after any frame
        // it is handling: closing the reader from here could pull an image out from under a screenshot.
        runCatching { a.display.release() }
        a.handler.post {
            runCatching { a.reader.setOnImageAvailableListener(null, null) }
            synchronized(a.lock) {
                closeFrames(a)
                a.preview = null
                runCatching { a.reader.close() }
            }
        }
        a.thread.quitSafely()
    }

    private suspend fun restoreIfEmpty() {
        if (agents.isNotEmpty() || !changedResizable || BackgroundDisplay.isOn) return
        val v = savedResizable
        Shell.exec(if (v == null) "settings delete global force_resizable_activities" else "settings put global force_resizable_activities ${Shell.quote(v)}")
        changedResizable = false
        savedResizable = null
        prefs?.edit()?.remove(SAVED_KEY)?.apply()
    }

    private const val SAVED_KEY = "saved_force_resizable"
    private const val NONE = "<none>"

    /**
     * The background screen is going away while agents still run: it would put back the user's setting
     * that agents need. Agents keep it on, and put the user's value back when the last one stops.
     */
    fun takeOverResizable(userValue: String?): Boolean {
        if (agents.isEmpty()) return false
        if (!changedResizable) {
            savedResizable = userValue
            changedResizable = true
            prefs?.edit()?.putString(SAVED_KEY, userValue ?: NONE)?.apply()
        }
        return true
    }

    /** On server start: puts back the user's setting if Phone MCP was killed while agents were open. */
    suspend fun recover(context: Context) = lock.withLock {
        val p = context.applicationContext.getSharedPreferences("agents", Context.MODE_PRIVATE).also { prefs = it }
        if (agents.isNotEmpty() || BackgroundDisplay.isOn) return@withLock
        val saved = p.getString(SAVED_KEY, null) ?: return@withLock
        Shell.exec(if (saved == NONE) "settings delete global force_resizable_activities" else "settings put global force_resizable_activities ${Shell.quote(saved)}")
        p.edit().remove(SAVED_KEY).apply()
        changedResizable = false
        savedResizable = null
    }

    // ---------- frames ----------

    /** Pane pictures a second, from the app's setting (5 to 60). Applies at once. */
    @Volatile var paneFps = 30

    private fun shown(a: Agent) = !a.hidden && AgentWindow.size.value != AgentWindow.Size.MINI && AgentWindow.bounds != null

    private fun closeFrames(a: Agent) {
        runCatching { a.latest?.close() }
        if (a.shownImage !== a.latest) runCatching { a.shownImage?.close() }
        a.latest = null; a.shownImage = null
    }

    /**
     * Each frame stays in graphics memory: the pane draws it straight from there (the GPU scales it), and a
     * screenshot reads it back only when asked. Only the newest frame is kept, and the pane takes a new one
     * at most [paneFps] times a second while it is on screen.
     */
    private fun onFrame(a: Agent, r: ImageReader) {
        val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return
        if (a.released) { runCatching { img.close() }; return }
        synchronized(a.lock) {
            if (a.latest != null && a.latest !== a.shownImage) runCatching { a.latest?.close() }
            a.latest = img
            a.hasFrame = true
        }
        if (!shown(a)) return
        val now = SystemClock.uptimeMillis()
        if (now - a.lastPublish >= 1000L / paneFps.coerceIn(5, 60) - 4) showLatest(a)
        else if (!a.scheduled) {
            a.scheduled = true
            a.handler.postAtTime({ a.scheduled = false; if (shown(a)) showLatest(a) }, a.lastPublish + 1000L / paneFps.coerceIn(5, 60))
        }
    }

    private fun showLatest(a: Agent) {
        synchronized(a.lock) {
            val img = a.latest ?: return
            if (img === a.shownImage) return
            val hb = runCatching { img.hardwareBuffer }.getOrNull() ?: return
            val bmp = runCatching { Bitmap.wrapHardwareBuffer(hb, null) }.getOrNull()
            hb.close()
            if (bmp == null) return
            val old = a.shownImage
            a.shownImage = img
            a.preview = bmp
            a.lastPublish = SystemClock.uptimeMillis()
            if (old != null && old !== a.latest) runCatching { old.close() }
        }
        publish()
    }

    /** A copy of the agent's screen as it is now, at full size. Black until something has drawn on it. */
    suspend fun capture(displayId: Int): Bitmap {
        val a = agents.values.firstOrNull { it.displayId == displayId } ?: throw IllegalStateException("That agent's screen is gone.")
        val deadline = SystemClock.uptimeMillis() + 1_000
        while (!a.hasFrame && SystemClock.uptimeMillis() < deadline) delay(50)
        synchronized(a.lock) {
            if (a.released) throw IllegalStateException("That agent's screen was just closed.")
            val img = a.latest ?: a.shownImage ?: return Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF000000.toInt()) }
            val hb = runCatching { img.hardwareBuffer }.getOrNull() ?: throw IllegalStateException("The agent's screen couldn't be read.")
            try {
                val hw = Bitmap.wrapHardwareBuffer(hb, null) ?: throw IllegalStateException("The agent's screen couldn't be read.")
                return hw.copy(Bitmap.Config.ARGB_8888, true)
            } finally {
                hb.close()
            }
        }
    }

    // ---------- status, cursor, messages ----------

    fun cursor(displayId: Int, kind: CursorKind, x: Int, y: Int, x2: Int = x, y2: Int = y) {
        val a = agents.values.firstOrNull { it.displayId == displayId } ?: return
        a.cursor = Cursor(x / WIDTH.toFloat(), y / HEIGHT.toFloat(), x2 / WIDTH.toFloat(), y2 / HEIGHT.toFloat(), kind, SystemClock.uptimeMillis())
        publish()
    }

    fun setHidden(name: String, hidden: Boolean) {
        val a = agents[key(name)] ?: return
        a.hidden = hidden
        // Coming back into view: show its screen as it is now, not as it was when hidden.
        if (!hidden) a.handler.post { if (shown(a)) showLatest(a) }
        publish()
    }

    /** The agents window changed size (folded or opened): refresh pictures that may be out of date. */
    fun windowChanged() { agents.values.forEach { a -> a.handler.post { if (shown(a)) showLatest(a) } } }

    /** A message from the user, delivered with the agent's next tool result. [to] null: every agent. Returns how many got it. */
    fun send(to: String?, text: String): Int {
        val t = text.trim().take(2000)
        if (t.isEmpty()) return 0
        val targets = if (to == null) agents.values.toList() else listOfNotNull(agents[key(to)])
        targets.forEach { it.messages.add(t) }
        return targets.size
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
