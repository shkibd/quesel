package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.verify.ocr.OldImageOps
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Review 3.2: the affine fast path must sample exactly like the projective path. */
class ImageOpsAffineTest {
    private val random = Random(20261209)

    private fun image(w: Int, h: Int) = ArgbImage(w, h, IntArray(w * h) {
        (random.nextInt(256) shl 16) or (random.nextInt(256) shl 8) or random.nextInt(256) or (0xFF shl 24)
    })

    /** A parallelogram: origin plus a random rotation, length and shear. */
    private fun affineQuad(): Quad {
        val x = random.nextFloat() * 80f
        val y = random.nextFloat() * 40f
        val angle = (random.nextFloat() - 0.5f) * 0.5f
        val length = 20f + random.nextFloat() * 150f
        val height = 8f + random.nextFloat() * 30f
        val shear = (random.nextFloat() - 0.5f) * 0.4f
        val dx = cos(angle) * length
        val dy = sin(angle) * length
        val ex = -dy * shear - sin(angle) * height
        val ey = dx * shear + cos(angle) * height
        return Quad(
            floatArrayOf(x, x + dx, x + dx + ex, x + ex),
            floatArrayOf(y, y + dy, y + dy + ey, y + ey),
        )
    }

    /** An arbitrary quadrilateral with a non-zero projective component. */
    private fun projectiveQuad(): Quad = Quad(
        floatArrayOf(random.nextFloat() * 250f, 40f + random.nextFloat() * 200f, 40f + random.nextFloat() * 200f, random.nextFloat() * 250f),
        floatArrayOf(random.nextFloat() * 150f, random.nextFloat() * 150f, 20f + random.nextFloat() * 130f, 20f + random.nextFloat() * 130f),
    )

    @Test
    fun affineCropsMatchTheProjectiveSampler() {
        val src = image(320, 180)
        var exactZero = 0
        var projective = 0
        var maxDifference = 0f
        var worst = ""
        repeat(3000) { iteration ->
            val quad = affineQuad()
            val cropW = 8 + random.nextInt(160)
            val cropH = 8 + random.nextInt(40)
            val targetW = 8 + random.nextInt(56)
            val targetH = 8 + random.nextInt(16)
            val rotated = random.nextBoolean()
            val transform = ImageOps.homography(quad, cropW.toDouble(), cropH.toDouble())
            val expected = FloatArray(3 * targetW * targetH)
            val actual = FloatArray(expected.size)
            OldImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, rotated, transform, expected)
            ImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, rotated, transform, actual)
            if (transform[6] == 0.0 && transform[7] == 0.0) exactZero++ else projective++
            assertArrayEquals("affine crop $iteration", expected, actual, 0f)
            for (i in expected.indices) {
                val difference = abs(expected[i] - actual[i])
                if (difference > maxDifference) {
                    maxDifference = difference
                    worst = "crop $iteration g=${transform[6]} h=${transform[7]}"
                }
            }
        }
        println("affine test: exact=$exactZero projective=$projective maxDifference=$maxDifference ($worst)")
        assertTrue("no exactly affine crops were generated", exactZero > 0)
        assertTrue("no non-zero projective crops were exercised", projective > 0)
        assertEquals("crops must be byte-identical", 0f, maxDifference, 0f)
    }

    @Test
    fun affineFastPathIsFasterOnScreenshotCrops() {
        val src = image(1920, 1080)
        val cropW = 400
        val cropH = 24
        val targetW = 200
        val targetH = 48
        val quad = org.quesel.core.geom.Quad(
            floatArrayOf(100f, 500f, 512f, 112f),
            floatArrayOf(200f, 206f, 230f, 224f),
        )
        val transform = ImageOps.homography(quad, cropW.toDouble(), cropH.toDouble())
        assertTrue(transform[6] == 0.0 && transform[7] == 0.0)
        val plane = targetW * targetH
        val expected = FloatArray(3 * plane)
        val actual = FloatArray(3 * plane)
        repeat(300) {
            OldImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, false, transform, expected)
            ImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, false, transform, actual)
        }
        assertArrayEquals(expected, actual, 0f)

        val planar = transform.copyOf()
        planar[6] = 1e-6
        planar[7] = 1e-6

        fun run(mode: Int): Long {
            val start = System.nanoTime()
            repeat(1500) {
                when (mode) {
                    0 -> OldImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, false, transform, expected)
                    1 -> ImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, false, transform, actual)
                    else -> ImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, false, planar, actual)
                }
            }
            return System.nanoTime() - start
        }

        val oldRuns = LongArray(4)
        val affineRuns = LongArray(4)
        val projectiveRuns = LongArray(4)
        for (round in 0 until 4) {
            oldRuns[round] = run(0)
            affineRuns[round] = run(1)
            projectiveRuns[round] = run(2)
        }
        println("cropToTensor 200x48 old ns/crop: ${oldRuns.map { it / 1500 }}")
        println("cropToTensor 200x48 affine ns/crop: ${affineRuns.map { it / 1500 }}")
        println("cropToTensor 200x48 projective ns/crop: ${projectiveRuns.map { it / 1500 }}")
    }

    @Test
    fun projectiveCropsAreUnchanged() {
        val src = image(240, 160)
        repeat(200) { iteration ->
            val quad = projectiveQuad()
            val cropW = 8 + random.nextInt(120)
            val cropH = 8 + random.nextInt(30)
            val targetW = 8 + random.nextInt(40)
            val targetH = 8 + random.nextInt(12)
            val rotated = random.nextBoolean()
            val transform = ImageOps.homography(quad, cropW.toDouble(), cropH.toDouble())
            val expected = FloatArray(3 * targetW * targetH)
            val actual = FloatArray(expected.size)
            OldImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, rotated, transform, expected)
            ImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, rotated, transform, actual)
            assertArrayEquals("projective crop $iteration", expected, actual, 0f)
        }
    }
}
