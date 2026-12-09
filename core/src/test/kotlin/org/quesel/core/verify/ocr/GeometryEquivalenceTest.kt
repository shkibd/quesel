package org.quesel.core.verify.ocr

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Geometry
import org.quesel.core.ocr.ImageOps
import org.quesel.core.ocr.Quad

/** The sampler, homography and corner-ordering rewrites must be bit-identical on every input. */
class GeometryEquivalenceTest {

    @Test
    fun resizeToBgrTensorMatchesTheBase() {
        val random = Random(1)
        val sizes = listOf(
            1 to 1 to (2 to 2), 3 to 5 to (7 to 2), 100 to 80 to (50 to 40),
            640 to 480 to (320 to 320), 17 to 9 to (9 to 17), 3200 to 160 to (960 to 64),
        )
        for ((srcSize, dstSize) in sizes) {
            val (srcW, srcH) = srcSize
            val (dstW, dstH) = dstSize
            val pixels = IntArray(srcW * srcH) { random.nextInt() }
            val src = ArgbImage(srcW, srcH, pixels)
            val expected = FloatArray(3 * dstW * dstH)
            val actual = FloatArray(3 * dstW * dstH)
            OldImageOps.resizeToBgrTensor(src, dstW, dstH, expected)
            ImageOps.resizeToBgrTensor(src, dstW, dstH, actual)
            assertArrayEquals("resize ${srcW}x$srcH -> ${dstW}x$dstH", expected, actual, 0f)
        }
    }

    @Test
    fun homographyMatchesTheBase() {
        val random = Random(2)
        repeat(300) { round ->
            val quad = randomQuad(random, round)
            val width = 1.0 + random.nextDouble() * 400
            val height = 1.0 + random.nextDouble() * 100
            val expected = OldImageOps.homography(quad, width, height)
            assertArrayEquals("homography $round", expected, ImageOps.homography(quad, width, height), 0.0)
            val scratchMatrix = DoubleArray(72)
            val scratchOut = DoubleArray(8)
            ImageOps.homography(quad, width, height, scratchMatrix, scratchOut)
            assertArrayEquals("homography scratch $round", expected, scratchOut, 0.0)
        }
    }

    @Test
    fun degenerateQuadFallsBackToTheSameAffineMap() {
        val quad = Quad(floatArrayOf(5f, 5f, 5f, 5f), floatArrayOf(5f, 5f, 5f, 5f))
        assertArrayEquals(OldImageOps.homography(quad, 10.0, 10.0), ImageOps.homography(quad, 10.0, 10.0), 0.0)
        val collinear = Quad(floatArrayOf(0f, 10f, 20f, 30f), floatArrayOf(0f, 0f, 0f, 0f))
        assertArrayEquals(OldImageOps.homography(collinear, 7.0, 3.0), ImageOps.homography(collinear, 7.0, 3.0), 0.0)
    }

    @Test
    fun cropToTensorMatchesTheBase() {
        val random = Random(3)
        val cases = listOf(
            Triple(50 to 40, 40 to 30, 30 to 16),
            Triple(2 to 3, 2 to 3, 3 to 2),
            Triple(1 to 1, 1 to 1, 8 to 48),
            Triple(300 to 90, 90 to 300, 200 to 48),
            Triple(13 to 7, 13 to 7, 8 to 8),
        )
        for ((srcSize, cropSize, targetSize) in cases) {
            val src = ArgbImage(srcSize.first, srcSize.second, IntArray(srcSize.first * srcSize.second) { random.nextInt() })
            val quad = randomQuad(random, srcSize.first)
            val transform = OldImageOps.homography(quad, cropSize.first.toDouble(), cropSize.second.toDouble())
            for (rotated in listOf(false, true)) {
                val expected = FloatArray(3 * targetSize.first * targetSize.second)
                val actual = FloatArray(3 * targetSize.first * targetSize.second)
                OldImageOps.cropToTensor(src, cropSize.first, cropSize.second, targetSize.first, targetSize.second,
                    rotated, transform, expected, outOffset = 0, outStride = targetSize.first)
                ImageOps.cropToTensor(src, cropSize.first, cropSize.second, targetSize.first, targetSize.second,
                    rotated, transform, actual)
                assertArrayEquals("crop src=$srcSize crop=$cropSize target=$targetSize rotated=$rotated", expected, actual, 0f)
            }
        }
    }

    @Test
    fun cropToTensorMatchesTheBaseWithAStride() {
        // The dropped outOffset/outStride path must still agree when the stride is the target width.
        val random = Random(4)
        val src = ArgbImage(40, 30, IntArray(40 * 30) { random.nextInt() })
        val quad = Quad(floatArrayOf(2f, 38f, 36f, 4f), floatArrayOf(1f, 3f, 27f, 25f))
        val transform = OldImageOps.homography(quad, 30.0, 20.0)
        val expected = FloatArray(3 * 20 * 10)
        val actual = FloatArray(3 * 20 * 10)
        OldImageOps.cropToTensor(src, 30, 20, 10, 20, false, transform, expected, 0, 10)
        ImageOps.cropToTensor(src, 30, 20, 10, 20, false, transform, actual)
        assertArrayEquals("strided crop", expected, actual, 0f)
    }

    @Test
    fun startAtTopLeftMatchesTheBase() {
        val random = Random(5)
        repeat(2000) { round ->
            val xs = FloatArray(4) { random.nextInt(5).toFloat() }
            val ys = FloatArray(4) { random.nextInt(5).toFloat() }
            if (round % 7 == 0) xs[3] = xs[0]
            val expectedX = xs.copyOf()
            val expectedY = ys.copyOf()
            OldGeometry.startAtTopLeft(expectedX, expectedY)
            Geometry.startAtTopLeft(xs, ys)
            assertArrayEquals("xs $round", expectedX, xs, 0f)
            assertArrayEquals("ys $round", expectedY, ys, 0f)
        }
    }

    private fun randomQuad(random: Random, seed: Int): Quad {
        if (seed % 11 == 0) {
            val x = random.nextFloat() * 50f
            val y = random.nextFloat() * 50f
            return Quad(floatArrayOf(x, x, x, x), floatArrayOf(y, y, y, y))
        }
        return Quad(FloatArray(4) { random.nextFloat() * 100f }, FloatArray(4) { random.nextFloat() * 100f })
    }
}
