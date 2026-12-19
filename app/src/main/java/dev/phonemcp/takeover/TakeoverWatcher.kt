package dev.phonemcp.takeover

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import dev.phonemcp.device.Shell
import dev.phonemcp.policy.Approvals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.InputStream

/** When Claude last acted on the main screen, and when the user last resumed. Set by the tools and the service. */
object Takeover {
    @Volatile var lastClaudeActionOnMain = 0L
        private set
    @Volatile var resumedAt = 0L

    fun claudeActed() { lastClaudeActionOnMain = System.currentTimeMillis() }
}

/**
 * Pauses Phone MCP when the user touches the main screen while Claude is using it ("takeover").
 * Watches the touchscreen with `getevent` through the backend (root or Shizuku); only real fingers
 * show up there, never Claude's own taps. Touches on the user's floating windows (an app bubble they
 * chat with Claude in) and on the approval prompt don't count.
 */
class TakeoverWatcher(
    private val context: Context,
    private val scope: CoroutineScope,
    private val isPaused: () -> Boolean,
    private val isOnFloatingWindow: suspend (Int, Int) -> Boolean,
    private val onTakeover: () -> Unit,
    private val onLog: (String) -> Unit,
) {
    private val jobs = ArrayList<Job>()
    @Volatile private var stream: InputStream? = null
    private val touches = Channel<TouchDown>(Channel.CONFLATED)

    @Volatile private var stopped = false
    private val live get() = !stopped && scope.isActive

    fun start() {
        stopped = false
        jobs += scope.launch(Dispatchers.IO) { readLoop() }
        jobs += scope.launch { for (t in touches) handle(t) }
    }

    @Volatile private var device: TouchDevice? = null

    private suspend fun readLoop() {
        val dev = GetEvent.parseDevices(Shell.exec("getevent -pl", timeoutMs = 10_000).output).firstOrNull()
        if (dev == null) {
            onLog("Phone MCP: takeover detection found no touchscreen, so it's off.")
            return
        }
        device = dev
        var backoff = 2_000L
        while (live) {
            val startedAt = System.currentTimeMillis()
            try {
                // Raw events straight from the device file: getevent would buffer its output in a pipe.
                val s = Shell.stream("cat ${Shell.quote(dev.path)}")
                stream = s
                val parser = TouchParser()
                val buf = ByteArray(TouchParser.EVENT_SIZE)
                java.io.DataInputStream(s).use { input ->
                    while (true) {
                        input.readFully(buf)
                        val (type, code, value) = TouchParser.decode(buf)
                        parser.feedEvent(type, code, value)?.let { touches.trySend(it) }
                    }
                }
            } catch (e: Exception) {
                if (!live) return
            } finally {
                stream = null
            }
            if (!live) return
            if (System.currentTimeMillis() - startedAt > 60_000) backoff = 2_000L
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(60_000L)
        }
    }

    private suspend fun handle(t: TouchDown) {
        val now = System.currentTimeMillis()
        fun allowed(onFloating: Boolean) = TakeoverRules.shouldPause(now, Takeover.lastClaudeActionOnMain, Takeover.resumedAt,
            isPaused(), Approvals.pending.value != null, onFloating)
        if (!allowed(false)) return
        val dev = device ?: return
        val (x, y) = screenPoint(t, dev)
        if (!allowed(runCatching { isOnFloatingWindow(x, y) }.getOrDefault(false))) return
        onTakeover()
    }

    private fun screenPoint(t: TouchDown, dev: TouchDevice): Pair<Int, Int> {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val size = android.graphics.Point()
        @Suppress("DEPRECATION") display?.getRealSize(size)
        return TouchMapping.toScreen(t, dev, size.x, size.y, display?.rotation ?: 0)
    }

    fun stop() {
        stopped = true
        jobs.forEach { it.cancel() }
        jobs.clear()
        runCatching { stream?.close() }
        stream = null
    }
}
