package dev.phonemcp.takeover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchTest {
    private val devices = """
add device 1: /dev/input/event2
  bus:      0000
  name:     "gpio-keys"
  events:
    KEY (0001): KEY_VOLUMEDOWN        KEY_VOLUMEUP          KEY_POWER
add device 2: /dev/input/event3
  bus:      0000
  name:     "goodix_ts"
  events:
    KEY (0001): BTN_TOUCH
    ABS (0003): ABS_MT_SLOT           : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0
                ABS_MT_POSITION_X     : value 0, min 0, max 1079, fuzz 0, flat 0, resolution 0
                ABS_MT_POSITION_Y     : value 0, min 0, max 2423, fuzz 0, flat 0, resolution 0
                ABS_MT_TRACKING_ID    : value 0, min 0, max 65535, fuzz 0, flat 0, resolution 0
"""

    @Test fun findsTheTouchscreen() {
        val d = GetEvent.parseDevices(devices)
        assertEquals(listOf(TouchDevice("/dev/input/event3", 1079, 2423)), d)
    }

    @Test fun reportsAFingerDownOnceItsPositionIsKnown() {
        val p = TouchParser()
        val lines = listOf(
            "EV_ABS       ABS_MT_TRACKING_ID   00000a3c",
            "EV_ABS       ABS_MT_POSITION_X    0000021c",
            "EV_ABS       ABS_MT_POSITION_Y    00000634",
            "EV_KEY       BTN_TOUCH            DOWN",
        )
        lines.forEach { assertNull(p.feed(it)) }
        assertEquals(TouchDown(0x21c, 0x634), p.feed("EV_SYN       SYN_REPORT           00000000"))
        // Moving the same finger is not a new touch.
        assertNull(p.feed("EV_ABS       ABS_MT_POSITION_X    00000230"))
        assertNull(p.feed("EV_SYN       SYN_REPORT           00000000"))
        // Lifting it isn't either.
        assertNull(p.feed("EV_ABS       ABS_MT_TRACKING_ID   ffffffff"))
        assertNull(p.feed("EV_KEY       BTN_TOUCH            UP"))
        assertNull(p.feed("EV_SYN       SYN_REPORT           00000000"))
        // A second touch is.
        assertNull(p.feed("/dev/input/event3: EV_ABS       ABS_MT_TRACKING_ID   00000a3d"))
        assertEquals(TouchDown(0x230, 0x634), p.feed("/dev/input/event3: EV_SYN       SYN_REPORT           00000000"))
    }

    @Test fun decodesRawInputEvents() {
        fun ev(type: Int, code: Int, value: Int): ByteArray {
            val b = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.putLong(1734567890L); b.putLong(123456L); b.putShort(type.toShort()); b.putShort(code.toShort()); b.putInt(value)
            return b.array()
        }
        assertEquals(Triple(3, 0x39, -1), TouchParser.decode(ev(3, 0x39, -1)))
        val p = TouchParser()
        for ((t, c, v) in listOf(Triple(3, 0x39, 2620), Triple(3, 0x35, 540), Triple(3, 0x36, 1600), Triple(1, 0x14a, 1))) {
            val (dt, dc, dv) = TouchParser.decode(ev(t, c, v))
            assertNull(p.feedEvent(dt, dc, dv))
        }
        val (st, sc, sv) = TouchParser.decode(ev(0, 0, 0))
        assertEquals(TouchDown(540, 1600), p.feedEvent(st, sc, sv))
    }

    @Test fun mapsRawUnitsToScreenPixels() {
        val dev = TouchDevice("/dev/input/event3", 1079, 2423)
        assertEquals(540 to 1212, TouchMapping.toScreen(TouchDown(540, 1212), dev, 1080, 2424, 0))
        // Same resolution in landscape: the top-left of the panel is now the bottom-left of the screen.
        assertEquals(0 to 1079, TouchMapping.toScreen(TouchDown(0, 0), dev, 2424, 1080, 1))
        assertEquals(1079 to 2423, TouchMapping.toScreen(TouchDown(0, 0), dev, 1080, 2424, 2))
        // A lower screen resolution than the panel scales down.
        val (x, y) = TouchMapping.toScreen(TouchDown(1079, 2423), dev, 720, 1616, 0)
        assertTrue(x in 718..719 && y in 1614..1615)
    }

    @Test fun pausesOnlyWhileClaudeIsActingAndNotRightAfterResume() {
        val now = 100_000L
        assertTrue(TakeoverRules.shouldPause(now, now - 3_000, 0, paused = false, approvalShowing = false, onUsersFloatingWindow = false))
        assertFalse(TakeoverRules.shouldPause(now, now - 20_000, 0, false, false, false)) // Claude idle
        assertFalse(TakeoverRules.shouldPause(now, now - 3_000, now - 500, false, false, false)) // just resumed
        assertFalse(TakeoverRules.shouldPause(now, now - 3_000, 0, true, false, false)) // already paused
        assertFalse(TakeoverRules.shouldPause(now, now - 3_000, 0, false, true, false)) // answering a prompt
        assertFalse(TakeoverRules.shouldPause(now, now - 3_000, 0, false, false, true)) // chatting in their bubble
        assertFalse(TakeoverRules.shouldPause(now, 0, 0, false, false, false)) // Claude never acted
    }
}
