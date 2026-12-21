package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.quesel.core.geom.Box
import org.junit.Test
import kotlin.math.abs

class MaskOutlineTest {
    private fun grid(w: Int, h: Int, inside: (Int, Int) -> Boolean) =
        FloatArray(w * h) { i -> if (inside(i % w, i / w)) 1f else -1f }

    private fun bounds(loop: FloatArray): FloatArray {
        val xs = loop.filterIndexed { i, _ -> i % 2 == 0 }
        val ys = loop.filterIndexed { i, _ -> i % 2 == 1 }
        return floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
    }

    @Test
    fun squareGivesOneLoopHalfwayBetweenCells() {
        val loops = MaskOutline.trace(grid(20, 20) { x, y -> x in 5..14 && y in 5..14 }, 20, 20)
        assertEquals(1, loops.size)
        val b = bounds(loops[0])
        // Logits +1 inside, -1 outside: the zero crossing sits half a cell outside the last inside cell.
        assertEquals(4.5f, b[0], 1e-4f); assertEquals(4.5f, b[1], 1e-4f)
        assertEquals(14.5f, b[2], 1e-4f); assertEquals(14.5f, b[3], 1e-4f)
        assertEquals(100f, abs(MaskOutline.signedArea(loops[0])), 2f)
    }

    @Test
    fun holeIsDroppedAndSpeckFiltered() {
        val g = grid(30, 30) { x, y ->
            val ring = x in 3..20 && y in 3..20 && !(x in 8..14 && y in 8..14)
            ring || (x == 26 && y == 26)
        }
        val loops = MaskOutline.trace(g, 30, 30)
        assertEquals(1, loops.size)
        val b = bounds(loops[0])
        assertEquals(2.5f, b[0], 1e-4f); assertEquals(20.5f, b[2], 1e-4f)
    }

    @Test
    fun twoPartsBothKeptLargestFirst() {
        val g = grid(40, 20) { x, y -> (x in 2..15 && y in 2..15) || (x in 25..34 && y in 5..14) }
        val loops = MaskOutline.trace(g, 40, 20)
        assertEquals(2, loops.size)
        assertTrue(abs(MaskOutline.signedArea(loops[0])) > abs(MaskOutline.signedArea(loops[1])))
    }

    @Test
    fun windowClipsALeakingMask() {
        val g = grid(40, 20) { _, y -> y in 5..14 }
        val loops = MaskOutline.trace(g, 40, 20, window = Box(10f, 0f, 20f, 19f))
        assertEquals(1, loops.size)
        val b = bounds(loops[0])
        assertTrue(b[0] >= 9f && b[2] <= 22f)
    }

    @Test
    fun saddleCellsStillCloseEveryLoop() {
        // A checkerboard corner pattern produces saddle cells; every traced loop must close.
        val g = grid(12, 12) { x, y -> (x in 2..5 && y in 2..5) || (x in 6..9 && y in 6..9) }
        val loops = MaskOutline.trace(g, 12, 12, minShare = 0f)
        assertTrue(loops.isNotEmpty())
        val total = loops.sumOf { abs(MaskOutline.signedArea(it)).toDouble() }
        assertEquals(32.0, total, 3.0)
    }

    @Test
    fun emptyMaskGivesNothing() {
        assertTrue(MaskOutline.trace(grid(10, 10) { _, _ -> false }, 10, 10).isEmpty())
    }

    @Test
    fun toFrameMapsCellCentres() {
        val out = MaskOutline.toFrame(listOf(floatArrayOf(0f, 0f, 9f, 19f)), 10, 20, 100, 400)
        assertEquals(5f, out[0][0], 1e-4f); assertEquals(10f, out[0][1], 1e-4f)
        assertEquals(95f, out[0][2], 1e-4f); assertEquals(390f, out[0][3], 1e-4f)
    }
}
