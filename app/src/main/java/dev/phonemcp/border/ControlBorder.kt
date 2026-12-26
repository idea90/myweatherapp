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
 * The glowing frame around the screen while Claude is using the phone, in the wallpaper colours.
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

    /** Who is using the phone, on the label and the cursor: Claude, or a connected app. */
    @Volatile var who = "Claude"
    private val toThinking = Runnable {
        view?.thinking = true
        if (statusEnabled) view?.setLabel("$who is thinking…")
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

    /** The context the overlay was added through: when the accessibility service restarts, its windows go with it. */
    private var host: Context? = null

    private fun ensureShown(): Boolean {
        val a11y = PhoneA11yService.instance
        if (view != null) {
            // Still on screen, and through the service that is running now: keep it. Otherwise add it again.
            if (view?.isAttachedToWindow == true && host === (a11y ?: appContext)) return true
            removeNow()
        }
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
            onSuccess = { view = v; windowManager = wm; host = ctx; true },
            onFailure = { false },
        )
    }

    private fun removeNow() {
        val v = view ?: return
        v.stop()
        runCatching { windowManager?.removeViewImmediate(v) }
        view = null
        windowManager = null
        host = null
    }

    /**
     * The overlay: frame, status label and cursor. Every animation runs on its own clock (frame callbacks
     * and the system time), not on Android's animators, so it still moves when the phone's animation
     * scale is turned down or off in developer options.
     */
    @SuppressLint("ViewConstructor")
    private class BorderView(context: Context) : View(context) {
        private val d = resources.displayMetrics.density
        // Wallpaper colours (Material You), so the frame, label and cursor match the phone's theme.
        private fun sys(id: Int, fallback: Long) = runCatching { context.getColor(id) }.getOrDefault(fallback.toInt())
        private val accent = sys(android.R.color.system_accent1_200, 0xFFD0BCFF)
        private val accentLight = sys(android.R.color.system_accent1_100, 0xFFEADDFF)
        private val accentDeep = sys(android.R.color.system_accent1_400, 0xFF9A82DB)
        private val onAccent = sys(android.R.color.system_accent1_900, 0xFF21005D)
        private val tertiary = sys(android.R.color.system_accent3_200, 0xFFEFB8C8)
        private val tertiaryLight = sys(android.R.color.system_accent3_100, 0xFFFFD8E4)
        private val secondary = sys(android.R.color.system_accent2_200, 0xFFCCC2DC)
        private val surfaceDark = sys(android.R.color.system_neutral1_900, 0xFF1C1B1F)
        private val surfacePill = sys(android.R.color.system_neutral1_800, 0xFF313033)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 8f * d }
        // Soft bands inside the line, so the frame glows against both light and dark apps.
        private val soft = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 26f * d }
        private val haze = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 56f * d }
        private val rect = RectF()
        private val now get() = android.os.SystemClock.uptimeMillis()

        /** Draw the frame (Claude used the main screen); false shows only the status label. */
        var borderOn = false
            set(v) { field = v; invalidate() }
        /** Between calls: the tertiary colours, breathing slowly. While acting: a bright glow in the accent colour runs around. */
        var thinking = false
            set(v) { field = v; invalidate() }
        private var flashAt = 0L
        private var phase = 0f
        private var lastFrame = 0L

        private val shaderMatrix = android.graphics.Matrix()
        private var actingShader: android.graphics.Shader? = null
        private var thinkingShader: android.graphics.Shader? = null

        init {
            alpha = 0f
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val cx = w / 2f; val cy = h / 2f
            actingShader = android.graphics.SweepGradient(cx, cy,
                intArrayOf(accent, accentLight, 0xFFFFFFFF.toInt(), tertiary, accentDeep, accent), floatArrayOf(0f, 0.08f, 0.14f, 0.24f, 0.5f, 1f))
            thinkingShader = android.graphics.SweepGradient(cx, cy,
                intArrayOf(tertiary, secondary, tertiaryLight, accent, tertiary, tertiary), floatArrayOf(0f, 0.15f, 0.25f, 0.4f, 0.6f, 1f))
        }

        fun wake(acting: Boolean) {
            if (acting) flashAt = now
            show()
        }

        fun show() {
            animate().cancel()
            if (alpha < 1f) animate().alpha(1f).setDuration(200).start()
            invalidate()
        }

        fun fadeOut(done: () -> Unit) {
            animate().cancel()
            animate().alpha(0f).setDuration(400).withEndAction { borderOn = false; label = null; done() }.start()
        }

        fun stop() { animate().cancel(); clearCursor() }

        // ---------- status label ----------
        private var label: String? = null
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (surfacePill and 0x00FFFFFF) or 0xF2000000.toInt() }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 12f * d }
        private val pill = RectF()

        fun setLabel(text: String?) { label = text; invalidate() }

        // ---------- cursor ----------
        private enum class Mode { POINTER, OPEN, CLOSED }
        private class Frame(val x: Float, val y: Float, val mode: Mode, val ring: Float)
        /** Where the cursor is [t] ms into its current move; null when the move is over. */
        private var timeline: ((Long) -> Frame?)? = null
        private var timelineStart = 0L
        private var cx = -1f
        private var cy = -1f
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d }
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000; style = Paint.Style.FILL }
        private val tagText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * d; isFakeBoldText = true }
        private val shapePath = android.graphics.Path()
        private val shapeRect = RectF()
        private val radii = FloatArray(8)
        /** A hand, as in Material Symbols' pan tool, on a 24-unit grid. */
        private val hand: android.graphics.Path? = runCatching {
            androidx.core.graphics.PathParser.createPathFromPathData(
                "M8 11V6.5a1.5 1.5 0 0 1 3 0V11h.5V5a1.5 1.5 0 0 1 3 0v6h.5V7a1.5 1.5 0 0 1 3 0v8a6 6 0 0 1-6 6h-1a6 6 0 0 1-5-2.7L3.6 14a1.5 1.5 0 0 1 2.5-1.6L8 15Z")
        }.getOrNull()

        private fun ease(t: Float) = 1f - (1f - t) * (1f - t)

        private fun start(f: (Long) -> Frame?) {
            timeline = f
            timelineStart = now
            invalidate()
        }

        /** From where the cursor was (or just below and right of the target, the first time). */
        private fun from(x: Float, y: Float): Pair<Float, Float> = if (cx < 0) (x + 80f * d) to (y + 120f * d) else cx to cy

        fun tapAt(x: Float, y: Float) {
            val (sx, sy) = from(x, y)
            val move = 160L; val ripple = 360L
            start { t ->
                when {
                    t < move -> { val e = ease(t / move.toFloat()); Frame(sx + (x - sx) * e, sy + (y - sy) * e, Mode.POINTER, -1f) }
                    t < move + ripple -> Frame(x, y, Mode.POINTER, (t - move) / ripple.toFloat())
                    t < move + ripple + 250 -> Frame(x, y, Mode.POINTER, -1f)
                    else -> null
                }
            }
        }

        fun holdAt(x: Float, y: Float, ms: Long) {
            val (sx, sy) = from(x, y)
            val move = 160L; val hold = ms.coerceIn(100, 5000)
            start { t ->
                when {
                    t < move -> { val e = ease(t / move.toFloat()); Frame(sx + (x - sx) * e, sy + (y - sy) * e, Mode.OPEN, -1f) }
                    t < move + hold -> Frame(x, y, Mode.CLOSED, ((t - move) % 600) / 600f)
                    t < move + hold + 300 -> Frame(x, y, Mode.OPEN, -1f)
                    else -> null
                }
            }
        }

        fun dragAlong(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) {
            val (sx, sy) = from(x1, y1)
            val move = 160L; val grab = 90L; val drag = ms.coerceIn(50, 5000)
            start { t ->
                when {
                    t < move -> { val e = ease(t / move.toFloat()); Frame(sx + (x1 - sx) * e, sy + (y1 - sy) * e, Mode.OPEN, -1f) }
                    t < move + grab -> Frame(x1, y1, Mode.CLOSED, -1f)
                    t < move + grab + drag -> { val e = (t - move - grab) / drag.toFloat(); Frame(x1 + (x2 - x1) * e, y1 + (y2 - y1) * e, Mode.CLOSED, -1f) }
                    t < move + grab + drag + 300 -> Frame(x2, y2, Mode.OPEN, -1f)
                    else -> null
                }
            }
        }

        fun clearCursor() {
            timeline = null
            cursorGone()
            invalidate()
        }

        /**
         * Material 3 Expressive cursor: a teardrop pointer in the wallpaper colour with a "Claude" tag.
         * On a tap it squeezes into a circle and sends out a ripple; to drag it becomes a rounded
         * square holding a hand.
         */
        private fun drawCursor(canvas: Canvas): Boolean {
            val tl = timeline ?: return false
            val f = tl(now - timelineStart)
            if (f == null) { timeline = null; cursorGone(); return false }
            cx = f.x; cy = f.y
            if (f.ring >= 0f) {
                val k = 1f - f.ring
                fill.color = accent; fill.alpha = (90 * k).toInt()
                canvas.drawCircle(cx, cy, (8f + 40f * f.ring) * d, fill)
                ringPaint.color = accent; ringPaint.alpha = (255 * k).toInt()
                canvas.drawCircle(cx, cy, (8f + 40f * f.ring) * d, ringPaint)
            }
            fill.alpha = 255
            edge.color = surfaceDark
            when (f.mode) {
                Mode.POINTER -> {
                    // Squeeze: down to 62% and round at the middle of the ripple, then spring back.
                    val squish = if (f.ring >= 0f) kotlin.math.sin(Math.PI.toFloat() * (f.ring * 2f).coerceAtMost(1f)) else 0f
                    val size = 22f * d * (1f - 0.38f * squish)
                    val tip = 2f * d + (size / 2f - 2f * d) * squish
                    radii.fill(size / 2f); radii[0] = tip; radii[1] = tip
                    shapeRect.set(cx, cy, cx + size, cy + size)
                    shapePath.reset(); shapePath.addRoundRect(shapeRect, radii, android.graphics.Path.Direction.CW)
                    canvas.save(); canvas.translate(1.5f * d, 2.5f * d); canvas.drawPath(shapePath, shadow); canvas.restore()
                    fill.color = accent
                    canvas.drawPath(shapePath, fill); canvas.drawPath(shapePath, edge)
                    drawTag(canvas, cx + 24f * d, cy + 22f * d)
                }
                Mode.OPEN, Mode.CLOSED -> {
                    val size = (if (f.mode == Mode.CLOSED) 38f else 42f) * d
                    shapeRect.set(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2)
                    val r = size * 0.32f
                    canvas.save(); canvas.translate(1.5f * d, 3f * d); canvas.drawRoundRect(shapeRect, r, r, shadow); canvas.restore()
                    fill.color = accent
                    canvas.drawRoundRect(shapeRect, r, r, fill); canvas.drawRoundRect(shapeRect, r, r, edge)
                    hand?.let {
                        val s2 = size * 0.62f / 24f
                        canvas.save(); canvas.translate(cx - 12f * s2, cy - 12f * s2); canvas.scale(s2, s2)
                        fill.color = onAccent; canvas.drawPath(it, fill)
                        canvas.restore()
                    }
                    drawTag(canvas, cx + size / 2 + 2f * d, cy + size / 2 - 6f * d)
                }
            }
            return true
        }

        private fun drawTag(canvas: Canvas, x: Float, y: Float) {
            val text = who
            val h = 20f * d; val w = tagText.measureText(text) + 16f * d
            shapeRect.set(x, y, x + w, y + h)
            radii.fill(h / 2); radii[0] = 3f * d; radii[1] = 3f * d
            shapePath.reset(); shapePath.addRoundRect(shapeRect, radii, android.graphics.Path.Direction.CW)
            fill.color = accent; canvas.drawPath(shapePath, fill)
            tagText.color = onAccent
            canvas.drawText(text, x + 8f * d, y + h / 2 - (tagText.descent() + tagText.ascent()) / 2, tagText)
        }

        // ---------- drawing ----------
        override fun onDraw(canvas: Canvas) {
            val t = now
            val dt = if (lastFrame == 0L) 0f else ((t - lastFrame).coerceAtMost(100)) / 1000f
            lastFrame = t
            phase = (phase + dt / (if (thinking) 4f else 1.4f)) % 1f
            var animating = false
            if (borderOn) {
                // Follow the screen's own rounded corners where Android reports them.
                val corner = rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() ?: (36f * d)
                val inset = line.strokeWidth / 2f
                rect.set(inset, inset, width - inset, height - inset)
                val r = (corner - inset).coerceAtLeast(0f)
                val shader = if (thinking) thinkingShader else actingShader
                shaderMatrix.setRotate(phase * 360f, width / 2f, height / 2f)
                shader?.setLocalMatrix(shaderMatrix)
                line.shader = shader; soft.shader = shader; haze.shader = shader
                val flash = (1f - (t - flashAt) / 700f).coerceIn(0f, 1f)
                // Thinking breathes slowly between dim and bright; acting stays bright and flashes on each action.
                val pulse = if (thinking) 0.35f + 0.65f * (0.5f - 0.5f * kotlin.math.cos(t / 1800f * 2f * Math.PI.toFloat())) else 1f
                haze.alpha = (255 * pulse * (0.12f + 0.18f * flash)).toInt()
                canvas.drawRoundRect(rect, r, r, haze)
                soft.alpha = (255 * pulse * (0.38f + 0.3f * flash)).toInt()
                canvas.drawRoundRect(rect, r, r, soft)
                line.alpha = (255 * pulse.coerceAtLeast(0.6f)).toInt()
                canvas.drawRoundRect(rect, r, r, line)
                animating = true
            }
            label?.let { drawPill(canvas, it) }
            if (drawCursor(canvas)) animating = true
            if (animating) postInvalidateOnAnimation() else lastFrame = 0L
        }

        /** The status label, in the status bar to the right of the camera cutout, where it hides no app content. */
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
            // Thinking: a little shape that turns and changes form, like Material's loading indicator.
            dotPaint.color = if (thinking) tertiary else accent
            val dcx = left + pad + dot; val dcy = top + h / 2
            if (thinking) {
                val t = (now % 1400L) / 1400f
                val r = dot * 1.5f
                val corner = r * (0.25f + 0.75f * (0.5f + 0.5f * kotlin.math.cos(t * 2f * Math.PI.toFloat())))
                canvas.save(); canvas.rotate(t * 360f, dcx, dcy)
                shapeRect.set(dcx - r, dcy - r, dcx + r, dcy + r)
                canvas.drawRoundRect(shapeRect, corner, corner, dotPaint)
                canvas.restore()
                postInvalidateOnAnimation()
            } else canvas.drawCircle(dcx, dcy, dot * 1.3f, dotPaint)
            val baseline = top + h / 2 - (textPaint.descent() + textPaint.ascent()) / 2
            canvas.drawText(shown, left + pad + dot * 4, baseline, textPaint)
        }
    }
}
