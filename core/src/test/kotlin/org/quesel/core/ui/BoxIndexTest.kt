package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** [BoxIndex] must answer exactly what a test of every box (the old full scan) answers. */
class BoxIndexTest {
    /** The previous implementation: one point-in-rect test per box. */
    private fun fullScan(boxes: List<FloatArray>, x: Float, y: Float): Boolean =
        boxes.any { b -> b[0] <= x && x < b[2] && b[1] <= y && y < b[3] }

    @Test
    fun randomBoxesAndPointsAgreeWithTheFullScan() {
        val random = Random(424242)
        repeat(200) { round ->
            val boxes = List(random.nextInt(0, 60)) {
                val left = random.nextFloat() * 400f - 100f
                val top = random.nextFloat() * 400f - 100f
                floatArrayOf(left, top, left + random.nextFloat() * 120f, top + random.nextFloat() * 120f)
            }
            val index = BoxIndex(boxes, 16f)
            repeat(500) {
                val x = random.nextFloat() * 400f - 100f
                val y = random.nextFloat() * 400f - 100f
                assertEquals("round $round at $x,$y", fullScan(boxes, x, y), index.contains(x, y))
            }
        }
    }

    @Test
    fun edgesFollowRectFContains() {
        val index = BoxIndex(listOf(floatArrayOf(10f, 20f, 30f, 40f)), 8f)
        assertTrue(index.contains(10f, 20f))
        assertTrue(index.contains(29.9f, 39.9f))
        assertFalse("right edge is exclusive", index.contains(30f, 25f))
        assertFalse("bottom edge is exclusive", index.contains(15f, 40f))
        assertFalse(index.contains(9.9f, 25f))
        assertFalse(index.contains(20f, 19.9f))
    }

    @Test
    fun emptyIndexContainingNothing() {
        val index = BoxIndex(emptyList(), 16f)
        assertFalse(index.contains(0f, 0f))
    }

    @Test
    fun aBoxSpanningManyRowsIsFoundOnEachOfThem() {
        val tall = floatArrayOf(0f, 0f, 100f, 1000f)
        val index = BoxIndex(listOf(tall), 16f)
        for (y in 0 until 1000 step 37) assertTrue("y=$y", index.contains(50f, y.toFloat()))
    }
}
