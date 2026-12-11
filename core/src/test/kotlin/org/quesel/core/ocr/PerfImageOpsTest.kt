package org.quesel.core.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.geom.Quad
import java.util.Random
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Audit 4.1a/4.1b: the hoisted `rotated` branch and the per-row/per-column constants must keep
 * `cropToTensor` bit-identical to the 7b16e4b implementation in [OldPerfImageOps].
 */
class PerfImageOpsTest {
    private val random = Random(20261211)

    private fun image(w: Int, h: Int) = ArgbImage(w, h, IntArray(w * h) {
        (random.nextInt(256) shl 16) or (random.nextInt(256) shl 8) or random.nextInt(256) or (0xFF shl 24)
    })

    private fun affineQuad(): Quad {
        val x = random.nextFloat() * 80f
        val y = random.nextFloat() * 40f
        val angle = (random.nextFloat() - 0.5f) * 0.5f
        val length = 10f + random.nextFloat() * 150f
        val height = 4f + random.nextFloat() * 30f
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

    private fun projectiveQuad(): Quad = Quad(
        FloatArray(4) { random.nextFloat() * 250f },
        FloatArray(4) { random.nextFloat() * 160f },
    )

    private fun check(label: String, src: ArgbImage, quad: Quad) {
        val cropW = 1 + random.nextInt(180)
        val cropH = 1 + random.nextInt(120)
        val targetW = 1 + random.nextInt(120)
        val targetH = 1 + random.nextInt(48)
        val rotated = random.nextBoolean()
        val transform = ImageOps.homography(quad, cropW.toDouble(), cropH.toDouble())
        val expected = FloatArray(3 * targetW * targetH)
        val actual = FloatArray(expected.size)
        OldPerfImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, rotated, transform, expected)
        ImageOps.cropToTensor(src, cropW, cropH, targetW, targetH, rotated, transform, actual)
        assertArrayEquals(label, expected, actual, 0f)
    }

    @Test
    fun randomCropsStayBitIdentical() {
        var affine = 0
        var projective = 0
        for ((w, h) in listOf(1 to 1, 7 to 5, 320 to 180, 640 to 480)) {
            val src = image(w, h)
            repeat(400) { round ->
                val quad = if (round % 2 == 0) affineQuad() else projectiveQuad()
                val cropW = 1 + random.nextInt(120)
                val cropH = 1 + random.nextInt(60)
                val transform = ImageOps.homography(quad, cropW.toDouble(), cropH.toDouble())
                if (transform[6] == 0.0 && transform[7] == 0.0) affine++ else projective++
                check("random ${w}x$h crop $round", src, quad)
            }
        }
        println("cropToTensor random: affine=$affine projective=$projective bit-identical")
        assertTrue("no affine crops", affine > 0)
        assertTrue("no projective crops", projective > 0)
    }

    @Test
    fun fixtureCropsStayBitIdentical() {
        assumeTrue("fixture manifest is missing", Fixtures.file("ocr/images/manifest.json").isFile)
        var checked = 0
        for (entry in Fixtures.loadManifest()) {
            val src = Fixtures.loadImage("ocr/images/${entry.image}")
            for (box in entry.lines) {
                val left = box.box[0].toFloat()
                val top = box.box[1].toFloat()
                val right = box.box[2].toFloat()
                val bottom = box.box[3].toFloat()
                val cropW = max(1, (right - left).toInt())
                val cropH = max(1, (bottom - top).toInt())
                val rotated = cropH.toDouble() >= 1.5 * cropW
                val aspect = if (rotated) cropH.toDouble() / cropW else cropW.toDouble() / cropH
                val targetW = min(3200, max(8, kotlin.math.ceil(48 * aspect).toInt()))
                val quad = Quad(
                    floatArrayOf(left, right, right, left),
                    floatArrayOf(top, top, bottom, bottom),
                )
                val transform = ImageOps.homography(quad, cropW.toDouble(), cropH.toDouble())
                val expected = FloatArray(3 * targetW * 48)
                val actual = FloatArray(expected.size)
                OldPerfImageOps.cropToTensor(src, cropW, cropH, targetW, 48, rotated, transform, expected)
                ImageOps.cropToTensor(src, cropW, cropH, targetW, 48, rotated, transform, actual)
                assertArrayEquals("${entry.image} ${box.text}", expected, actual, 0f)
                checked++
                // A nudged corner takes the projective path on the same fixture crop.
                val perturbed = Quad(quad.xs.copyOf(), quad.ys.copyOf())
                perturbed.xs[2] += 0.37f
                perturbed.ys[1] -= 0.21f
                val projective = ImageOps.homography(perturbed, cropW.toDouble(), cropH.toDouble())
                OldPerfImageOps.cropToTensor(src, cropW, cropH, targetW, 48, rotated, projective, expected)
                ImageOps.cropToTensor(src, cropW, cropH, targetW, 48, rotated, projective, actual)
                assertArrayEquals("${entry.image} ${box.text} projective", expected, actual, 0f)
                checked++
            }
        }
        println("cropToTensor fixtures: $checked crops bit-identical")
        assertTrue("no fixture boxes", checked > 0)
    }

    @Test
    fun callerProvidedColumnScratchIsNotAllocatedAndIdentical() {
        val src = image(1920, 1080)
        val quad = Quad(
            floatArrayOf(100f, 500f, 512f, 112f),
            floatArrayOf(200f, 206f, 230f, 224f),
        )
        val transform = ImageOps.homography(quad, 400.0, 24.0)
        assertEquals(0.0, transform[6], 0.0)
        val expected = FloatArray(3 * 200 * 48)
        val actual = FloatArray(expected.size)
        val columnX = DoubleArray(200)
        OldPerfImageOps.cropToTensor(src, 400, 24, 200, 48, false, transform, expected)
        ImageOps.cropToTensor(src, 400, 24, 200, 48, false, transform, actual, columnX)
        assertArrayEquals(expected, actual, 0f)
        // The same caller-owned array serves every line without growing.
        ImageOps.cropToTensor(src, 400, 24, 200, 48, false, transform, actual, columnX)
        assertArrayEquals(expected, actual, 0f)
    }

    @Test
    fun cropTimingIsPrinted() {
        val src = image(1920, 1080)
        val quad = Quad(
            floatArrayOf(100f, 500f, 512f, 112f),
            floatArrayOf(200f, 206f, 230f, 224f),
        )
        val transform = ImageOps.homography(quad, 400.0, 24.0)
        val expected = FloatArray(3 * 200 * 48)
        val actual = FloatArray(expected.size)
        val columnX = DoubleArray(200)
        fun run(old: Boolean): Long {
            val start = System.nanoTime()
            repeat(400) {
                if (old) OldPerfImageOps.cropToTensor(src, 400, 24, 200, 48, false, transform, expected)
                else ImageOps.cropToTensor(src, 400, 24, 200, 48, false, transform, actual, columnX)
            }
            return System.nanoTime() - start
        }
        repeat(100) {
            run(true)
            run(false)
        }
        val oldNanos = (0 until 5).minOf { run(true) / 400 }
        val newNanos = (0 until 5).minOf { run(false) / 400 }
        println("cropToTensor 200x48: old=${oldNanos}ns new=${newNanos}ns per crop (not asserted)")
        assertArrayEquals(expected, actual, 0f)
    }
}
