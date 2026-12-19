package dev.phonemcp.border

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.RoundedCorner
import android.view.View
import android.view.WindowManager
import dev.phonemcp.a11y.PhoneA11yService

/**
 * The orange frame around the screen while Claude is using the phone.
 *
 * Every tool that looks at or acts on the main screen calls [pulse]. The frame fades in, stays while
 * Claude keeps working, brightens briefly on each action, and fades out [LINGER_MS] after the
 * last call (Claude often thinks for several seconds between calls, so a shorter delay would blink).
 *
 * The window never takes touches or focus. It's added through the accessibility service when that's
 * running (a trusted overlay: above the status bar, and Android never treats it as hiding the app
 * below). Otherwise it's an ordinary app overlay with alpha 0.8, the most Android allows before it
 * starts blocking touches to the app underneath.
 */
object ControlBorder {
    const val LINGER_MS = 15_000L

    /** The user's setting. When off, [pulse] does nothing. */
    @Volatile var enabled = true
        set(v) { field = v; if (!v) hide() }

    /** The user's setting for the status pill ("Claude is tapping…"). */
    @Volatile var statusEnabled = true
        set(v) { field = v; if (!v) main.post { view?.setLabel(null) } }

    /** The user's setting for Claude's cursor (a pointer on taps, a hand on drags). */
    @Volatile var cursorEnabled = true

    /** True while the cursor is drawn; screen captures wait for it to go, so it never shows up in them or in change detection. */
    @Volatile var cursorVisible = false
        private set

    /** Shows Claude's pointer moving to (x, y) on the main screen (screen pixels) and pulsing, as a tap happens there. */
    fun cursorTap(x: Int, y: Int) = cursor { it.tapAt(x.toFloat(), y.toFloat()) }

    /** A closed hand holding at (x, y) for [ms]. */
    fun cursorHold(x: Int, y: Int, ms: Int) = cursor { it.holdAt(x.toFloat(), y.toFloat(), ms.toLong()) }

    /** A hand that closes at the start, follows the drag for [ms], and opens at the end. */
    fun cursorDrag(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) =
        cursor { it.dragAlong(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), ms.toLong()) }

    private fun cursor(play: (BorderView) -> Unit) {
        if (!cursorEnabled) return
        cursorVisible = true
        main.post {
            if (!ensureShown()) { cursorVisible = false; return@post }
            val v = view ?: return@post
            v.show()
            play(v)
            main.removeCallbacks(fadeOut)
            main.postDelayed(fadeOut, LINGER_MS)
        }
    }

    /** Removes the cursor at once (before a screenshot). */
    fun clearCursor() = main.post { view?.clearCursor() }

    internal fun cursorGone() { cursorVisible = false }

    private const val THINKING = "Claude is thinking…"
    private val toThinking = Runnable {
        view?.thinking = true
        if (statusEnabled) view?.setLabel(THINKING)
    }

    /**
     * Shows what Claude is doing right now in a small pill in the status bar area, on any screen it uses.
     * [text] null means the call ended: after a moment the pill says Claude is thinking, until it fades
     * with the border [LINGER_MS] after the last call. It never takes touches.
     */
    fun status(text: String?) {
        if (!statusEnabled && !enabled) return
        main.post {
            if (!ensureShown()) return@post
            val v = view ?: return@post
            main.removeCallbacks(toThinking)
            if (text != null) { v.thinking = false; if (statusEnabled) v.setLabel(text) } else main.postDelayed(toThinking, 1_200)
            v.show()
            main.removeCallbacks(fadeOut)
            main.postDelayed(fadeOut, LINGER_MS)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var view: BorderView? = null
    private var windowManager: WindowManager? = null
    private val fadeOut = Runnable { view?.fadeOut { removeNow() } }

    /** Called once when the server starts, so pulses from tool threads know where to draw. */
    fun attach(context: Context) { appContext = context.applicationContext }

    /** Claude just used the main screen. [acting]: it changed something (tap, type, open), not only looked. */
    fun pulse(acting: Boolean) {
        if (!enabled) return
        main.post {
            if (!ensureShown()) return@post
            view?.borderOn = true
            view?.thinking = false
            view?.wake(acting)
            main.removeCallbacks(fadeOut)
            main.postDelayed(fadeOut, LINGER_MS)
        }
    }

    /** Hide straight away (pause, stop, or the setting turned off). */
    fun hide() = main.post {
        main.removeCallbacks(fadeOut)
        main.removeCallbacks(toThinking)
        view?.fadeOut { removeNow() }
    }

    /** The server stopped. */
    fun detach() {
        hide()
        main.post { appContext = null }
    }

    private fun ensureShown(): Boolean {
        if (view != null) return true
        val a11y = PhoneA11yService.instance
        val ctx: Context = a11y ?: appContext ?: return false
        val trusted = a11y != null
        val wm = ctx.getSystemService(WindowManager::class.java)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            if (trusted) WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            title = "Phone MCP border"
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            if (!trusted) alpha = 0.8f
        }
        val v = BorderView(ctx)
        return runCatching { wm.addView(v, lp) }.fold(
            onSuccess = { view = v; windowManager = wm; true },
            onFailure = { false },
        )
    }

    private fun removeNow() {
        val v = view ?: return
        v.stop()
        runCatching { windowManager?.removeViewImmediate(v) }
        view = null
        windowManager = null
    }

    @SuppressLint("ViewConstructor")
    private class BorderView(context: Context) : View(context) {
        private val d = resources.displayMetrics.density
        private val orange = 0xFFE8590C.toInt()
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = orange; strokeWidth = 5f * d }
        // A soft band just inside the line, so it reads against both light and dark apps.
        private val soft = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = orange; strokeWidth = 16f * d }
        private val rect = RectF()
        private var flash = 0f // 1 right after an action, decays to 0
        /** Draw the orange frame (Claude used the main screen); false shows only the status pill. */
        var borderOn = false
            set(v) { field = v; invalidate() }
        private var label: String? = null
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6161514.toInt() }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = orange }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 12f * d }
        private val pill = RectF()

        fun setLabel(text: String?) { label = text; invalidate() }

        // ---------- Moving glow ----------
        /** Between calls: the frame turns violet and breathes slowly; while acting, an orange glow runs around it. */
        var thinking = false
            set(v) { field = v; invalidate() }
        private val violet = 0xFF8B5CF6.toInt()
        private val amber = 0xFFFFB020.toInt()
        private val pink = 0xFFFF4F8B.toInt()
        private var phase = 0f // turns of the glow around the frame
        private var breath = 0f
        private var lastFrame = 0L
        private val shaderMatrix = android.graphics.Matrix()
        private var actingShader: android.graphics.Shader? = null
        private var thinkingShader: android.graphics.Shader? = null
        private val ticker = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1_000
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val now = System.nanoTime()
                val dt = if (lastFrame == 0L) 0f else (now - lastFrame) / 1e9f
                lastFrame = now
                phase = (phase + dt / (if (thinking) 5f else 1.8f)) % 1f
                breath = (breath + dt / 1.6f) % 1f
                if (borderOn) invalidate()
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val cx = w / 2f; val cy = h / 2f
            actingShader = android.graphics.SweepGradient(cx, cy,
                intArrayOf(orange, amber, pink, orange, orange), floatArrayOf(0f, 0.12f, 0.24f, 0.4f, 1f))
            thinkingShader = android.graphics.SweepGradient(cx, cy,
                intArrayOf(violet, pink, orange, violet, violet), floatArrayOf(0f, 0.2f, 0.35f, 0.55f, 1f))
        }

        override fun onAttachedToWindow() { super.onAttachedToWindow(); lastFrame = 0L; ticker.start() }
        override fun onDetachedFromWindow() { ticker.cancel(); super.onDetachedFromWindow() }

        // ---------- Claude's cursor ----------
        private val NONE = 0; private val POINTER = 1; private val OPEN = 2; private val CLOSED = 3
        private var mode = NONE
        private var cx = -1f
        private var cy = -1f
        private var ring = -1f
        private var anim: android.animation.Animator? = null
        private val arrowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.FILL }
        private val arrowLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF161514.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.5f * d; strokeJoin = Paint.Join.ROUND }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = orange; style = Paint.Style.STROKE; strokeWidth = 3f * d }
        private val handPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f * d; textAlign = Paint.Align.CENTER }
        private val arrow = android.graphics.Path().apply {
            val k = 1.3f * d
            moveTo(0f, 0f); lineTo(0f, 17f * k); lineTo(4.5f * k, 13f * k); lineTo(7.5f * k, 20f * k)
            lineTo(10f * k, 19f * k); lineTo(7f * k, 12.5f * k); lineTo(13f * k, 12.5f * k); close()
        }

        private fun moveAnim(x: Float, y: Float, ms: Long): ValueAnimator {
            val sx = if (cx < 0) x + 80f * d else cx
            val sy = if (cy < 0) y + 120f * d else cy
            return ValueAnimator.ofFloat(0f, 1f).apply {
                duration = ms
                addUpdateListener { val t = it.animatedValue as Float; cx = sx + (x - sx) * t; cy = sy + (y - sy) * t; invalidate() }
            }
        }

        private fun step(ms: Long, onStart: () -> Unit = {}, update: (Float) -> Unit = {}): ValueAnimator =
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = ms
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationStart(a: android.animation.Animator) { onStart(); invalidate() }
                })
                addUpdateListener { update(it.animatedValue as Float); invalidate() }
            }

        private fun play(vararg parts: android.animation.Animator) {
            anim?.cancel()
            val set = android.animation.AnimatorSet().apply { playSequentially(*parts) }
            set.addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { if (anim === set) { mode = NONE; ring = -1f; cursorGone(); invalidate() } }
            })
            anim = set
            set.start()
        }

        fun tapAt(x: Float, y: Float) {
            mode = POINTER; ring = -1f
            play(moveAnim(x, y, 140), step(220, update = { ring = it }))
        }

        fun holdAt(x: Float, y: Float, ms: Long) {
            mode = OPEN; ring = -1f
            play(moveAnim(x, y, 140), step(ms.coerceIn(100, 5000), onStart = { mode = CLOSED }), step(120, onStart = { mode = OPEN }))
        }

        fun dragAlong(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) {
            mode = OPEN; ring = -1f
            play(moveAnim(x1, y1, 140), step(80, onStart = { mode = CLOSED }),
                step(ms.coerceIn(50, 5000), update = { t -> cx = x1 + (x2 - x1) * t; cy = y1 + (y2 - y1) * t }),
                step(120, onStart = { mode = OPEN }))
        }

        fun clearCursor() {
            anim?.cancel(); anim = null
            mode = NONE; ring = -1f
            cursorGone()
            invalidate()
        }

        private fun drawCursor(canvas: Canvas) {
            if (mode == NONE || cx < 0) return
            if (ring >= 0f) {
                ringPaint.alpha = (255 * (1f - ring)).toInt()
                canvas.drawCircle(cx, cy, (8f + 36f * ring) * d, ringPaint)
                ringPaint.alpha = (160 * (1f - ring)).toInt()
                canvas.drawCircle(cx, cy, (4f + 18f * ring) * d, ringPaint)
            }
            when (mode) {
                POINTER -> {
                    canvas.save(); canvas.translate(cx, cy)
                    canvas.drawPath(arrow, arrowFill); canvas.drawPath(arrow, arrowLine)
                    canvas.restore()
                }
                OPEN, CLOSED -> {
                    val glyph = if (mode == CLOSED) "\u270A" else "\u270B"
                    canvas.drawText(glyph, cx, cy - (handPaint.descent() + handPaint.ascent()) / 2, handPaint)
                }
            }
        }

        fun show() {
            animate().cancel()
            animate().alpha(1f).setDuration(250).start()
        }

        private val decay = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 700
            addUpdateListener { flash = it.animatedValue as Float; invalidate() }
        }

        init {
            alpha = 0f
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        fun wake(acting: Boolean) {
            if (acting) decay.start()
            animate().cancel()
            animate().alpha(1f).setDuration(250).start()
        }

        fun fadeOut(done: () -> Unit) {
            animate().cancel()
            animate().alpha(0f).setDuration(400).withEndAction { borderOn = false; label = null; done() }.start()
        }

        fun stop() { decay.cancel(); animate().cancel(); clearCursor() }

        override fun onDraw(canvas: Canvas) {
            // Follow the screen's own rounded corners where Android reports them.
            val corner = rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() ?: (36f * d)
            val inset = line.strokeWidth / 2f
            rect.set(inset, inset, width - inset, height - inset)
            val r = (corner - inset).coerceAtLeast(0f)
            if (borderOn) {
                val shader = if (thinking) thinkingShader else actingShader
                shaderMatrix.setRotate(phase * 360f, width / 2f, height / 2f)
                shader?.setLocalMatrix(shaderMatrix)
                line.shader = shader; soft.shader = shader
                // Thinking breathes slowly; acting is bright, with a flash on each action.
                val pulse = if (thinking) 0.55f + 0.45f * (0.5f - 0.5f * kotlin.math.cos(breath * 2 * Math.PI.toFloat())) else 1f
                soft.alpha = (255 * pulse * (0.18f + 0.22f * flash)).toInt()
                canvas.drawRoundRect(rect, r, r, soft)
                line.alpha = (255 * pulse * (0.85f + 0.15f * flash)).toInt()
                canvas.drawRoundRect(rect, r, r, line)
            }
            label?.let { drawPill(canvas, it) }
            drawCursor(canvas)
        }

        /** The status pill, in the status bar to the right of the camera cutout, where it hides no app content. */
        private fun drawPill(canvas: Canvas, text: String) {
            val insets = rootWindowInsets
            val barH = insets?.getInsets(android.view.WindowInsets.Type.statusBars())?.top?.takeIf { it > 0 } ?: (28f * d).toInt()
            val cutout = insets?.displayCutout?.boundingRectTop
            val h = (barH - 6f * d).coerceIn(18f * d, 26f * d)
            val pad = 10f * d
            val left = if (cutout != null && !cutout.isEmpty && cutout.right < width * 0.75f) cutout.right + 8f * d else width * 0.5f - 60f * d
            val maxW = (width - 70f * d - left).coerceAtLeast(80f * d)
            val dot = 3f * d
            var shown = text
            while (shown.length > 4 && textPaint.measureText(shown) + pad * 2 + dot * 4 > maxW) shown = shown.dropLast(2).trimEnd() + "…"
            val w = textPaint.measureText(shown) + pad * 2 + dot * 4
            val top = (barH - h) / 2f
            pill.set(left, top, left + w, top + h)
            canvas.drawRoundRect(pill, h / 2, h / 2, pillPaint)
            canvas.drawCircle(left + pad + dot, top + h / 2, dot, dotPaint)
            val baseline = top + h / 2 - (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(shown, left + pad + dot * 4, baseline, textPaint)
        }
    }
}
