package org.quesel.core.verify.ocr

import java.util.Random
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Fixtures
import org.quesel.core.ocr.ImageOps
import org.quesel.core.ocr.Models
import org.quesel.core.ocr.PaddleRecognizer
import org.quesel.core.ocr.Quad

/**
 * Review 3.6.3: hoisting the affine branch and sampling all three channels in one pass must be
 * bit-identical to the old per-channel bilinear calls. The old code is copied unchanged in
 * [OldHotImageOps].
 */
class HotImageOpsEquivalenceTest {
    private val random = Random(20261211)

    @Test
    fun randomCropsMatchTheOldImplementation() {
        var affine = 0
        var projective = 0
        for (size in listOf(1 to 1, 3 to 5, 100 to 80, 384 to 288, 3200 to 160)) {
            val src = image(size.first, size.second)
            repeat(300) { round ->
                val quad = randomQuad(size.first.toFloat(), size.second.toFloat())
                val cropW = 1 + random.nextInt(200)
                val cropH = 1 + random.nextInt(120)
                val targetW = 1 + random.nextInt(120)
                val targetH = 1 + random.nextInt(48)
                val rotated = random.nextBoolean()
                val transform = ImageOps.homography(quad, cropW.toDouble(), cropH.toDouble())
                val expected = FloatArray(3 * targetW * targetH)
                val actual = FloatArray(expected.size)
                OldHotImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, rotated, transform, expected)
                ImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, rotated, transform, actual)
                assertArrayEquals("random crop $size/$round", expected, actual, 0f)
                if (transform[6] == 0.0 && transform[7] == 0.0) affine++ else projective++
            }
        }
        println("cropToTensor random: affine=$affine projective=$projective bit-identical")
        assertTrue("no affine crops", affine > 0)
        assertTrue("no projective crops", projective > 0)
    }

    @Test
    fun fixtureCropsMatchTheOldImplementation() {
        assumeTrue("fixture images are missing", Fixtures.file("ocr/images/manifest.json").isFile)
        var checked = 0
        for (entry in Fixtures.loadManifest()) {
            val src = Fixtures.loadImage("ocr/images/${entry.image}")
            for (box in entry.lines) {
                val (quad, cropW, cropH, rotated, targetW) = fixtureCrop(box.box)
                val transform = ImageOps.homography(quad, cropW.toDouble(), cropH.toDouble())
                val expected = FloatArray(3 * targetW * 48)
                val actual = FloatArray(expected.size)
                OldHotImageOps.cropToTensor(src, cropW, cropH, targetW, 48, rotated, transform, expected)
                ImageOps.cropToTensor(src, cropW, cropH, targetW, 48, rotated, transform, actual)
                assertArrayEquals("${entry.image} ${box.text}", expected, actual, 0f)
                checked++
                // Nudge one corner so the same fixture crop also takes the projective path.
                val perturbed = Quad(quad.xs.copyOf(), quad.ys.copyOf())
                perturbed.xs[2] += 0.37f
                perturbed.ys[1] -= 0.21f
                val projective = ImageOps.homography(perturbed, cropW.toDouble(), cropH.toDouble())
                OldHotImageOps.cropToTensor(src, cropW, cropH, targetW, 48, rotated, projective, expected)
                ImageOps.cropToTensor(src, cropW, cropH, targetW, 48, rotated, projective, actual)
                assertArrayEquals("${entry.image} ${box.text} projective", expected, actual, 0f)
                checked++
            }
        }
        println("cropToTensor fixture boxes: $checked crops bit-identical")
        assertTrue("no fixture boxes", checked > 0)
    }

    @Test
    fun detectedQuadsMatchTheOldImplementation() {
        assumeTrue("OCR fixtures are missing (run tools/fetch_test_models.sh)", Models.available)
        var checked = 0
        for (entry in Fixtures.loadManifest()) {
            val src = Fixtures.loadImage("ocr/images/${entry.image}")
            for (quad in Models.detector.detect(src)) {
                val top = hypot((quad.xs[1] - quad.xs[0]).toDouble(), (quad.ys[1] - quad.ys[0]).toDouble())
                val bottom = hypot((quad.xs[2] - quad.xs[3]).toDouble(), (quad.ys[2] - quad.ys[3]).toDouble())
                val left = hypot((quad.xs[3] - quad.xs[0]).toDouble(), (quad.ys[3] - quad.ys[0]).toDouble())
                val right = hypot((quad.xs[2] - quad.xs[1]).toDouble(), (quad.ys[2] - quad.ys[1]).toDouble())
                val cropW = max(1, max(top, bottom).roundToInt())
                val cropH = max(1, max(left, right).roundToInt())
                val rotated = cropH.toDouble() >= 1.5 * cropW
                val targetW = PaddleRecognizer.recWidth(quad)
                val transform = ImageOps.homography(quad, cropW.toDouble(), cropH.toDouble())
                val expected = FloatArray(3 * targetW * 48)
                val actual = FloatArray(expected.size)
                OldHotImageOps.cropToTensor(src, cropW, cropH, targetW, 48, rotated, transform, expected)
                ImageOps.cropToTensor(src, cropW, cropH, targetW, 48, rotated, transform, actual)
                assertArrayEquals("${entry.image} detected quad $checked", expected, actual, 0f)
                checked++
            }
        }
        println("cropToTensor detected quads: $checked crops bit-identical")
        assertTrue("no detected quads", checked > 0)
    }

    @Test
    fun printsTheCropTimingAndSamplesIdentically() {
        val src = image(1920, 1080)
        val quad = Quad(
            floatArrayOf(100f, 500f, 500f, 100f),
            floatArrayOf(200f, 206f, 230f, 224f),
        )
        val transform = ImageOps.homography(quad, 400.0, 24.0)
        assertEquals(0.0, transform[6], 0.0)
        val plane = 200 * 48
        val expected = FloatArray(3 * plane)
        val actual = FloatArray(3 * plane)
        fun run(old: Boolean): Long {
            val start = System.nanoTime()
            repeat(400) {
                if (old) OldHotImageOps.cropToTensor(src, 400, 24, 200, 48, false, transform, expected)
                else ImageOps.cropToTensor(src, 400, 24, 200, 48, false, transform, actual)
            }
            return System.nanoTime() - start
        }
        repeat(100) { run(true); run(false) } // warm up both JIT paths
        val oldNanos = (0 until 4).minOf { run(true) / 400 }
        val newNanos = (0 until 4).minOf { run(false) / 400 }
        println("cropToTensor 200x48: old=${oldNanos}ns new=${newNanos}ns per crop")
        assertArrayEquals(expected, actual, 0f)
    }

    private fun image(w: Int, h: Int) = ArgbImage(w, h, IntArray(w * h) {
        (random.nextInt(256) shl 16) or (random.nextInt(256) shl 8) or random.nextInt(256) or (0xFF shl 24)
    })

    /** A quadrilateral that sometimes comes out exactly affine and sometimes projective. */
    private fun randomQuad(width: Float, height: Float): Quad {
        if (random.nextBoolean()) {
            val x = random.nextFloat() * width
            val y = random.nextFloat() * height
            val angle = (random.nextFloat() - 0.5f) * 0.6f
            val length = 2f + random.nextFloat() * width
            val boxHeight = 2f + random.nextFloat() * height
            val dx = cos(angle) * length
            val dy = sin(angle) * length
            val ex = -sin(angle) * boxHeight
            val ey = cos(angle) * boxHeight
            return Quad(
                floatArrayOf(x, x + dx, x + dx + ex, x + ex),
                floatArrayOf(y, y + dy, y + dy + ey, y + ey),
            )
        }
        return Quad(
            FloatArray(4) { random.nextFloat() * width },
            FloatArray(4) { random.nextFloat() * height },
        )
    }

    private data class FixtureCrop(
        val quad: Quad,
        val cropW: Int,
        val cropH: Int,
        val rotated: Boolean,
        val targetW: Int,
    )

    private fun fixtureCrop(box: IntArray): FixtureCrop {
        val left = box[0].toFloat()
        val top = box[1].toFloat()
        val right = box[2].toFloat()
        val bottom = box[3].toFloat()
        val cropW = max(1, (right - left).toInt())
        val cropH = max(1, (bottom - top).toInt())
        val rotated = cropH.toDouble() >= 1.5 * cropW
        val aspect = if (rotated) cropH.toDouble() / cropW else cropW.toDouble() / cropH
        val targetW = min(3200, max(8, ceil(48 * aspect).toInt()))
        return FixtureCrop(
            Quad(floatArrayOf(left, right, right, left), floatArrayOf(top, top, bottom, bottom)),
            cropW,
            cropH,
            rotated,
            targetW,
        )
    }
}
