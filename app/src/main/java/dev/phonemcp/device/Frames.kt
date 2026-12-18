package dev.phonemcp.device

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** A small grey copy of a screen, used to notice changes. [fullW]x[fullH] is the real screen size. */
class Frame(val grey: IntArray, val w: Int, val h: Int, val fullW: Int, val fullH: Int)

/** A rectangle in real screen pixels; right and bottom are exclusive. */
data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

object Frames {
    /** Frames are this many pixels wide: about one pixel per 6 screen pixels on a phone, enough to see a chess piece move. */
    const val WIDTH = 180

    /** A pixel counts as changed when its grey level moves by more than this (0 to 255). Ignores faint fades and glows. */
    const val PIXEL_DELTA = 32

    /**
     * Percent of the pixels in [area] (the whole frame when null) that changed between [a] and [b].
     * [edge] screen pixels are left out on every side, where the orange border is drawn, and so are
     * [exclude] areas (the user's floating windows, whose own changes don't count).
     */
    fun changedPercent(a: Frame, b: Frame, area: Area? = null, edge: Int = 0, exclude: List<Area> = emptyList()): Double {
        if (a.w != b.w || a.h != b.h) return 100.0
        val sx = a.w.toDouble() / a.fullW
        val sy = a.h.toDouble() / a.fullH
        var l = 0; var t = 0; var r = a.w; var btm = a.h
        if (area != null) {
            l = floor(area.left * sx).toInt(); t = floor(area.top * sy).toInt()
            r = ceil(area.right * sx).toInt(); btm = ceil(area.bottom * sy).toInt()
        }
        val ex = ceil(edge * sx).toInt()
        val ey = ceil(edge * sy).toInt()
        l = max(l, ex); t = max(t, ey); r = min(r, a.w - ex); btm = min(btm, a.h - ey)
        if (r <= l || btm <= t) return 0.0
        val holes = exclude.map {
            intArrayOf(floor(it.left * sx).toInt(), floor(it.top * sy).toInt(), ceil(it.right * sx).toInt(), ceil(it.bottom * sy).toInt())
        }
        var n = 0
        var total = 0
        for (y in t until btm) {
            val row = y * a.w
            for (x in l until r) {
                if (holes.any { h -> x >= h[0] && x < h[2] && y >= h[1] && y < h[3] }) continue
                total++
                if (abs(a.grey[row + x] - b.grey[row + x]) > PIXEL_DELTA) n++
            }
        }
        return if (total == 0) 0.0 else n * 100.0 / total
    }

    /** [area] limited to a [w]x[h] screen, or null when nothing is left. */
    fun clamp(area: Area, w: Int, h: Int): Area? {
        val c = Area(area.left.coerceIn(0, w), area.top.coerceIn(0, h), area.right.coerceIn(0, w), area.bottom.coerceIn(0, h))
        return c.takeIf { it.width > 0 && it.height > 0 }
    }
}
