package org.quesel.core.geom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Slanted text: when a line counts as slanted, and the geometry of its turned box. */
class TurnedBoxTest {
    /** A [w] x [h] line whose top-left corner is at ([x], [y]), turned about it by [deg] degrees. */
    private fun quad(x: Float, y: Float, w: Float, h: Float, deg: Double): Quad {
        val c = cos(Math.toRadians(deg)).toFloat(); val s = sin(Math.toRadians(deg)).toFloat()
        val px = floatArrayOf(0f, w, w, 0f); val py = floatArrayOf(0f, 0f, h, h)
        return Quad(FloatArray(4) { x + px[it] * c - py[it] * s }, FloatArray(4) { y + px[it] * s + py[it] * c })
    }

    @Test fun uprightTextIsNotTurned() {
        assertNull(quad(10f, 20f, 500f, 40f, 0.0).turned())
        assertNull("one pixel of rounding", Quad(floatArrayOf(0f, 60f, 60f, 0f), floatArrayOf(0f, 1f, 31f, 30f)).turned())
        assertNull("a point", Quad(FloatArray(4), FloatArray(4)).turned())
    }

    @Test fun aSmallAngleCountsOnALongLineOnly() {
        assertNull(quad(0f, 0f, 80f, 40f, 1.0).turned())
        assertNotNull(quad(0f, 0f, 900f, 40f, 1.0).turned())
    }

    @Test fun theBoxHasTheLinesOwnSizeAndAngle() {
        for (deg in listOf(-60.0, -12.0, 5.0, 30.0, 90.0, 170.0, 180.0)) {
            val q = quad(300f, 200f, 240f, 32f, deg)
            val b = q.turned() ?: throw AssertionError("$deg degrees is slanted")
            assertEquals(240f, b.width, 0.01f)
            assertEquals(32f, b.height, 0.01f)
            assertEquals("$deg", cos(Math.toRadians(deg)), cos(b.angle.toDouble()), 1e-4)
            assertEquals("$deg", sin(Math.toRadians(deg)), sin(b.angle.toDouble()), 1e-4)
            val c = b.corners()
            for (i in 0 until 4) { assertEquals(q.xs[i], c[2 * i], 0.02f); assertEquals(q.ys[i], c[2 * i + 1], 0.02f) }
            val want = q.bounds(); val got = b.bounds().toFloatArray()
            for (i in 0 until 4) assertEquals(want[i], got[i], 0.02f)
        }
    }

    @Test fun gapsAreMeasuredAlongTheText() {
        val b = TurnedBox(100f, 100f, 80f, 20f, (PI / 2).toFloat()) // the text runs down
        assertEquals(0f, b.gapAlong(100f, 139f), 0.001f)
        assertEquals(10f, b.gapAlong(100f, 150f), 0.001f)
        assertEquals(0f, b.gapAcross(109f, 100f), 0.001f)
        assertEquals(15f, b.gapAcross(125f, 100f), 0.001f)
    }

    @Test fun partsLieOnTheLine() {
        val line = quad(50f, 60f, 200f, 30f, 25.0).turned() ?: throw AssertionError("slanted")
        val first = line.part(0f, 0.25f); val last = line.part(0.75f, 1f)
        assertEquals(50f, first.width, 0.01f); assertEquals(30f, first.height, 0f)
        val whole = line.corners(); val a = first.corners(); val z = last.corners()
        assertEquals(whole[0], a[0], 0.02f); assertEquals(whole[1], a[1], 0.02f) // the line's start
        assertEquals(whole[4], z[4], 0.02f); assertEquals(whole[5], z[5], 0.02f) // and its end
    }
}
