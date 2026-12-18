package dev.phonemcp.border

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.Handler
import android.os.Looper
import android.view.RoundedCorner
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import dev.phonemcp.a11y.PhoneA11yService

/**
 * The glowing orange frame around the screen while Claude is using the phone.
 *
 * Every tool that looks at or acts on the main screen calls [pulse]. The frame fades in, shimmers
 * while Claude keeps working, flashes brighter on each action, and fades out [LINGER_MS] after the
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
            view?.wake(acting)
            main.removeCallbacks(fadeOut)
            main.postDelayed(fadeOut, LINGER_MS)
        }
    }

    /** Hide straight away (pause, stop, or the setting turned off). */
    fun hide() = main.post {
        main.removeCallbacks(fadeOut)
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
        private val colors = intArrayOf(
            0xFFE8551A.toInt(), 0xFFFF7A2F.toInt(), 0xFFFFA25C.toInt(), 0xFFFFD6A8.toInt(),
            0xFFFFA25C.toInt(), 0xFFFF7A2F.toInt(), 0xFFE8551A.toInt(), 0xFFFF7A2F.toInt(), 0xFFE8551A.toInt(),
        )
        // Outer glow, soft glow, then the crisp line.
        private val layers = listOf(
            Triple(Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }, 22f * d, 0.10f),
            Triple(Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }, 12f * d, 0.22f),
            Triple(Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }, 4.5f * d, 1f),
        )
        private val rect = RectF()
        private val matrix = Matrix()
        private var gradient: SweepGradient? = null
        private var angle = 0f
        private var flash = 0f // extra brightness right after an action, decays to 0

        private val spin = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 4_000
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                angle = it.animatedValue as Float
                flash = (flash - 0.025f).coerceAtLeast(0f)
                invalidate()
            }
        }

        init {
            alpha = 0f
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        fun wake(acting: Boolean) {
            if (acting) flash = 1f
            animate().cancel()
            animate().alpha(1f).setDuration(350).start()
            if (!spin.isStarted) spin.start()
        }

        fun fadeOut(done: () -> Unit) {
            animate().cancel()
            animate().alpha(0f).setDuration(600).withEndAction(done).start()
        }

        fun stop() { spin.cancel(); animate().cancel() }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            gradient = SweepGradient(w / 2f, h / 2f, colors, null)
            layers.forEach { it.first.shader = gradient }
        }

        override fun onDraw(canvas: Canvas) {
            val g = gradient ?: return
            matrix.setRotate(angle, width / 2f, height / 2f)
            g.setLocalMatrix(matrix)
            // Follow the screen's own rounded corners where Android reports them.
            val corner = rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() ?: (36f * d)
            for ((paint, width, baseAlpha) in layers) {
                paint.strokeWidth = width
                val boost = if (baseAlpha < 1f) 1f + flash * 1.6f else 1f
                paint.alpha = (255 * (baseAlpha * boost).coerceAtMost(1f)).toInt()
                // The line sits along the very edge; glows spread inward from it.
                val inset = layers.last().second / 2f
                rect.set(inset, inset, this.width - inset, height - inset)
                val r = (corner - inset).coerceAtLeast(0f)
                canvas.drawRoundRect(rect, r, r, paint)
            }
            if (flash > 0f) {
                // A brief white-hot sheen on the line after each action.
                val p = layers.last().first
                val keep = p.alpha
                p.color = Color.WHITE
                p.alpha = (110 * flash).toInt()
                p.shader = null
                val inset = layers.last().second / 2f
                rect.set(inset, inset, width - inset, height - inset)
                val r = (corner - inset).coerceAtLeast(0f)
                canvas.drawRoundRect(rect, r, r, p)
                p.shader = g
                p.alpha = keep
            }
        }
    }
}
