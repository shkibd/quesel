package org.quesel.core.ocr

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class GeometryTest {
    @Test
    fun minimumAreaRectangleRecoversRotatedRectangle() {
        val width = 40.0
        val height = 10.0
        val angle = Math.toRadians(31.0)
        val cx = 200.0
        val cy = 180.0
        val localX = doubleArrayOf(-width / 2, width / 2, width / 2, -width / 2)
        val localY = doubleArrayOf(-height / 2, -height / 2, height / 2, height / 2)
        val xs = DoubleArray(4)
        val ys = DoubleArray(4)
        for (i in 0 until 4) {
            xs[i] = cx + localX[i] * cos(angle) - localY[i] * sin(angle)
            ys[i] = cy + localX[i] * sin(angle) + localY[i] * cos(angle)
        }
        val rect = Geometry.minAreaRect(xs, ys)
        val sides = doubleArrayOf(rect.width, rect.height).sortedArray()
        assertEquals(10.0, sides[0], 1e-6)
        assertEquals(40.0, sides[1], 1e-6)
        assertEquals(400.0, rect.width * rect.height, 1e-6)
    }

    @Test
    fun unclipGrowsEverySideByAreaOverPerimeter() {
        val rect = RotatedRect(cx = 50.0, cy = 60.0, width = 40.0, height = 10.0, angle = 0.0)
        val unclipped = Geometry.unclip(rect, 1.5)
        assertEquals(40.0 * 10.0 * 1.5 / (2.0 * (40.0 + 10.0)), 6.0, 1e-9)
        assertEquals(52.0, unclipped.width, 1e-9)
        assertEquals(22.0, unclipped.height, 1e-9)
    }

    @Test
    fun minimumAreaRectangleMatchesBruteForceOnConvexPolygon() {
        val count = 24
        val xs = DoubleArray(count)
        val ys = DoubleArray(count)
        for (i in 0 until count) {
            val angle = 2.0 * Math.PI * i / count
            val radius = 80.0 + 25.0 * sin(3.0 * angle)
            xs[i] = 300.0 + radius * cos(angle)
            ys[i] = 300.0 + radius * sin(angle)
        }
        val rect = Geometry.minAreaRect(xs, ys)
        var bruteForceArea = Double.MAX_VALUE
        for (i in 0 until count) {
            for (j in i + 1 until count) {
                val ex = xs[j] - xs[i]
                val ey = ys[j] - ys[i]
                val length = kotlin.math.hypot(ex, ey)
                if (length < 1e-12) continue
                val ux = ex / length
                val uy = ey / length
                val vx = -uy
                val vy = ux
                var minU = Double.POSITIVE_INFINITY
                var maxU = Double.NEGATIVE_INFINITY
                var minV = Double.POSITIVE_INFINITY
                var maxV = Double.NEGATIVE_INFINITY
                for (k in 0 until count) {
                    val pu = ux * xs[k] + uy * ys[k]
                    val pv = vx * xs[k] + vy * ys[k]
                    if (pu < minU) minU = pu
                    if (pu > maxU) maxU = pu
                    if (pv < minV) minV = pv
                    if (pv > maxV) maxV = pv
                }
                bruteForceArea = minOf(bruteForceArea, (maxU - minU) * (maxV - minV))
            }
        }
        assertEquals(bruteForceArea, rect.width * rect.height, 1e-6)
    }

    @Test
    fun cornersAreOrderedTopLeftTopRightBottomRightBottomLeft() {
        val xs = floatArrayOf(120f, 20f, 20f, 120f)
        val ys = floatArrayOf(30f, 30f, 90f, 90f)
        Geometry.startAtTopLeft(xs, ys)
        assertArrayEquals(floatArrayOf(20f, 120f, 120f, 20f), xs, 0f)
        assertArrayEquals(floatArrayOf(30f, 30f, 90f, 90f), ys, 0f)
    }

    @Test
    fun slightlyClockwiseTiltedBoxStillStartsTopLeft() {
        // Real box from a launcher label ("Gmail") whose top-right corner is the highest point:
        // choosing the minimum-y corner as the start rotated the crop by 90 degrees.
        val xs = floatArrayOf(290.43f, 290.93f, 190.32f, 189.82f)
        val ys = floatArrayOf(253.03f, 291.94f, 293.37f, 254.46f)
        Geometry.startAtTopLeft(xs, ys)
        assertArrayEquals(floatArrayOf(189.82f, 290.43f, 290.93f, 190.32f), xs, 0f)
        assertArrayEquals(floatArrayOf(254.46f, 253.03f, 291.94f, 293.37f), ys, 0f)
    }
}
