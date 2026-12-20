package dev.phonemcp.display

import android.content.Context
import android.hardware.display.DisplayManager
import dev.phonemcp.device.Shell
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
 * Every setting it changes is restored on stop.
 */
object BackgroundDisplay {
    const val WIDTH = 720
    const val HEIGHT = 1600
    const val DPI = 320
    private const val DESKTOP_MODE = "force_desktop_mode_on_external_displays"

    private val lock = Mutex()
    @Volatile var displayId: Int? = null
        private set
    private var savedOverlay: String? = null
    private var savedResizable: String? = null
    private var savedDesktop: String? = null
    private var captured = false

    val isOn get() = displayId != null

    /** Starts the background screen if needed and returns its display id. */
    suspend fun start(context: Context): Int = lock.withLock {
        val dm = context.getSystemService(DisplayManager::class.java)
        displayId?.let { id -> if (dm.getDisplay(id) != null) return@withLock id }

        val before = dm.displays.map { it.displayId }.toSet()
        // Read the user's values only when none are kept from an earlier start that failed half way:
        // otherwise Phone MCP's own values would be taken for theirs, and theirs would be lost.
        if (!captured) {
            captured = true
            savedOverlay = getGlobal("overlay_display_devices")
            savedResizable = getGlobal("force_resizable_activities")
            savedDesktop = getGlobal(DESKTOP_MODE)
        }
        // With "Force desktop mode on external displays" on, Android treats this display as a desktop:
        // a taskbar, and apps open as small floating windows. Turned off while the display exists, so
        // apps fill it; the user's own value comes back on stop.
        putGlobal(DESKTOP_MODE, "0")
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
        if (displayId == null && !captured) return@withLock
        restoreLocked()
    }

    private suspend fun restoreLocked() {
        displayId = null
        setOrDelete("overlay_display_devices", savedOverlay)
        // Agents still running need the setting on: they keep it and put the user's value back when they stop.
        if (!dev.phonemcp.agent.AgentHub.takeOverResizable(savedResizable)) setOrDelete("force_resizable_activities", savedResizable)
        setOrDelete(DESKTOP_MODE, savedDesktop)
        savedOverlay = null
        savedResizable = null
        savedDesktop = null
        captured = false
    }

    private suspend fun getGlobal(name: String): String? {
        val r = Shell.exec("settings get global $name")
        val v = r.output.trim()
        return if (!r.ok || v.isEmpty() || v == "null") null else v
    }

    private suspend fun putGlobal(name: String, value: String) {
        val r = Shell.exec("settings put global $name ${Shell.quote(value)}")
        if (!r.ok) throw IllegalStateException("settings put $name failed: ${r.output.take(200)}")
    }

    private suspend fun setOrDelete(name: String, value: String?) {
        if (value == null) Shell.exec("settings delete global $name") else putGlobal(name, value)
    }
}
