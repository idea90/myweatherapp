package dev.phonemcp.agent

import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.phonemcp.a11y.PhoneA11yService
import dev.phonemcp.policy.ApprovalRequest
import dev.phonemcp.policy.Approvals
import dev.phonemcp.policy.Decision
import dev.phonemcp.ui.PhoneMcpTheme
import dev.phonemcp.ui.pressShape
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

/**
 * The agents window: a floating window on the main screen that shows each sub-agent's screen live.
 *
 * Up to four panes, split by bars. Any pane can be hidden: its agent keeps working and shows as a
 * chip with its status at the top; tap the chip to bring it back. The window can be small, big (with a
 * box to message the agents) or folded to just its bar, and it moves by dragging its bar. Approval
 * requests from an agent show inside its pane.
 *
 * It is the user's window: Claude's taps on the main screen are refused inside it, screenshots show
 * it as a grey box, and it is left out of the UI tree (see PhoneDevice.floating).
 */
object AgentWindow {
    enum class Size { MINI, SMALL, BIG }

    private val main = Handler(Looper.getMainLooper())
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    private var lp: WindowManager.LayoutParams? = null
    private var wm: WindowManager? = null
    /** The accessibility service the window was added through; when it restarts, the window goes with it. */
    private var host: PhoneA11yService? = null
    private var rotation: android.content.ComponentCallbacks? = null

    val size = MutableStateFlow(Size.SMALL)

    /** Where the window is on the main screen (screen pixels), or null when it isn't showing. */
    @Volatile var bounds: Rect? = null
        private set

    /** Shows the window while there are agents, removes it when there are none. */
    fun sync(anyAgents: Boolean) = main.post { if (anyAgents) ensureShown() else remove() }

    /** The accessibility service connected or went away: put the window back if agents are still working. */
    fun serviceChanged() = main.post {
        val svc = PhoneA11yService.instance
        if (view != null && (svc == null || svc !== host)) forget()
        if (svc != null && AgentHub.count > 0) ensureShown()
    }

    private fun ensureShown() {
        val svc = PhoneA11yService.instance ?: return
        if (view != null) {
            if (host === svc && view?.isAttachedToWindow == true) return
            // The service restarted (or Android dropped the window): the old window is gone, add it again.
            forget()
        }
        val w = svc.getSystemService(WindowManager::class.java)
        val o = OverlayOwner().also { it.start() }
        val v = ComposeView(svc).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setContent { PhoneMcpTheme { AgentsPanel() } }
        }
        val p = WindowManager.LayoutParams(
            0, 0, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flagsFor(size.value), PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "Phone MCP agents"
        }
        place(p, size.value, svc.resources.displayMetrics, first = true)
        runCatching { w.addView(v, p) }.onSuccess {
            view = v; owner = o; lp = p; wm = w; host = svc
            updateBounds()
            // Turning the phone changes the screen's size: keep the window on screen, and keep the area where
            // Claude's taps are refused where the window really is.
            val cb = object : android.content.ComponentCallbacks {
                override fun onConfigurationChanged(c: android.content.res.Configuration) { main.post { refit() } }
                @Deprecated("Deprecated in Java") override fun onLowMemory() {}
            }
            svc.registerComponentCallbacks(cb)
            rotation = cb
        }.onFailure { o.stop() }
    }

    private fun refit() {
        val v = view ?: return
        val p = lp ?: return
        place(p, size.value, v.resources.displayMetrics, first = true)
        runCatching { wm?.updateViewLayout(v, p) }
        updateBounds()
        AgentHub.windowChanged()
    }

    private fun remove() {
        val v = view ?: return
        runCatching { wm?.removeViewImmediate(v) }
        forget()
        // The next agents start with the small window: the big one takes the keyboard from the user's app.
        size.value = Size.SMALL
    }

    /** Drops the window's state (after it was removed, or after it vanished with the service). */
    private fun forget() {
        view?.let { v -> if (v.isAttachedToWindow) runCatching { wm?.removeViewImmediate(v) } }
        rotation?.let { cb -> runCatching { host?.unregisterComponentCallbacks(cb) } }
        owner?.stop()
        view = null; owner = null; lp = null; wm = null; host = null; rotation = null
        bounds = null
    }

    private fun flagsFor(s: Size): Int {
        var f = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        // Only the big window has the message box, so only it takes the keyboard.
        if (s != Size.BIG) f = f or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        return f
    }

    private fun place(p: WindowManager.LayoutParams, s: Size, dm: android.util.DisplayMetrics, first: Boolean = false) {
        val sw = dm.widthPixels; val sh = dm.heightPixels; val d = dm.density
        val margin = (10 * d).roundToInt()
        when (s) {
            Size.BIG -> { p.width = sw - margin * 2; p.height = (sh * 0.86f).roundToInt(); p.x = margin; p.y = (40 * d).roundToInt() }
            Size.SMALL -> {
                p.width = (sw * 0.64f).roundToInt(); p.height = (sh * 0.52f).roundToInt()
                if (first || p.x + p.width > sw || p.y + p.height > sh) { p.x = sw - p.width - margin; p.y = (sh * 0.36f).roundToInt() }
            }
            Size.MINI -> {
                p.width = (sw * 0.72f).roundToInt(); p.height = (120 * d).roundToInt()
                p.x = p.x.coerceIn(0, (sw - p.width).coerceAtLeast(0)); p.y = p.y.coerceIn(0, (sh - p.height).coerceAtLeast(0))
            }
        }
    }

    fun setSize(s: Size) = main.post {
        size.value = s
        val v = view ?: return@post
        val p = lp ?: return@post
        p.flags = flagsFor(s)
        place(p, s, v.resources.displayMetrics)
        runCatching { wm?.updateViewLayout(v, p) }
        updateBounds()
        AgentHub.windowChanged()
    }

    fun moveBy(dx: Float, dy: Float) {
        val v = view ?: return
        val p = lp ?: return
        val dm = v.resources.displayMetrics
        p.x = (p.x + dx.roundToInt()).coerceIn(0, (dm.widthPixels - p.width).coerceAtLeast(0))
        p.y = (p.y + dy.roundToInt()).coerceIn(0, (dm.heightPixels - p.height).coerceAtLeast(0))
        runCatching { wm?.updateViewLayout(v, p) }
        updateBounds()
    }

    private fun updateBounds() {
        val p = lp ?: return
        bounds = Rect(p.x, p.y, p.x + p.width, p.y + p.height)
    }

    private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        fun start() {
            saved.performAttach()
            saved.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
        }
        fun stop() { registry.currentState = Lifecycle.State.DESTROYED }
    }
}

// ---------- UI ----------

/** A colour for each agent, spread around the colour wheel from the wallpaper's accent. */
@Composable
private fun agentColor(index: Int): Pair<Color, Color> {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(MaterialTheme.colorScheme.primary.toArgb(), hsv)
    val hue = (hsv[0] + index * 85f) % 360f
    return Color.hsl(hue, 0.7f, 0.74f) to Color.hsl(hue, 0.6f, 0.14f)
}

private val Bounce = spring<Dp>(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow)

@Composable
private fun AgentsPanel() {
    val agents by AgentHub.ui.collectAsState()
    val size by AgentWindow.size.collectAsState()
    val approvals by Approvals.requests.collectAsState()
    val cs = MaterialTheme.colorScheme
    var focus by remember { mutableStateOf<String?>(null) }
    val radius by animateDpAsState(if (size == AgentWindow.Size.BIG) 34.dp else 28.dp, Bounce, label = "r")

    Box(Modifier.fillMaxSize()) {
        Glow(radius, agents.map { agentColor(it.index).first }, moving = agents.any { it.status != null })
        Column(Modifier.fillMaxSize().padding(5.dp).clip(RoundedCornerShape(radius)).background(cs.surfaceContainerLow)) {
            TitleBar(agents, size)
            val visible = if (size == AgentWindow.Size.MINI) emptyList() else agents.filter { !it.hidden }
            val chips = if (size == AgentWindow.Size.MINI) agents else agents.filter { it.hidden }
            if (chips.isNotEmpty()) ChipRow(chips, approvals, size == AgentWindow.Size.BIG)
            if (size != AgentWindow.Size.MINI) {
                if (visible.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                        Text("All agents are working in the background. Tap one above to watch it.",
                            style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    }
                } else visible.forEachIndexed { i, a ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(14.dp).background(cs.surfaceContainer), contentAlignment = Alignment.Center) {
                        Box(Modifier.width(36.dp).height(4.dp).clip(CircleShape).background(cs.onSurfaceVariant))
                    }
                    Pane(a, approvals.filter { it.agent.equals(a.name, ignoreCase = true) }, focus == a.name,
                        onFocus = { focus = if (focus == a.name) null else a.name })
                }
                if (size == AgentWindow.Size.BIG) Composer(agents)
            }
        }
    }
}

/** The moving glow around the window, in the agents' colours: it shows the window is Claude's. */
@Composable
private fun Glow(radius: Dp, colors: List<Color>, moving: Boolean) {
    // Turns while an agent is acting, holds still between steps (a still glow costs nothing to draw).
    val spin = if (moving) {
        val turning by rememberInfiniteTransition(label = "glow").animateFloat(0f, 360f, infiniteRepeatable(tween(4000, easing = LinearEasing), RepeatMode.Restart), label = "spin")
        turning
    } else 0f
    val cs = MaterialTheme.colorScheme
    val stops = (if (colors.isEmpty()) listOf(cs.primary, cs.tertiary) else colors).let { it + it.first() }
    Canvas(Modifier.fillMaxSize()) {
        val r = radius.toPx() + 5.dp.toPx()
        val outer = RoundRect(0f, 0f, size.width, size.height, CornerRadius(r))
        val w = 5.dp.toPx()
        val inner = RoundRect(w, w, size.width - w, size.height - w, CornerRadius(r - w))
        val ring = Path().apply { fillType = PathFillType.EvenOdd; addRoundRect(outer); addRoundRect(inner) }
        clipPath(ring) {
            rotate(spin) {
                val big = maxOf(size.width, size.height) * 1.5f
                drawRect(Brush.sweepGradient(stops, center), topLeft = Offset(center.x - big, center.y - big), size = Size(big * 2, big * 2))
            }
        }
    }
}

@Composable
private fun TitleBar(agents: List<AgentHub.AgentUi>, size: AgentWindow.Size) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(48.dp).background(cs.surfaceContainerHigh)
            .pointerInput(Unit) { detectDragGestures { change, drag -> change.consume(); AgentWindow.moveBy(drag.x, drag.y) } }
            .padding(start = 14.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        agents.forEach { a ->
            Box(Modifier.offset(x = (-5 * a.index).dp).size(16.dp).clip(agentShape(a.index)).background(agentColor(a.index).first))
        }
        Spacer(Modifier.width(6.dp))
        val shown = agents.count { !it.hidden }
        Text(if (size == AgentWindow.Size.MINI) "${agents.size} agents" else "${agents.size} agents · $shown shown",
            style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f))
        RoundButton(if (size == AgentWindow.Size.MINI) "Show" else "Fold", cs.surfaceContainerHighest, cs.onSurface) {
            AgentWindow.setSize(if (size == AgentWindow.Size.MINI) AgentWindow.Size.SMALL else AgentWindow.Size.MINI)
        }
        Spacer(Modifier.width(4.dp))
        if (size != AgentWindow.Size.MINI) RoundButton(if (size == AgentWindow.Size.BIG) "Smaller" else "Bigger", cs.primaryContainer, cs.onPrimaryContainer) {
            AgentWindow.setSize(if (size == AgentWindow.Size.BIG) AgentWindow.Size.SMALL else AgentWindow.Size.BIG)
        }
    }
}

private fun agentShape(index: Int) = when (index % 4) {
    0 -> CircleShape
    1 -> RoundedCornerShape(30)
    2 -> RoundedCornerShape(50, 50, 50, 12)
    else -> RoundedCornerShape(40, 60, 40, 60)
}

@Composable
private fun RoundButton(label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier.height(36.dp).clip(pressShape(source, 18.dp, 8.dp)).background(bg).clickable(source, null, onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = MaterialTheme.typography.labelMedium, color = fg) }
}

/** Agents working in the background, as chips: tap one to show its pane again. */
@Composable
private fun ChipRow(chips: List<AgentHub.AgentUi>, approvals: List<ApprovalRequest>, wide: Boolean) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().background(cs.surfaceContainer).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        chips.forEach { a ->
            val (color, ink) = agentColor(a.index)
            val needs = approvals.any { it.agent.equals(a.name, ignoreCase = true) }
            val source = remember { MutableInteractionSource() }
            val shape = pressShape(source, 20.dp, 10.dp)
            Row(
                Modifier.height(40.dp).widthIn(max = if (wide) 240.dp else 150.dp).clip(shape)
                    .border(2.dp, if (needs) cs.tertiary else Color.Transparent, shape).background(cs.surfaceContainerHighest)
                    .clickable(source, null) {
                        AgentHub.setHidden(a.name, false)
                        if (AgentWindow.size.value == AgentWindow.Size.MINI) AgentWindow.setSize(AgentWindow.Size.SMALL)
                    }.padding(start = 6.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(26.dp).clip(agentShape(a.index)).background(color), contentAlignment = Alignment.Center) {
                    if (a.status != null) Spinner(ink, 11.dp)
                }
                Spacer(Modifier.width(8.dp))
                val line = when { needs -> "${a.name} · needs you"; wide -> "${a.name} · ${a.status ?: "thinking"}"; else -> a.name }
                Text(line, style = MaterialTheme.typography.labelMedium, color = cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Material's loading indicator, small: a shape that turns and changes form. */
@Composable
private fun Spinner(color: Color, size: Dp) {
    val t by rememberInfiniteTransition(label = "spin").animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "t")
    Canvas(Modifier.size(size)) {
        val r = this.size.minDimension / 2
        val corner = r * (0.25f + 0.75f * (0.5f + 0.5f * kotlin.math.cos(t * 2f * Math.PI.toFloat())))
        rotate(t * 360f) { drawRoundRect(color, cornerRadius = CornerRadius(corner)) }
    }
}

@Composable
private fun ColumnScope.Pane(a: AgentHub.AgentUi, approvals: List<ApprovalRequest>, focused: Boolean, onFocus: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val (color, ink) = agentColor(a.index)
    Column(Modifier.weight(if (focused) 2f else 1f).fillMaxWidth().padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(36.dp)) {
            Box(
                Modifier.height(24.dp).clip(RoundedCornerShape(12.dp, 12.dp, 12.dp, 3.dp)).background(color).clickable(onClick = onFocus).padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) { Text(a.name, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold), color = ink) }
            Spacer(Modifier.width(8.dp))
            Text(a.status ?: "Thinking", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            RoundButton("Hide", cs.surfaceContainerHighest, cs.onSurface) { AgentHub.setHidden(a.name, true) }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Screen(a, color)
            approvals.firstOrNull()?.let { ApprovalCard(it, Modifier.align(Alignment.BottomCenter)) }
        }
    }
}

/** The agent's screen, live, with its cursor drawn where it last acted. */
@Composable
private fun Screen(a: AgentHub.AgentUi, color: Color) {
    val cs = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val ratio = AgentHub.WIDTH / AgentHub.HEIGHT.toFloat()
        val w = minOf(maxWidth, maxHeight * ratio); val h = w / ratio
        Box(Modifier.size(w, h).clip(RoundedCornerShape(14.dp)).background(cs.surfaceContainerHighest)) {
            a.preview?.let { bmp ->
                val img = remember(bmp) { bmp.asImageBitmap() }
                Image(img, contentDescription = "${a.name}'s screen", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
            Cursor(a.cursor, color)
        }
    }
}

@Composable
private fun Cursor(c: AgentHub.Cursor?, color: Color) {
    if (c == null) return
    var now by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(c.at) { while (SystemClock.uptimeMillis() - c.at < 1200) { now = SystemClock.uptimeMillis(); delay(32) } ; now = SystemClock.uptimeMillis() }
    val edge = MaterialTheme.colorScheme.surfaceContainerLowest
    Canvas(Modifier.fillMaxSize()) {
        val t = (now - c.at).coerceAtLeast(0)
        val k = if (c.kind == AgentHub.CursorKind.DRAG) (t / 600f).coerceIn(0f, 1f) else 1f
        val x = (c.x + (c.x2 - c.x) * k) * size.width
        val y = (c.y + (c.y2 - c.y) * k) * size.height
        if (c.kind == AgentHub.CursorKind.TAP && t < 700) {
            val p = t / 700f
            drawCircle(color.copy(alpha = 0.35f * (1 - p)), radius = (6 + 26 * p).dp.toPx(), center = Offset(x, y))
            drawCircle(color.copy(alpha = 1 - p), radius = (6 + 26 * p).dp.toPx(), center = Offset(x, y), style = Stroke(2.dp.toPx()))
        }
        val grab = c.kind != AgentHub.CursorKind.TAP && t < 900
        val s = (if (grab) 22 else 15).dp.toPx()
        if (grab) {
            drawRoundRect(color, topLeft = Offset(x - s / 2, y - s / 2), size = Size(s, s), cornerRadius = CornerRadius(s * 0.32f))
            drawRoundRect(edge, topLeft = Offset(x - s / 2, y - s / 2), size = Size(s, s), cornerRadius = CornerRadius(s * 0.32f), style = Stroke(2.dp.toPx()))
        } else {
            val tip = Path().apply {
                addRoundRect(RoundRect(x, y, x + s, y + s, topLeftCornerRadius = CornerRadius(2.dp.toPx()),
                    topRightCornerRadius = CornerRadius(s / 2), bottomRightCornerRadius = CornerRadius(s / 2), bottomLeftCornerRadius = CornerRadius(s / 2)))
            }
            drawPath(tip, color)
            drawPath(tip, edge, style = Stroke(2.dp.toPx()))
        }
    }
}

/** An approval request from this agent: the user can answer it right here. */
@Composable
private fun ApprovalCard(r: ApprovalRequest, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier.padding(6.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(cs.surfaceContainerHighest).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("${r.agent ?: "Claude"} asks: ${r.title}", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Answer("Allow", cs.primary, cs.onPrimary, Modifier.weight(1f)) { Approvals.decide(r.id, Decision.ALLOW_ONCE) }
            Answer("Deny", cs.surfaceContainer, cs.onSurface, Modifier.weight(1f)) { Approvals.decide(r.id, Decision.DENY) }
        }
    }
}

@Composable
private fun Answer(label: String, bg: Color, fg: Color, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.height(44.dp).clip(pressShape(source, 22.dp, 10.dp)).background(bg).clickable(source, null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = MaterialTheme.typography.labelLarge, color = fg) }
}

/** The big window's message box: the message reaches the agent with its next tool result. */
@Composable
private fun Composer(agents: List<AgentHub.AgentUi>) {
    val cs = MaterialTheme.colorScheme
    var target by remember { mutableStateOf<String?>(null) }
    var text by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf<String?>(null) }
    // The agent picked here stopped: send to all again, not to no one.
    if (target != null && agents.none { it.name == target }) target = null
    Column(Modifier.fillMaxWidth().background(cs.surfaceContainer).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (listOf<String?>(null) + agents.map { it.name }).forEach { n ->
                val on = n == target
                val r by animateDpAsState(if (on) 10.dp else 16.dp, Bounce, label = "chip")
                Box(
                    Modifier.height(32.dp).clip(RoundedCornerShape(r)).background(if (on) cs.primary else cs.surfaceContainerHighest)
                        .clickable { target = n }.padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(n ?: "All", style = MaterialTheme.typography.labelMedium, color = if (on) cs.onPrimary else cs.onSurface) }
            }
        }
        sent?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(24.dp)).background(cs.surfaceContainerHighest).padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) Text("Tell the agents…", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                BasicTextField(text, { text = it }, singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                    cursorBrush = SolidColor(cs.primary), modifier = Modifier.fillMaxWidth())
            }
            Answer("Send", cs.primary, cs.onPrimary, Modifier.width(72.dp)) {
                if (text.isNotBlank()) {
                    val got = AgentHub.send(target, text)
                    sent = if (got == 0) "No agent got it: ${target ?: "the agents"} stopped." else "Sent to ${target ?: "all agents"}. They see it with their next step."
                    if (got > 0) text = ""
                }
            }
        }
    }
}
