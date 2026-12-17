package dev.phonemcp.bubble

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Floating chat bubble over every app: the user's channel to Claude while it works, plus Pause and Stop.
 *
 * Claude writes with `say`; the user's messages reach Claude through `wait_for_user`, or attached to
 * the next tool result. Claude must never be able to write "user" messages itself, so PhoneTools
 * refuses taps inside [bounds] and typing while [inputFocused] (see PhoneTools.bubbleCheck).
 */
object Bubble {
    data class Msg(val fromUser: Boolean, val text: String, val at: Long = System.currentTimeMillis())

    data class State(
        val messages: List<Msg> = emptyList(),
        val expanded: Boolean = false,
        val unread: Boolean = false,
        /** Claude is inside wait_for_user right now. */
        val claudeWaiting: Boolean = false,
        /** How many of the user's messages Claude hasn't received yet. */
        val notReadByClaude: Int = 0,
        /** Last message from Claude, shown next to the collapsed bubble for a few seconds. */
        val peek: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** User messages Claude hasn't received yet. */
    private val inbox = MutableStateFlow<List<String>>(emptyList())
    private val main = Handler(Looper.getMainLooper())

    private var view: ComposeView? = null
    private var params: WindowManager.LayoutParams? = null
    private var owner: OverlayOwner? = null
    private var actions: BubbleActions? = null

    /** Where the bubble is on the main screen, in screen pixels (null when hidden). */
    @Volatile var bounds: Rect? = null
        private set

    /** The user's cursor is in the bubble's text field. */
    @Volatile var inputFocused: Boolean = false
        internal set

    val isShown get() = view != null
    val hasUnreadForClaude get() = inbox.value.isNotEmpty()

    // ---------- Claude's side ----------

    fun say(text: String) {
        val t = text.trim().take(2000)
        if (t.isEmpty()) return
        update { s -> s.copy(messages = (s.messages + Msg(false, t)).takeLast(60), unread = !s.expanded, peek = if (s.expanded) null else t) }
        main.removeCallbacks(clearPeek)
        main.postDelayed(clearPeek, 8_000)
    }

    /** Returns the user's messages (joined), or null if none arrived within [timeoutMs]. */
    suspend fun waitForUser(timeoutMs: Long): String? {
        update { it.copy(claudeWaiting = true) }
        try {
            withTimeoutOrNull(timeoutMs) { inbox.first { it.isNotEmpty() } } ?: return null
            return takeInbox()
        } finally {
            update { it.copy(claudeWaiting = false) }
        }
    }

    /** Messages the user sent that Claude hasn't seen, removing them from the queue. */
    fun takeInbox(): String? = synchronized(inbox) {
        val taken = inbox.value
        inbox.value = emptyList()
        if (taken.isNotEmpty()) update { it.copy(notReadByClaude = 0) }
        taken.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    // ---------- User's side (called from the bubble UI) ----------

    internal fun userSend(text: String) {
        val t = text.trim().take(2000)
        if (t.isEmpty()) return
        update { s -> s.copy(messages = (s.messages + Msg(true, t)).takeLast(60)) }
        synchronized(inbox) {
            inbox.value = inbox.value + t
            update { it.copy(notReadByClaude = inbox.value.size) }
        }
    }

    internal fun setExpanded(expanded: Boolean) {
        update { it.copy(expanded = expanded, unread = if (expanded) false else it.unread, peek = null) }
        val v = view ?: return
        val p = params ?: return
        // Focusable only while expanded, so the keyboard works; otherwise the app below keeps focus.
        p.flags = if (expanded) baseFlags else baseFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (!expanded) inputFocused = false
        runCatching { wm(v.context).updateViewLayout(v, p) }
    }

    // Dragging uses screen coordinates (rawX/rawY). Coordinates relative to the bubble don't work,
    // because the window moves under the finger while it's dragged.
    private var downRawX = 0f
    private var downRawY = 0f
    private var downX = 0
    private var downY = 0
    private var dragging = false

    /** Touch handler for drag areas. A touch that doesn't move past the slop counts as a tap. */
    internal fun onDragTouch(ev: MotionEvent, onTap: (() -> Unit)?): Boolean {
        val v = view ?: return false
        val p = params ?: return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX; downRawY = ev.rawY; downX = p.x; downY = p.y; dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downRawX; val dy = ev.rawY - downRawY
                if (!dragging && dx * dx + dy * dy > slop(v) * slop(v)) dragging = true
                if (dragging) {
                    p.x = (downX + dx).toInt().coerceAtLeast(0)
                    p.y = (downY + dy).toInt().coerceAtLeast(0)
                    runCatching { wm(v.context).updateViewLayout(v, p) }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) prefs(v.context).edit().putInt("x", p.x).putInt("y", p.y).apply()
                else onTap?.invoke()
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    private fun slop(v: View) = ViewConfiguration.get(v.context).scaledTouchSlop.toFloat()

    internal val actionsOrNull get() = actions

    // ---------- Window ----------

    private const val baseFlags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH

    /** Shows the bubble (main thread). Returns false if the app may not draw over other apps. */
    fun show(context: Context, actions: BubbleActions): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        main.post {
            if (view != null) return@post
            this.actions = actions
            val app = context.applicationContext
            val o = OverlayOwner().also { it.start() }
            val v = ComposeView(app).apply {
                setViewTreeLifecycleOwner(o)
                setViewTreeSavedStateRegistryOwner(o)
                setContent { BubbleUi() }
                viewTreeObserver.addOnGlobalLayoutListener { updateBounds(this) }
            }
            val sp = prefs(app)
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                baseFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = sp.getInt("x", 24)
                y = sp.getInt("y", 400)
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
            try {
                wm(app).addView(v, p)
                view = v; params = p; owner = o
            } catch (e: Exception) {
                o.stop()
            }
        }
        return true
    }

    fun hide() {
        main.post {
            view?.let { v -> runCatching { wm(v.context).removeView(v) } }
            owner?.stop()
            view = null; params = null; owner = null; actions = null
            bounds = null; inputFocused = false
            update { it.copy(expanded = false, peek = null) }
        }
    }

    /** Forgets the conversation (on Stop). */
    fun reset() {
        synchronized(inbox) { inbox.value = emptyList() }
        dragging = false
        _state.value = State()
    }

    private fun updateBounds(v: View) {
        if (!v.isAttachedToWindow || v.width == 0) { bounds = null; return }
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        bounds = Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    private val clearPeek = Runnable { update { it.copy(peek = null) } }

    private fun update(f: (State) -> State) { synchronized(this) { _state.value = f(_state.value) } }
    private fun wm(c: Context) = c.getSystemService(WindowManager::class.java)
    private fun prefs(c: Context) = c.getSharedPreferences("phone_mcp_bubble", Context.MODE_PRIVATE)
}

/** What the bubble's buttons do; implemented by the service. */
interface BubbleActions {
    fun togglePause()
    fun stop()
}

/** Minimal lifecycle so Compose can run in a window that has no activity. */
private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    fun start() {
        saved.performRestore(null)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun stop() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }
}
