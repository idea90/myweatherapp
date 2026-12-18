package dev.phonemcp.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FramesTest {
    // 180x400 frames of a 720x1600 screen (4 screen pixels per frame pixel).
    private fun frame(fill: (x: Int, y: Int) -> Int) = Frame(IntArray(180 * 400) { fill(it % 180, it / 180) }, 180, 400, 720, 1600)

    private val blank = frame { _, _ -> 200 }

    /** A chess move: two 22x22 squares of a full-width board change. */
    private val moved = frame { x, y -> if ((x in 22 until 44 || x in 66 until 88) && y in 100 until 122) 40 else 200 }

    @Test fun pieceMoveCountsOnTheWholeScreen() {
        val p = Frames.changedPercent(blank, moved)
        assertTrue("got $p", p > 0.2) // the default min_change
        assertEquals(968 * 100.0 / (180 * 400), p, 1e-9)
    }

    @Test fun regionMakesTheSameChangeBigger() {
        val board = Area(0, 360, 720, 1080)
        assertTrue(Frames.changedPercent(blank, moved, board) > 2 * Frames.changedPercent(blank, moved))
    }

    @Test fun changeOutsideRegionIsIgnored() {
        assertEquals(0.0, Frames.changedPercent(blank, moved, Area(0, 1200, 720, 1600)), 0.0)
    }

    @Test fun faintChangesAreIgnored() {
        val glow = frame { x, _ -> if (x < 10) 220 else 200 } // +20 grey, like the border's soft band flashing
        assertEquals(0.0, Frames.changedPercent(blank, glow), 0.0)
    }

    @Test fun edgeBandIsIgnored() {
        val border = frame { x, y -> if (x < 5 || x >= 175 || y < 5 || y >= 395) 0 else 200 }
        assertTrue(Frames.changedPercent(blank, border) > 1)
        assertEquals(0.0, Frames.changedPercent(blank, border, edge = 20), 0.0)
    }

    @Test fun excludedAreasDontCount() {
        // A floating chat window over the top half changes, the app below doesn't.
        val chat = frame { _, y -> if (y < 200) 0 else 200 }
        assertTrue(Frames.changedPercent(blank, chat) > 40)
        assertEquals(0.0, Frames.changedPercent(blank, chat, exclude = listOf(Area(0, 0, 720, 800))), 0.0)
        // Changes outside the hole still count, as a share of what is left.
        val both = frame { x, y -> if (y < 200 || (x < 18 && y >= 200)) 0 else 200 }
        assertEquals(10.0, Frames.changedPercent(blank, both, exclude = listOf(Area(0, 0, 720, 800))), 1e-9)
    }

    @Test fun differentSizesCountAsChanged() {
        val other = Frame(IntArray(180 * 300), 180, 300, 720, 1200)
        assertEquals(100.0, Frames.changedPercent(blank, other), 0.0)
    }

    @Test fun clampKeepsAreasOnScreen() {
        assertEquals(Area(0, 10, 720, 1600), Frames.clamp(Area(-5, 10, 900, 2000), 720, 1600))
        assertNull(Frames.clamp(Area(800, 0, 900, 100), 720, 1600))
    }
}
