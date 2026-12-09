package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

/** The packed geometry paths used by the detection hot loop, without a model. */
class GeometryPackedTest {
    @Test
    fun packedMinimumAreaRectangleMatchesTheDoublePath() {
        // The detection path passes component coordinates as two IntArrays; the interior point
        // must not change the rectangle.
        val xs = intArrayOf(2, 6, 6, 2, 4)
        val ys = intArrayOf(2, 2, 6, 6, 4)
        val packed = Geometry.minAreaRect(xs, ys, xs.size)
        val doubles = Geometry.minAreaRect(
            DoubleArray(xs.size) { xs[it].toDouble() },
            DoubleArray(ys.size) { ys[it].toDouble() },
        )
        assertEquals(doubles.cx, packed.cx, 1e-9)
        assertEquals(doubles.cy, packed.cy, 1e-9)
        assertEquals(doubles.width, packed.width, 1e-9)
        assertEquals(doubles.height, packed.height, 1e-9)
    }

    @Test
    fun aDegenerateQuadFallsBackToAnAffineMapAndSamplesSafely() {
        val quad = Quad(floatArrayOf(5f, 5f, 5f, 5f), floatArrayOf(5f, 5f, 5f, 5f))
        val transform = ImageOps.homography(quad, 10.0, 10.0)
        assertEquals(5.0, transform[2], 1e-9)
        assertEquals(5.0, transform[5], 1e-9)
        val src = ArgbImage(10, 10, IntArray(100) { 0xFF112233.toInt() })
        val out = FloatArray(3 * 2 * 2)
        ImageOps.cropToTensor(src, cropW = 10, cropH = 10, targetW = 2, targetH = 2, rotated = false, transform = transform, out = out)
        // Every sample is the one point the affine fallback maps to; the crop is still in bounds.
        assertEquals(0x33 / 127.5f - 1f, out[0], 1e-6f)
        assertEquals(out[0], out[3], 0f)
    }
}
