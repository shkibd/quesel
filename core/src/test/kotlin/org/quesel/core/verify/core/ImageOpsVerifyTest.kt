package org.quesel.core.verify.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.ImageOps
import java.util.Random
import kotlin.math.abs
import kotlin.math.floor

/**
 * Independent verification of review 3.2: the affine fast path must produce the same tensor as
 * the projective sampler at 0e8c998 for every transform it accepts, including near-affine ones
 * with the projective terms at the epsilon threshold.
 */
class ImageOpsVerifyTest {
    /** `ImageOps.cropToTensor` at 0e8c998, kept verbatim (bilinear copied from geom/Sampler.kt). */
    private object Base {
        private const val REC_SCALE = 1.0f / 127.5f

        fun crop(
            src: ArgbImage,
            cropW: Int,
            cropH: Int,
            targetW: Int,
            targetH: Int,
            rotated: Boolean,
            transform: DoubleArray,
            out: FloatArray,
        ) {
            val plane = targetH * targetW
            val scaleX = if (rotated) cropH.toDouble() / targetW else cropW.toDouble() / targetW
            val scaleY = if (rotated) cropW.toDouble() / targetH else cropH.toDouble() / targetH
            val srcW = src.width
            val srcH = src.height
            val srcPixels = src.pixels
            val maxX = srcW - 1
            val maxY = srcH - 1
            var index = 0
            for (ty in 0 until targetH) {
                val cy = (ty + 0.5) * scaleY - 0.5
                for (tx in 0 until targetW) {
                    val cx = (tx + 0.5) * scaleX - 0.5
                    val ox: Double
                    val oy: Double
                    if (rotated) {
                        ox = cropW - 1.0 - cy
                        oy = cx
                    } else {
                        ox = cx
                        oy = cy
                    }
                    val denominator = transform[6] * ox + transform[7] * oy + 1.0
                    var sx = (transform[0] * ox + transform[1] * oy + transform[2]) / denominator
                    var sy = (transform[3] * ox + transform[4] * oy + transform[5]) / denominator
                    if (sx < 0.0) sx = 0.0 else if (sx > maxX) sx = maxX.toDouble()
                    if (sy < 0.0) sy = 0.0 else if (sy > maxY) sy = maxY.toDouble()
                    val ix = floor(sx).toInt()
                    val iy = floor(sy).toInt()
                    val ix1 = if (ix < maxX) ix + 1 else maxX
                    val iy1 = if (iy < maxY) iy + 1 else maxY
                    val fx = (sx - ix).toFloat()
                    val fy = (sy - iy).toFloat()
                    val row0 = iy * srcW
                    val row1 = iy1 * srcW
                    val p00 = srcPixels[row0 + ix]
                    val p10 = srcPixels[row0 + ix1]
                    val p01 = srcPixels[row1 + ix]
                    val p11 = srcPixels[row1 + ix1]
                    out[index] = bilinear(p00, p10, p01, p11, 0, fx, fy) * REC_SCALE - 1.0f
                    out[index + plane] = bilinear(p00, p10, p01, p11, 8, fx, fy) * REC_SCALE - 1.0f
                    out[index + 2 * plane] = bilinear(p00, p10, p01, p11, 16, fx, fy) * REC_SCALE - 1.0f
                    index++
                }
            }
        }

        private fun bilinear(p00: Int, p10: Int, p01: Int, p11: Int, shift: Int, fx: Float, fy: Float): Float {
            val c00 = (p00 ushr shift) and 0xFF
            val c10 = (p10 ushr shift) and 0xFF
            val c01 = (p01 ushr shift) and 0xFF
            val c11 = (p11 ushr shift) and 0xFF
            val top = c00 + (c10 - c00) * fx
            val bottom = c01 + (c11 - c01) * fx
            return top + (bottom - top) * fy
        }
    }

    private fun image(random: Random, w: Int, h: Int) = ArgbImage(
        w,
        h,
        IntArray(w * h) {
            (random.nextInt(256) shl 16) or (random.nextInt(256) shl 8) or random.nextInt(256) or (-0x1000000)
        },
    )

    private fun compare(
        src: ArgbImage,
        cropW: Int,
        cropH: Int,
        targetW: Int,
        targetH: Int,
        rotated: Boolean,
        transform: DoubleArray,
        label: String,
    ) {
        val expected = FloatArray(3 * targetW * targetH)
        val actual = FloatArray(expected.size)
        Base.crop(src, cropW, cropH, targetW, targetH, rotated, transform, expected)
        ImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, rotated, transform, actual)
        assertArrayEquals(
            "$label transform=${transform.contentToString()} crop=${cropW}x$cropH target=${targetW}x$targetH rotated=$rotated",
            expected,
            actual,
            0f,
        )
    }

    @Test
    fun exactAffineTransformsAreByteIdentical() {
        val random = Random(20261211)
        val src = image(random, 320, 180)
        repeat(300) {
            val t = DoubleArray(8) {
                (random.nextDouble() * 2.0 - 1.0) * 3.0
            }
            t[6] = 0.0
            t[7] = 0.0
            compare(
                src,
                8 + random.nextInt(200),
                8 + random.nextInt(60),
                1 + random.nextInt(40),
                1 + random.nextInt(20),
                random.nextBoolean(),
                t,
                "exact affine $it",
            )
        }
    }

    @Test
    fun projectiveTransformsAreByteIdentical() {
        val random = Random(20261212)
        val src = image(random, 320, 180)
        repeat(300) {
            val t = DoubleArray(8) { (random.nextDouble() * 2.0 - 1.0) * 0.01 }
            compare(
                src,
                8 + random.nextInt(200),
                8 + random.nextInt(60),
                1 + random.nextInt(40),
                1 + random.nextInt(20),
                random.nextBoolean(),
                t,
                "projective $it",
            )
        }
    }

    @Test
    fun edgeCropsOnePixelCropsAndFlipsAreByteIdentical() {
        val random = Random(20261213)
        val src = image(random, 64, 48)
        // A 1-pixel crop resized to a 1-pixel tensor, a crop touching each edge and a flip
        // (negative x/y scale) are the boundary cases of the sampler.
        compare(src, 1, 1, 1, 1, false, doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0), "1px")
        compare(src, 64, 1, 64, 1, false, doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0), "top row")
        compare(src, 1, 48, 1, 48, false, doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0), "left column")
        compare(src, 64, 48, 32, 24, false, doubleArrayOf(-1.0, 0.0, 63.0, 0.0, 1.0, 0.0, 0.0, 0.0), "flip x")
        compare(src, 64, 48, 32, 24, false, doubleArrayOf(1.0, 0.0, 0.0, 0.0, -1.0, 47.0, 0.0, 0.0), "flip y")
        compare(src, 64, 48, 32, 24, true, doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0), "rotated")
        compare(src, 64, 48, 1, 1, false, doubleArrayOf(63.0, 0.0, 0.0, 0.0, 47.0, 0.0, 0.0, 0.0), "whole image to 1px")
    }

    @Test
    fun nearAffineRandomTransformsAreByteIdentical() {
        val random = Random(20261214)
        val src = image(random, 300, 200)
        repeat(500) {
            val t = DoubleArray(8) { (random.nextDouble() * 2.0 - 1.0) * src.width }
            // Tiny but non-zero projective terms are not exactly zero and take the projective
            // path; the tensor must still match the base for every input.
            t[6] = (random.nextDouble() * 2.0 - 1.0) * 1e-14
            t[7] = (random.nextDouble() * 2.0 - 1.0) * 1e-14
            compare(
                src,
                8 + random.nextInt(250),
                8 + random.nextInt(150),
                1 + random.nextInt(32),
                1 + random.nextInt(16),
                random.nextBoolean(),
                t,
                "near affine $it",
            )
        }
    }

    @Test
    fun projectiveTermsAtTheThresholdTakeTheProjectivePath() {
        // A 1:1 crop whose affine x coordinate is exactly k + 0.5. With g = 1e-14 the projective
        // denominator is 1 + k*1e-14; at k ~ 2000 the quotient moves sx left by ~4e-8 px. The
        // terms are not exactly zero, so the fast path must not run and the base's result is
        // reproduced byte for byte.
        val src = image(Random(20261215), 3000, 8)
        val transform = doubleArrayOf(1.0, 0.0, 0.5, 0.0, 1.0, 0.0, 1e-14, 0.0)
        val expected = FloatArray(3 * 3000 * 8)
        val actual = FloatArray(expected.size)
        Base.crop(src, 3000, 8, 3000, 8, false, transform, expected)
        ImageOps.cropToTensor(src, 3000, 8, 3000, 8, false, transform, actual)
        var first = -1
        for (i in expected.indices) {
            if (expected[i] != actual[i]) {
                first = i
                break
            }
        }
        assertEquals("projective path changed tensor[$first]: ${expected.getOrNull(first)} vs ${actual.getOrNull(first)}", -1, first)
    }

    @Test
    fun theFastPathIsTakenOnlyForExactlyZeroTerms() {
        org.junit.Assert.assertTrue("exact zero is accepted", abs(0.0) <= ImageOps.AFFINE_EPS)
        org.junit.Assert.assertFalse("1e-14 is not exactly zero", abs(1e-14) <= ImageOps.AFFINE_EPS)
    }
}
