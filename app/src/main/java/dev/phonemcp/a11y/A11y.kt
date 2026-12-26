package dev.phonemcp.a11y

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.phonemcp.device.Shell
import dev.phonemcp.device.UiNode
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Fast access to the screen through [PhoneA11yService]. It reads; it only acts (click, scroll, set text)
 * while the user has a floating app window open, so Claude can work without real touches closing it.
 */
object A11y {
    private const val COMPONENT = "dev.phonemcp/dev.phonemcp.a11y.PhoneA11yService"
    private const val KEY = "enabled_accessibility_services"
    private const val MAX_NODES = 1500

    private val executor = Executors.newSingleThreadExecutor()

    val connected: Boolean get() = PhoneA11yService.instance != null

    private suspend fun currentList(): List<String> {
        val r = Shell.exec("settings get secure $KEY")
        val out = r.output.trim()
        if (!r.ok || out.isEmpty() || out == "null") return emptyList()
        return out.split(':').filter { it.isNotBlank() }
    }

    suspend fun enable(): Boolean {
        if (connected) return true
        val list = currentList()
        val new = if (COMPONENT in list) list else list + COMPONENT
        Shell.exec("settings put secure $KEY ${Shell.quote(new.joinToString(":"))}")
        Shell.exec("settings put secure accessibility_enabled 1")
        repeat(25) {
            if (connected) return true
            delay(200)
        }
        return connected
    }

    suspend fun disable() {
        val list = currentList()
        if (COMPONENT !in list) return
        val new = list - COMPONENT
        if (new.isEmpty()) Shell.exec("settings delete secure $KEY")
        else Shell.exec("settings put secure $KEY ${Shell.quote(new.joinToString(":"))}")
    }

    private val queryScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() +
        Executors.newCachedThreadPool { r -> Thread(r, "a11y-query").apply { isDaemon = true } }.asCoroutineDispatcher())

    /**
     * Runs a read that asks apps for their views, and stops waiting after [ms]. An app that is stuck
     * (Chrome on its splash screen, say) makes each such read wait 5 s or more, and a few of those in one
     * call stalled the whole server until Claude's connection timed out. The read finishes in the background.
     */
    suspend fun <T> bounded(ms: Long, block: () -> T): T? {
        val job = queryScope.async { block() }
        return withTimeoutOrNull(ms) { job.await() }
    }

    private fun requireService(): PhoneA11yService =
        PhoneA11yService.instance ?: throw IllegalStateException("Accessibility service is not connected.")

    private fun windowsFor(service: PhoneA11yService, displayId: Int): List<AccessibilityWindowInfo> {
        val map = service.windowsOnAllDisplays
        val list = map.get(displayId) ?: if (displayId == 0) service.windows else null
        return list.orEmpty()
    }

    /** An app window on a display, top first in [appWindows]. */
    class AppWindow(val pkg: String?, val bounds: Rect, val focused: Boolean)

    /**
     * True when (x, y) on [displayId] is on a system window other than the keyboard: the status bar, the
     * notification shade, or a collapsed bubble's icon. Touches there are the user's own business.
     */
    fun systemWindowAt(displayId: Int, x: Int, y: Int): Boolean {
        val service = PhoneA11yService.instance ?: return false
        val r = Rect()
        return windowsFor(service, displayId).any { w ->
            w.type == AccessibilityWindowInfo.TYPE_SYSTEM && run { w.getBoundsInScreen(r); r.contains(x, y) }
        }
    }

    fun appWindows(displayId: Int): List<AppWindow> {
        val service = requireService()
        return windowsFor(service, displayId)
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { it.layer }
            .mapNotNull { w ->
                val r = Rect(); w.getBoundsInScreen(r)
                if (r.isEmpty) return@mapNotNull null
                val root = w.root
                val pkg = try { root?.packageName?.toString() } finally { @Suppress("DEPRECATION") root?.recycle() }
                AppWindow(pkg, r, w.isFocused)
            }
    }

    /** Windows Claude may read and act on: everything but overlays, Phone MCP's own, and apps in [skip] (floating ones). */
    private fun usableWindows(service: PhoneA11yService, displayId: Int, skip: Set<String>): List<Pair<AccessibilityWindowInfo, AccessibilityNodeInfo>> =
        windowsFor(service, displayId)
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .sortedByDescending { it.layer }
            .mapNotNull { w ->
                val root = w.root ?: return@mapNotNull null
                val pkg = root.packageName?.toString()
                val skipIt = (w.type != AccessibilityWindowInfo.TYPE_APPLICATION && pkg == "dev.phonemcp") ||
                    (w.type == AccessibilityWindowInfo.TYPE_APPLICATION && pkg in skip)
                if (skipIt) { @Suppress("DEPRECATION") root.recycle(); null } else w to root
            }

    fun uiTree(displayId: Int, skip: Set<String> = emptySet()): List<UiNode> {
        val service = requireService()
        val nodes = ArrayList<UiNode>()
        // On a second screen nobody looks at (an agent's, the background screen) apps often report their
        // views as not visible to the user, since that screen never has focus. There, anything drawn
        // inside the screen counts.
        val area = if (displayId == 0) null else Rect(0, 0, SECOND_W, SECOND_H)
        for ((_, root) in usableWindows(service, displayId, skip)) {
            try {
                walk(root, nodes, area)
            } finally {
                @Suppress("DEPRECATION") root.recycle()
            }
            if (nodes.size >= MAX_NODES) break
        }
        return nodes
    }

    private const val SECOND_W = 4000
    private const val SECOND_H = 4000

    /** How many windows Android reports on a display, and how many of them have readable content (for error messages). */
    fun windowCount(displayId: Int): Pair<Int, Int> {
        val service = PhoneA11yService.instance ?: return 0 to 0
        val ws = windowsFor(service, displayId).filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        var withRoot = 0
        for (w in ws) { val r = w.root; if (r != null) { withRoot++; @Suppress("DEPRECATION") r.recycle() } }
        return ws.size to withRoot
    }

    private fun walk(node: AccessibilityNodeInfo, out: MutableList<UiNode>, area: Rect? = null) {
        if (out.size >= MAX_NODES) return
        val visible = node.isVisibleToUser || (area != null && Rect().also { node.getBoundsInScreen(it) }.let { r -> Rect.intersects(r, area) && !r.isEmpty })
        if (visible) addNode(node, out)
        for (i in 0 until node.childCount) {
            if (out.size >= MAX_NODES) return
            val child = node.getChild(i) ?: continue
            try {
                walk(child, out, area)
            } finally {
                @Suppress("DEPRECATION") child.recycle()
            }
        }
    }

    private fun addNode(n: AccessibilityNodeInfo, out: MutableList<UiNode>) {
        val className = n.className?.toString().orEmpty()
        val password = n.isPassword
        val text = if (password) "[password field: content hidden]" else n.text?.toString().orEmpty()
        val desc = n.contentDescription?.toString().orEmpty()
        val resId = n.viewIdResourceName.orEmpty().substringAfter(":id/", "")
        val clickable = n.isClickable || n.isLongClickable || n.isCheckable
        val editable = n.isEditable || className.endsWith("EditText")
        if (text.isBlank() && desc.isBlank() && !clickable && !editable) return
        val r = Rect()
        n.getBoundsInScreen(r)
        if (r.right <= r.left || r.bottom <= r.top) return
        val label = listOf(
            text,
            desc.takeIf { it != text }.orEmpty(),
            resId.takeIf { text.isBlank() && desc.isBlank() }.orEmpty(),
        ).filter { it.isNotBlank() }.joinToString(" | ")
        val flags = buildList {
            if (editable) add("editable")
            if (n.isChecked) add("checked")
            if (n.isSelected) add("selected")
            if (!n.isEnabled) add("disabled")
        }.joinToString(",")
        out += UiNode(
            out.size + 1, label,
            className.substringAfterLast('.') + if (flags.isEmpty()) "" else "[$flags]",
            clickable, r.left, r.top, r.right, r.bottom,
        )
    }

    suspend fun screenshot(displayId: Int): Bitmap {
        var tries = 0
        while (true) {
            val service = requireService()
            when (val res = takeOnce(service, displayId)) {
                is Shot.Ok -> return res.bitmap
                is Shot.Err -> {
                    when (res.code) {
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> {
                            if (++tries >= 3) throw IllegalStateException("Screenshot failed (code ${res.code}).")
                            delay(400)
                        }
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                            throw IllegalStateException("The screen shows a secure window (FLAG_SECURE); it can't be captured.")
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY ->
                            throw IllegalStateException("No display $displayId.")
                        else -> throw IllegalStateException("Screenshot failed (code ${res.code}).")
                    }
                }
            }
        }
    }

    private sealed interface Shot {
        class Ok(val bitmap: Bitmap) : Shot
        class Err(val code: Int) : Shot
    }

    private suspend fun takeOnce(service: PhoneA11yService, displayId: Int): Shot =
        suspendCancellableCoroutine { cont ->
            service.takeScreenshot(displayId, executor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    try {
                        val buffer = result.hardwareBuffer
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                                ?: throw IllegalStateException("Screenshot failed (code -1).")
                            val copy = hw.copy(Bitmap.Config.ARGB_8888, false)
                            hw.recycle()
                            if (copy == null) throw IllegalStateException("Screenshot failed (code -2).")
                            if (cont.isActive) cont.resume(Shot.Ok(copy)) else copy.recycle()
                        } finally {
                            buffer.close()
                        }
                    } catch (e: Throwable) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    if (cont.isActive) cont.resume(Shot.Err(errorCode))
                }
            })
        }

    /** The top app on a display, leaving out apps in [skip] (floating windows). */
    fun foregroundPackage(displayId: Int, skip: Set<String> = emptySet()): String? =
        appWindows(displayId).firstOrNull { it.pkg !in skip }?.pkg

    // ---------- Acting without touches (used while a floating window is open) ----------

    /** Same label the UI tree shows for [n], or null when the tree would leave it out. */
    private fun labelOf(n: AccessibilityNodeInfo): String? {
        val tmp = ArrayList<UiNode>(1)
        addNode(n, tmp)
        return tmp.firstOrNull()?.label
    }

    /** Depth-first search of the usable windows; returns a node the caller owns, or null. */
    private fun find(displayId: Int, skip: Set<String>, pick: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val service = requireService()
        fun search(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (n.isVisibleToUser && pick(n)) return n
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                val hit = search(c)
                if (hit != null) return hit
            }
            return null
        }
        for ((_, root) in usableWindows(service, displayId, skip)) search(root)?.let { return it }
        return null
    }

    /** The deepest visible node under (x, y) in the usable windows, top window first. */
    private fun nodeAt(displayId: Int, skip: Set<String>, x: Int, y: Int): AccessibilityNodeInfo? {
        val service = requireService()
        val r = Rect()
        fun deepest(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            n.getBoundsInScreen(r)
            if (!n.isVisibleToUser || !r.contains(x, y)) return null
            for (i in n.childCount - 1 downTo 0) {
                val c = n.getChild(i) ?: continue
                deepest(c)?.let { return it }
            }
            return n
        }
        for ((_, root) in usableWindows(service, displayId, skip)) {
            root.getBoundsInScreen(r)
            if (!r.contains(x, y)) continue
            deepest(root)?.let { return it }
        }
        return null
    }

    private fun AccessibilityNodeInfo.climb(test: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = this
        while (n != null) { if (test(n)) return n; n = n.parent }
        return null
    }

    /** The editable field Claude last clicked, used when the app's window doesn't report input focus. */
    @Volatile private var lastField: AccessibilityNodeInfo? = null

    /**
     * An accessibility click lands in the middle of the element. For a big element (a game board, a whole page)
     * that isn't where Claude pointed, so those are left to a real touch.
     */
    private fun smallEnough(n: AccessibilityNodeInfo): Boolean {
        val r = Rect(); n.getBoundsInScreen(r)
        val w = Rect(); n.window?.getBoundsInScreen(w)
        if (w.isEmpty) return true
        return r.width().toLong() * r.height() <= w.width().toLong() * w.height() * 15 / 100
    }

    private fun click(target: AccessibilityNodeInfo, long: Boolean): String? {
        if (!smallEnough(target)) return null
        if (target.isEditable) { target.performAction(AccessibilityNodeInfo.ACTION_FOCUS); lastField = target }
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        // An editable field takes focus even when it has no click action of its own.
        if (!target.performAction(action) && !target.isEditable) return null
        return labelOf(target) ?: target.className?.toString()?.substringAfterLast('.') ?: "element"
    }

    /** The label of the button (or other element) at (x, y), with the texts inside it, or null when there is none. Empty space in a page has no label. */
    fun labelAt(displayId: Int, skip: Set<String>, x: Int, y: Int): String? {
        val hit = nodeAt(displayId, skip, x, y) ?: return null
        val button = hit.climb { it.isClickable }
        val parts = ArrayList<String>()
        fun collect(n: AccessibilityNodeInfo) {
            if (parts.size >= 12 || n.isPassword || n.isEditable) return
            listOf(n.text, n.contentDescription, n.viewIdResourceName?.substringAfter(":id/")).forEach { t -> t?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add) }
            // Without a button here, this may be the whole page: what else is on it doesn't count.
            if (button != null) for (i in 0 until n.childCount) n.getChild(i)?.let(::collect)
        }
        collect(button ?: hit)
        return parts.joinToString(" | ").ifEmpty { null }
    }

    /** Clicks what is at (x, y) through accessibility. Returns its label, or null when nothing there can be clicked. */
    fun clickAt(displayId: Int, skip: Set<String>, x: Int, y: Int, long: Boolean): String? {
        val hit = nodeAt(displayId, skip, x, y) ?: return null
        val target = hit.climb { if (long) it.isLongClickable else (it.isClickable || it.isEditable) } ?: return null
        return click(target, long)
    }

    /** Clicks the node the UI tree listed as [n]. */
    fun clickNode(displayId: Int, skip: Set<String>, n: UiNode, long: Boolean): String? {
        val r = Rect()
        val node = find(displayId, skip) {
            it.getBoundsInScreen(r)
            r.left == n.left && r.top == n.top && r.right == n.right && r.bottom == n.bottom && labelOf(it) == n.label
        } ?: return null
        val target = node.climb { if (long) it.isLongClickable else (it.isClickable || it.isEditable) } ?: return null
        return click(target, long)
    }

    /** Scrolls the scrollable area under (x, y). [dx], [dy] are the finger's movement. */
    fun scrollAt(displayId: Int, skip: Set<String>, x: Int, y: Int, dx: Int, dy: Int): Boolean {
        val hit = nodeAt(displayId, skip, x, y) ?: return false
        val target = hit.climb { it.isScrollable } ?: return false
        val vertical = kotlin.math.abs(dy) >= kotlin.math.abs(dx)
        // Finger up shows what is below: scroll down (forward).
        val direct = when {
            vertical && dy < 0 -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            vertical -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
            dx < 0 -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
            else -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
        }
        if (target.actionList.any { it.id == direct.id } && target.performAction(direct.id)) return true
        val forward = if (vertical) dy < 0 else dx < 0
        return target.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }

    enum class TypeResult { TYPED, TYPED_NO_ENTER, NO_FIELD, PASSWORD, FAILED }

    /** Whether the focused text field on [displayId] is a password field, or null when no field is focused. */
    fun focusedIsPassword(displayId: Int): Boolean? = find(displayId, emptySet()) { it.isEditable && it.isFocused }?.isPassword

    /** Adds [text] to the focused field of the usable windows, without the keyboard. */
    fun typeInto(displayId: Int, skip: Set<String>, text: String, submit: Boolean): TypeResult {
        val field = find(displayId, skip) { it.isEditable && it.isFocused }
            ?: lastField?.takeIf { it.refresh() && it.isVisibleToUser && it.isEditable && it.packageName?.toString() !in skip }
            ?: return TypeResult.NO_FIELD
        if (field.isPassword) return TypeResult.PASSWORD
        val current = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, current + text) }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return TypeResult.FAILED
        if (!submit) return TypeResult.TYPED
        val enter = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER
        return if (field.actionList.any { it.id == enter.id } && field.performAction(enter.id)) TypeResult.TYPED else TypeResult.TYPED_NO_ENTER
    }

    /**
     * Waits for text on [displayId], skipping the user's floating windows ([skip]). Each read is bounded, so
     * a stuck app can't hold the wait past its timeout; it gives up early when [stop] says so (a pause).
     */
    suspend fun waitForText(text: String, displayId: Int, timeoutMs: Long, skip: Set<String> = emptySet(), stop: () -> Boolean = { false }): UiNode? {
        suspend fun find(): UiNode? = bounded(2_500) { runCatching { uiTree(displayId, skip) }.getOrNull() }
            ?.firstOrNull { it.label.contains(text, ignoreCase = true) }
        find()?.let { return it }
        return withTimeoutOrNull(timeoutMs) {
            while (!stop()) {
                withTimeoutOrNull(500) { PhoneA11yService.events.first() }
                find()?.let { return@withTimeoutOrNull it }
            }
            null
        }
    }
}
