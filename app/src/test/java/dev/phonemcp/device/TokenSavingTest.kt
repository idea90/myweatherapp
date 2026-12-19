package dev.phonemcp.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenSavingTest {
    /** A 160x160 frame of a 1600x1600 screen: an 8x8 board of 20 px cells, plain squares. */
    private fun board(pieces: Set<Pair<Int, Int>>): Frame {
        val w = 160
        val g = IntArray(w * w) { i -> val x = i % w; val y = i / w; if ((x / 20 + y / 20) % 2 == 0) 200 else 120 }
        for ((r, c) in pieces) for (y in r * 20 + 6 until r * 20 + 14) for (x in c * 20 + 6 until c * 20 + 14)
            g[y * w + x] = if ((x + y) % 2 == 0) 20 else 250 // a piece: lots of contrast
        return Frame(g, w, w, 1600, 1600)
    }

    @Test fun findsTheChangedSquaresOfAMove() {
        val before = board(setOf(6 to 4, 0 to 3)) // e2 pawn, d8 queen
        val after = board(setOf(4 to 4, 0 to 3)) // e2-e4
        val cells = Frames.changedCells(before, after, Area(0, 0, 1600, 1600), 8, 8)
        assertEquals(setOf(6 to 4, 4 to 4), cells.map { it.row to it.col }.toSet())
        assertTrue(cells.first { it.row == 4 }.occupied)
        assertTrue(!cells.first { it.row == 6 }.occupied)
        assertEquals("e2", Frames.chessSquare(6, 4, whiteAtBottom = true))
        assertEquals("e4", Frames.chessSquare(4, 4, whiteAtBottom = true))
        assertEquals("d7", Frames.chessSquare(6, 4, whiteAtBottom = false))
    }

    @Test fun boxesTheChange() {
        val before = board(setOf(6 to 4))
        val after = board(setOf(4 to 4))
        val b = Frames.changedBox(before, after)!!
        assertEquals(Area(860, 860, 940, 1340), b)
        assertNull(Frames.changedBox(before, before))
    }

    @Test fun describesWhatAnActionChanged() {
        assertEquals("App now in front: com.android.settings. New on screen: \"Wi-Fi\" | \"Bluetooth\". 1 earlier item(s) gone.",
            ScreenDiff.summarize(listOf("Search apps", "Clock"), listOf("Clock", "Wi-Fi", "Bluetooth"), "launcher", "com.android.settings"))
        assertTrue(ScreenDiff.summarize(listOf("A"), listOf("A"), "x", "x")!!.startsWith("No text on screen changed"))
        assertEquals("Screen shows: \"A\" | \"B\"", ScreenDiff.summarize(null, listOf("A", "B", "A"), null, "x"))
        assertNull(ScreenDiff.summarize(emptyList(), emptyList(), "x", "x"))
    }
}
