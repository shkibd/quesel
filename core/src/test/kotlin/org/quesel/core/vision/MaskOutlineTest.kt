package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MaskOutlineTest {
    private fun grid(w: Int, h: Int, inside: (Int, Int) -> Boolean) =
        FloatArray(w * h) { i -> if (inside(i % w, i / w)) 1f else -1f }

    private fun trace(w: Int, h: Int, inside: (Int, Int) -> Boolean) = checkNotNull(MaskOutline.trace(grid(w, h, inside), w, h))

    private fun bounds(loop: FloatArray) = ObjectOutline(loop, 1f).box

    @Test
    fun squareGivesOneLoopHalfwayBetweenCells() {
        val loop = trace(20, 20) { x, y -> x in 5..14 && y in 5..14 }
        // Logits +1 inside, -1 outside: the zero crossing sits half a cell outside the last inside cell.
        val b = bounds(loop)
        assertEquals(4.5f, b.left, 1e-4f); assertEquals(4.5f, b.top, 1e-4f)
        assertEquals(14.5f, b.right, 1e-4f); assertEquals(14.5f, b.bottom, 1e-4f)
        assertEquals(100f, abs(MaskOutline.signedArea(loop)), 2f)
    }

    @Test
    fun holeAndSmallerPartsAreLeftOut() {
        val loop = trace(40, 30) { x, y -> (x in 3..20 && y in 3..20 && !(x in 5..18 && y in 5..18)) || (x in 26..30 && y in 5..14) }
        val b = bounds(loop)
        assertEquals(2.5f, b.left, 1e-4f); assertEquals(20.5f, b.right, 1e-4f)
        assertEquals("the outer edge, not the hole", 324f, abs(MaskOutline.signedArea(loop)), 2f)
    }

    @Test
    fun aMaskCutByTheGridStillCloses() {
        val b = bounds(trace(20, 20) { x, _ -> x < 6 })
        assertTrue(b.left < 0f && b.top < 0f && b.bottom > 19f)
        assertEquals(5.5f, b.right, 1e-4f)
    }

    @Test
    fun saddleCellsStillGiveAClosedLoop() {
        // Two squares touching at a corner: the cell between them is a saddle.
        val loop = trace(12, 12) { x, y -> (x in 2..5 && y in 2..5) || (x in 6..9 && y in 6..9) }
        assertTrue(abs(MaskOutline.signedArea(loop)) >= 15f)
        for (i in 0 until loop.size / 2) {
            val j = (i + 1) % (loop.size / 2)
            assertTrue("neighbouring points are at most a cell apart", abs(loop[2 * i] - loop[2 * j]) <= 1f && abs(loop[2 * i + 1] - loop[2 * j + 1]) <= 1f)
        }
    }

    @Test
    fun emptyMaskGivesNothing() {
        assertNull(MaskOutline.trace(grid(10, 10) { _, _ -> false }, 10, 10))
    }

    @Test
    fun aLaterPlaneIsReadFromItsOffset() {
        val planes = grid(10, 10) { _, _ -> false } + grid(10, 10) { x, y -> x in 2..4 && y in 2..4 }
        assertNotNull(MaskOutline.trace(planes, 10, 10, offset = 100))
    }

    @Test
    fun hullOfAConcaveShapeIsItsConvexCover() {
        val corner = trace(20, 20) { x, y -> x in 2..15 && y in 2..15 && !(x > 8 && y > 8) }
        val hull = MaskOutline.hull(corner)
        val area = abs(MaskOutline.signedArea(corner))
        assertTrue(abs(MaskOutline.signedArea(hull)) > area + 15f)
        assertTrue(MaskOutline.perimeter(hull) < MaskOutline.perimeter(corner))
    }

    @Test
    fun containsFollowsTheEdgeNotTheBox() {
        val corner = trace(20, 20) { x, y -> x in 2..15 && y in 2..15 && !(x > 8 && y > 8) }
        assertTrue(MaskOutline.contains(corner, 5f, 12f))
        assertFalse("inside the box, outside the shape", MaskOutline.contains(corner, 12f, 12f))
    }

    @Test
    fun toFrameMapsCellCentresAndStaysOnTheFrame() {
        val out = MaskOutline.toFrame(floatArrayOf(0f, 0f, 9f, 19f, -0.7f, 20f), 10, 20, 100, 400)
        assertEquals(listOf(5f, 10f, 95f, 390f, 0f, 400f), out.toList())
    }

    @Test
    fun aSimplerLineStaysCloseToTheOldOne() {
        val circle = FloatArray(800) { i -> if (i % 2 == 0) 100 * kotlin.math.cos(i * Math.PI / 400).toFloat() else 100 * kotlin.math.sin((i - 1) * Math.PI / 400).toFloat() }
        val few = MaskOutline.simplify(circle, 0.5f)
        assertTrue("${few.size / 2} points", few.size / 2 in 12..60)
        assertEquals(abs(MaskOutline.signedArea(circle)), abs(MaskOutline.signedArea(few)), 350f)
        val square = floatArrayOf(0f, 0f, 5f, 0f, 10f, 0f, 10f, 10f, 0f, 10f, 0f, 5f)
        assertEquals(listOf(0f, 0f, 10f, 0f, 10f, 10f, 0f, 10f), MaskOutline.simplify(square, 0.1f).toList())
    }
}
