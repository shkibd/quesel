package org.quesel.core.geom

import org.junit.Assert.assertEquals
import org.junit.Test

class BoxTest {
    @Test
    fun aBoxInsideTheImageIsUnchanged() {
        val box = Box(10f, 20f, 30f, 40f)
        assertEquals(box, box.clamp(100, 100))
    }

    @Test
    fun aBoxFullyPastTheRightEdgeBecomesASliverAtTheEdge() {
        val box = Box(200f, 0f, 300f, 100f)
        assertEquals(Box(99f, 0f, 100f, 100f), box.clamp(100, 100))
    }

    @Test
    fun aBoxFullyPastTheLeftOrTopEdgeIsNotInverted() {
        assertEquals(Box(0f, 0f, 1f, 1f), Box(-50f, -50f, -30f, -30f).clamp(100, 100))
        assertEquals(Box(0f, 10f, 1f, 30f), Box(-50f, 10f, -30f, 30f).clamp(100, 100))
        assertEquals(Box(10f, 0f, 30f, 1f), Box(10f, -50f, 30f, -30f).clamp(100, 100))
    }

    @Test
    fun aBoxFullyPastTheBottomEdgeBecomesASliverAtTheEdge() {
        assertEquals(Box(10f, 99f, 30f, 100f), Box(10f, 200f, 30f, 300f).clamp(100, 100))
    }

    @Test
    fun anEdgeJustPastTheLastPixelDoesNotThrow() {
        // left = width - 0.5 clamps to width - 1, and the right edge to width.
        assertEquals(Box(99f, 0f, 100f, 20f), Box(99.5f, 0f, 120f, 20f).clamp(100, 100))
    }

    @Test
    fun anAlreadyInvertedBoxIsMadeValid() {
        val clamped = Box(50f, 50f, 10f, 10f).clamp(100, 100)
        assertEquals(Box(50f, 50f, 51f, 51f), clamped)
    }

    @Test
    fun aOnePixelImageStillClamps() {
        assertEquals(Box(0f, 0f, 1f, 1f), Box(-10f, -10f, 10f, 10f).clamp(1, 1))
    }
}
