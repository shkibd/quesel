package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.geom.TurnedBox
import kotlin.math.cos
import kotlin.math.sin

class WordHitTest {
    private class W(val box: TurnedBox, val line: Int)

    /** Two lines of three words, each 80 x 30 with 10 between them, 50 apart, turned by [deg] about the origin. */
    private fun page(deg: Double): List<W> {
        val a = Math.toRadians(deg).toFloat()
        return List(6) { i ->
            val (x, y) = turn(50f + 90f * (i % 3), 20f + 50f * (i / 3), a)
            W(TurnedBox(x, y, 80f, 30f, a), i / 3)
        }
    }

    private fun turn(x: Float, y: Float, a: Float) = Pair(x * cos(a) - y * sin(a), x * sin(a) + y * cos(a))

    private fun hit(deg: Double, x: Float, y: Float, pad: Float = 0f, nearest: Boolean = false): Int {
        val (px, py) = turn(x, y, Math.toRadians(deg).toFloat())
        return WordHit.at(page(deg), px, py, pad, nearest, { it.box }, { it.line })
    }

    @Test fun theSameWordsAreHitAtEveryAngle() {
        for (deg in listOf(0.0, 8.0, -35.0, 90.0, 179.0)) {
            for (i in 0 until 6) assertEquals("$deg", i, hit(deg, 50f + 90f * (i % 3), 20f + 50f * (i / 3)))
            assertEquals("between the lines at $deg", -1, hit(deg, 50f, 45f))
            assertEquals("between words at $deg", -1, hit(deg, 95f, 20f))
        }
    }

    @Test fun thePadTakesTheCloserWord() {
        assertEquals(0, hit(12.0, 94f, 20f, pad = 6f))
        assertEquals(1, hit(12.0, 96f, 20f, pad = 6f))
        assertEquals(-1, hit(12.0, 95f, 20f, pad = 4f))
    }

    @Test fun aDragOffTheWordsStaysOnTheNearestLine() {
        for (deg in listOf(0.0, 20.0, -70.0)) {
            assertEquals("past the end of line one at $deg", 2, hit(deg, 900f, 22f, nearest = true))
            assertEquals("below the last line at $deg", 4, hit(deg, 140f, 300f, nearest = true))
            assertEquals("before line two at $deg", 3, hit(deg, -400f, 70f, nearest = true))
        }
        assertEquals(-1, WordHit.at(emptyList<W>(), 1f, 1f, 5f, true, { it.box }, { it.line }))
    }
}
