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

    /** [area] in frame pixels, clipped to the frame. */
    private fun toFrame(f: Frame, area: Area): IntArray {
        val sx = f.w.toDouble() / f.fullW
        val sy = f.h.toDouble() / f.fullH
        return intArrayOf(
            floor(area.left * sx).toInt().coerceIn(0, f.w), floor(area.top * sy).toInt().coerceIn(0, f.h),
            ceil(area.right * sx).toInt().coerceIn(0, f.w), ceil(area.bottom * sy).toInt().coerceIn(0, f.h),
        )
    }

    /**
     * The smallest box (screen pixels) around the pixels that changed in [area], leaving out [edge] and
     * [exclude] as [changedPercent] does. Null when nothing changed.
     */
    fun changedBox(a: Frame, b: Frame, area: Area? = null, edge: Int = 0, exclude: List<Area> = emptyList()): Area? {
        if (a.w != b.w || a.h != b.h) return Area(0, 0, a.fullW, a.fullH)
        val (l0, t0, r0, b0) = toFrame(a, area ?: Area(0, 0, a.fullW, a.fullH)).let { arrayOf(it[0], it[1], it[2], it[3]) }
        val ex = ceil(edge * a.w.toDouble() / a.fullW).toInt()
        val ey = ceil(edge * a.h.toDouble() / a.fullH).toInt()
        val l = max(l0, ex); val t = max(t0, ey); val r = min(r0, a.w - ex); val btm = min(b0, a.h - ey)
        val holes = exclude.map { toFrame(a, it) }
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = -1; var maxY = -1
        for (y in t until btm) for (x in l until r) {
            if (holes.any { h -> x >= h[0] && x < h[2] && y >= h[1] && y < h[3] }) continue
            if (abs(a.grey[y * a.w + x] - b.grey[y * a.w + x]) > PIXEL_DELTA) {
                if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
            }
        }
        if (maxX < 0) return null
        val kx = a.fullW.toDouble() / a.w; val ky = a.fullH.toDouble() / a.h
        return Area(floor(minX * kx).toInt(), floor(minY * ky).toInt(), ceil((maxX + 1) * kx).toInt().coerceAtMost(a.fullW), ceil((maxY + 1) * ky).toInt().coerceAtMost(a.fullH))
    }

    /** One cell of a grid laid over a region: [row], [col] from the top left; [occupied]: it looks like something is drawn in it now. */
    data class Cell(val row: Int, val col: Int, val occupied: Boolean)

    /**
     * Splits [area] into [rows] x [cols] cells (a chess board is 8 x 8) and returns the cells where more than
     * [minPercent] of the pixels changed between [a] and [b]. The outer [margin] of each cell is skipped, so a
     * neighbour's piece or a coordinate label at the edge doesn't count. [Cell.occupied] guesses from the
     * spread of grey levels in [b] whether a piece (or anything with detail) is in the cell now.
     */
    fun changedCells(a: Frame, b: Frame, area: Area, rows: Int, cols: Int, minPercent: Double = 10.0, margin: Double = 0.18): List<Cell> {
        if (a.w != b.w || a.h != b.h || rows <= 0 || cols <= 0) return emptyList()
        val box = toFrame(a, area)
        val cw = (box[2] - box[0]).toDouble() / cols
        val ch = (box[3] - box[1]).toDouble() / rows
        val out = ArrayList<Cell>()
        for (row in 0 until rows) for (col in 0 until cols) {
            val l = (box[0] + (col + margin) * cw).toInt(); val r = (box[0] + (col + 1 - margin) * cw).toInt()
            val t = (box[1] + (row + margin) * ch).toInt(); val btm = (box[1] + (row + 1 - margin) * ch).toInt()
            if (r <= l || btm <= t) continue
            var n = 0; var total = 0
            var sum = 0.0; var sumSq = 0.0
            for (y in t until btm) for (x in l until r) {
                val i = y * a.w + x
                total++
                if (abs(a.grey[i] - b.grey[i]) > PIXEL_DELTA) n++
                val g = b.grey[i].toDouble(); sum += g; sumSq += g * g
            }
            if (total == 0 || n * 100.0 / total <= minPercent) continue
            val mean = sum / total
            val sd = kotlin.math.sqrt(max(0.0, sumSq / total - mean * mean))
            out += Cell(row, col, sd > OCCUPIED_SD)
        }
        return out
    }

    /** Grey-level spread above which a cell counts as having something drawn in it (a plain square is near 0). */
    const val OCCUPIED_SD = 14.0

    /** Chess square names for grid cells: [whiteAtBottom] when the board is seen from White's side. */
    fun chessSquare(row: Int, col: Int, whiteAtBottom: Boolean): String =
        if (whiteAtBottom) "${'a' + col}${8 - row}" else "${'h' - col}${row + 1}"

    /** [area] limited to a [w]x[h] screen, or null when nothing is left. */
    fun clamp(area: Area, w: Int, h: Int): Area? {
        val c = Area(area.left.coerceIn(0, w), area.top.coerceIn(0, h), area.right.coerceIn(0, w), area.bottom.coerceIn(0, h))
        return c.takeIf { it.width > 0 && it.height > 0 }
    }
}
