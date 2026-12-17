package dev.phonemcp.a11y

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import dev.phonemcp.device.RootShell
import dev.phonemcp.device.UiNode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Fast, read-only access to the screen through [PhoneA11yService]. */
object A11y {
    private const val COMPONENT = "dev.phonemcp/dev.phonemcp.a11y.PhoneA11yService"
    private const val KEY = "enabled_accessibility_services"
    private const val MAX_NODES = 1500

    private val executor = Executors.newSingleThreadExecutor()

    val connected: Boolean get() = PhoneA11yService.instance != null

    private suspend fun currentList(): List<String> {
        val r = RootShell.exec("settings get secure $KEY")
        val out = r.output.trim()
        if (!r.ok || out.isEmpty() || out == "null") return emptyList()
        return out.split(':').filter { it.isNotBlank() }
    }

    suspend fun enable(): Boolean {
        if (connected) return true
        val list = currentList()
        val new = if (COMPONENT in list) list else list + COMPONENT
        RootShell.exec("settings put secure $KEY ${RootShell.quote(new.joinToString(":"))}")
        RootShell.exec("settings put secure accessibility_enabled 1")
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
        if (new.isEmpty()) RootShell.exec("settings delete secure $KEY")
        else RootShell.exec("settings put secure $KEY ${RootShell.quote(new.joinToString(":"))}")
    }

    private fun requireService(): PhoneA11yService =
        PhoneA11yService.instance ?: throw IllegalStateException("Accessibility service is not connected.")

    private fun windowsFor(service: PhoneA11yService, displayId: Int): List<AccessibilityWindowInfo> {
        val map = service.windowsOnAllDisplays
        val list = map.get(displayId) ?: if (displayId == 0) service.windows else null
        return list.orEmpty()
    }

    fun uiTree(displayId: Int): List<UiNode> {
        val service = requireService()
        val windows = windowsFor(service, displayId)
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .sortedByDescending { it.layer }
        val nodes = ArrayList<UiNode>()
        for (w in windows) {
            val root = w.root ?: continue
            // Phone MCP's own overlay (the chat bubble) is the user's, not something for Claude to read or tap.
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION && root.packageName == "dev.phonemcp") {
                @Suppress("DEPRECATION") root.recycle()
                continue
            }
            try {
                walk(root, nodes)
            } finally {
                @Suppress("DEPRECATION") root.recycle()
            }
            if (nodes.size >= MAX_NODES) break
        }
        return nodes
    }

    private fun walk(node: AccessibilityNodeInfo, out: MutableList<UiNode>) {
        if (out.size >= MAX_NODES) return
        if (node.isVisibleToUser) addNode(node, out)
        for (i in 0 until node.childCount) {
            if (out.size >= MAX_NODES) return
            val child = node.getChild(i) ?: continue
            try {
                walk(child, out)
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

    fun foregroundPackage(displayId: Int): String? {
        val service = requireService()
        return windowsFor(service, displayId)
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .maxByOrNull { it.layer }
            ?.let { w ->
                val root = w.root ?: return@let null
                try {
                    root.packageName?.toString()
                } finally {
                    @Suppress("DEPRECATION") root.recycle()
                }
            }
    }

    suspend fun waitForText(text: String, displayId: Int, timeoutMs: Long): UiNode? {
        fun find(): UiNode? = uiTree(displayId).firstOrNull { it.label.contains(text, ignoreCase = true) }
        find()?.let { return it }
        return withTimeoutOrNull(timeoutMs) {
            while (true) {
                withTimeoutOrNull(500) { PhoneA11yService.events.first() }
                find()?.let { return@withTimeoutOrNull it }
            }
            @Suppress("UNREACHABLE_CODE") null
        }
    }
}
