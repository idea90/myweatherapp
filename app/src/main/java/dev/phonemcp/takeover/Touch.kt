package dev.phonemcp.takeover

/** A touchscreen as `getevent -pl` describes it. [maxX], [maxY] are the largest raw position values. */
data class TouchDevice(val path: String, val maxX: Int, val maxY: Int)

/** A finger going down, in raw touchscreen units. */
data class TouchDown(val rawX: Int, val rawY: Int)

/**
 * Reads `getevent` output. Pure Kotlin, so it is unit tested.
 *
 * Only real fingers show up here: `getevent` reads the kernel's input devices, and the taps Phone MCP
 * sends (`input tap`, accessibility actions) are injected above the kernel, so they never appear.
 * That is what lets takeover detection tell the user's touches from Claude's.
 */
object GetEvent {
    /** Touchscreens in `getevent -pl` output: devices that report both multi-touch position axes. */
    fun parseDevices(text: String): List<TouchDevice> {
        val out = ArrayList<TouchDevice>()
        var path: String? = null
        var maxX: Int? = null
        var maxY: Int? = null
        fun flush() {
            val p = path; val x = maxX; val y = maxY
            if (p != null && x != null && y != null && x > 0 && y > 0) out += TouchDevice(p, x, y)
        }
        val maxRe = Regex("""\bmax (\d+)""")
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("add device")) {
                flush()
                path = line.substringAfter(": ", "").trim().ifEmpty { null }
                maxX = null; maxY = null
                continue
            }
            if ("ABS_MT_POSITION_X" in line) maxX = maxRe.find(line)?.groupValues?.get(1)?.toIntOrNull()
            if ("ABS_MT_POSITION_Y" in line) maxY = maxRe.find(line)?.groupValues?.get(1)?.toIntOrNull()
        }
        flush()
        return out
    }
}

/**
 * Turns touchscreen events into finger-down events. A new contact is a tracking id other than -1
 * (or BTN_TOUCH going down); it is reported at the next SYN_REPORT, once its position is known.
 *
 * The watcher reads the device file itself (`cat /dev/input/eventN`, raw `struct input_event`s), because
 * `getevent` buffers its output when it isn't writing to a terminal. [feed] takes `getevent -l` text, for tests.
 */
class TouchParser {
    companion object {
        const val EV_SYN = 0; const val EV_KEY = 1; const val EV_ABS = 3
        const val SYN_REPORT = 0; const val BTN_TOUCH = 0x14a
        const val ABS_MT_POSITION_X = 0x35; const val ABS_MT_POSITION_Y = 0x36; const val ABS_MT_TRACKING_ID = 0x39

        /** Size of one `struct input_event` on 64-bit Android (two 8-byte time fields, type, code, value). */
        const val EVENT_SIZE = 24

        /** (type, code, value) of the event at [offset] in raw little-endian device data. */
        fun decode(b: ByteArray, offset: Int = 0): Triple<Int, Int, Int> {
            fun u16(i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
            val value = (b[offset + 20].toInt() and 0xff) or ((b[offset + 21].toInt() and 0xff) shl 8) or
                ((b[offset + 22].toInt() and 0xff) shl 16) or (b[offset + 23].toInt() shl 24)
            return Triple(u16(offset + 16), u16(offset + 18), value)
        }

        private val names = mapOf(
            "EV_SYN" to EV_SYN, "EV_KEY" to EV_KEY, "EV_ABS" to EV_ABS, "SYN_REPORT" to SYN_REPORT, "BTN_TOUCH" to BTN_TOUCH,
            "ABS_MT_POSITION_X" to ABS_MT_POSITION_X, "ABS_MT_POSITION_Y" to ABS_MT_POSITION_Y, "ABS_MT_TRACKING_ID" to ABS_MT_TRACKING_ID,
        )
    }

    private var x: Int? = null
    private var y: Int? = null
    private var pending = false

    /** Feeds one raw event; returns a finger-down when this event completes one. */
    fun feedEvent(type: Int, code: Int, value: Int): TouchDown? {
        when {
            type == EV_ABS && code == ABS_MT_TRACKING_ID -> if (value != -1) pending = true
            type == EV_ABS && code == ABS_MT_POSITION_X -> x = value
            type == EV_ABS && code == ABS_MT_POSITION_Y -> y = value
            type == EV_KEY && code == BTN_TOUCH -> if (value == 1) pending = true
            type == EV_SYN && code == SYN_REPORT -> {
                val cx = x; val cy = y
                if (pending && cx != null && cy != null) {
                    pending = false
                    return TouchDown(cx, cy)
                }
            }
        }
        return null
    }

    /** Feeds one `getevent -l` line. */
    fun feed(rawLine: String): TouchDown? {
        // With several devices, lines start with "/dev/input/eventN: ".
        val line = if (rawLine.startsWith("/dev/")) rawLine.substringAfter(": ", "") else rawLine
        val parts = line.trim().split(Regex("\\s+"))
        if (parts.size < 3) return null
        val type = names[parts[0]] ?: return null
        val code = names[parts[1]] ?: return null
        val value = when (parts[2]) {
            "DOWN" -> 1; "UP" -> 0
            else -> parts[2].toLongOrNull(16)?.toInt() ?: return null
        }
        return feedEvent(type, code, value)
    }
}

/** Maps raw touchscreen units to screen pixels in the current orientation. */
object TouchMapping {
    /**
     * [width], [height]: the screen's size in the current orientation. [rotation]: 0..3 as in
     * Surface.ROTATION_*. The touchscreen reports in the panel's natural (portrait) orientation.
     */
    fun toScreen(t: TouchDown, dev: TouchDevice, width: Int, height: Int, rotation: Int): Pair<Int, Int> {
        val sideways = rotation == 1 || rotation == 3
        val natW = if (sideways) height else width
        val natH = if (sideways) width else height
        val nx = (t.rawX.toLong() * natW / (dev.maxX + 1)).toInt()
        val ny = (t.rawY.toLong() * natH / (dev.maxY + 1)).toInt()
        return when (rotation) {
            1 -> ny to (natW - 1 - nx)
            2 -> (natW - 1 - nx) to (natH - 1 - ny)
            3 -> (natH - 1 - ny) to nx
            else -> nx to ny
        }
    }
}

/** When a touch of the user's should pause Claude. */
object TakeoverRules {
    /** Claude counts as using the main screen for this long after it last acted there. */
    const val ACTIVE_MS = 15_000L
    /** Touches right after Resume (the tap on Resume itself, lifting the finger) don't count. */
    const val AFTER_RESUME_MS = 2_000L

    fun shouldPause(
        now: Long,
        lastClaudeActionOnMain: Long,
        resumedAt: Long,
        paused: Boolean,
        approvalShowing: Boolean,
        onUsersFloatingWindow: Boolean,
    ): Boolean = !paused && !approvalShowing && !onUsersFloatingWindow &&
        now - lastClaudeActionOnMain in 0 until ACTIVE_MS &&
        now - resumedAt >= AFTER_RESUME_MS
}
