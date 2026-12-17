package dev.phonemcp.display

import android.content.Context
import android.hardware.display.DisplayManager
import dev.phonemcp.device.RootShell
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A second screen Claude can work on while the user keeps using the phone.
 *
 * Uses Android's "simulate secondary displays" developer feature (the global setting
 * overlay_display_devices), switched on through root. The system draws that display as a floating
 * window on the main screen, which the user can drag and pinch to resize: that is the live preview.
 * Apps start on it with `am start --display`, input goes there with `input -d`, and screenshots and
 * the UI tree come from the accessibility service (screencap can't capture it).
 *
 * Both settings it changes are restored on stop.
 */
object BackgroundDisplay {
    const val WIDTH = 720
    const val HEIGHT = 1600
    const val DPI = 320

    private val lock = Mutex()
    @Volatile var displayId: Int? = null
        private set
    private var savedOverlay: String? = null
    private var savedResizable: String? = null

    val isOn get() = displayId != null

    /** Starts the background screen if needed and returns its display id. */
    suspend fun start(context: Context): Int = lock.withLock {
        val dm = context.getSystemService(DisplayManager::class.java)
        displayId?.let { id -> if (dm.getDisplay(id) != null) return@withLock id }

        val before = dm.displays.map { it.displayId }.toSet()
        savedOverlay = getGlobal("overlay_display_devices")
        savedResizable = getGlobal("force_resizable_activities")
        // Some apps declare they can't run in resizable windows; without this the system refuses to put them on a second display.
        putGlobal("force_resizable_activities", "1")
        putGlobal("overlay_display_devices", "${WIDTH}x$HEIGHT/$DPI")

        val deadline = System.currentTimeMillis() + 6_000
        while (System.currentTimeMillis() < deadline) {
            val added = dm.displays.firstOrNull { it.displayId !in before }
            if (added != null) {
                displayId = added.displayId
                return@withLock added.displayId
            }
            delay(200)
        }
        restoreLocked()
        throw IllegalStateException("The background screen didn't appear. This ROM may not support simulated secondary displays.")
    }

    suspend fun stop() = lock.withLock {
        if (displayId == null && savedOverlay == null && savedResizable == null) return@withLock
        restoreLocked()
    }

    private suspend fun restoreLocked() {
        displayId = null
        setOrDelete("overlay_display_devices", savedOverlay)
        setOrDelete("force_resizable_activities", savedResizable)
        savedOverlay = null
        savedResizable = null
    }

    private suspend fun getGlobal(name: String): String? {
        val r = RootShell.exec("settings get global $name")
        val v = r.output.trim()
        return if (!r.ok || v.isEmpty() || v == "null") null else v
    }

    private suspend fun putGlobal(name: String, value: String) {
        val r = RootShell.exec("settings put global $name ${RootShell.quote(value)}")
        if (!r.ok) throw IllegalStateException("settings put $name failed: ${r.output.take(200)}")
    }

    private suspend fun setOrDelete(name: String, value: String?) {
        if (value == null) RootShell.exec("settings delete global $name") else putGlobal(name, value)
    }
}
