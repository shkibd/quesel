package org.quesel.core.ocr

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 4.7.1/4.7.2: the visited bit set and the growing BFS queue must produce exactly the boxes of
 * 421d694's full BooleanArray/IntArray detector ([OldDetPost421PaddleDetector]), keep the
 * caller's probability map untouched and recover from a scan that throws.
 */
class DetPostHotPathTest {
    private val random = Random(20261211)

    private fun image(w: Int, h: Int) = ArgbImage(w, h, IntArray(w * h) { 0xFF808080.toInt() })

    private fun assertSameBoxes(label: String, expected: List<Quad>, actual: List<Quad>) {
        assertEquals("$label: box count", expected.size, actual.size)
        for (i in expected.indices) {
            for (j in 0 until 4) {
                assertEquals("$label: box $i x$j", expected[i].xs[j], actual[i].xs[j], 0.0f)
                assertEquals("$label: box $i y$j", expected[i].ys[j], actual[i].ys[j], 0.0f)
            }
        }
    }

    private fun newDetector(map: FloatArray, w: Int, h: Int, post: DetPost) =
        PaddleDetector(OcrNet { _, _ -> map to intArrayOf(1, 1, h, w) }, post)

    private fun oldDetector(map: FloatArray, w: Int, h: Int, post: DetPost) = OldDetPost421PaddleDetector(
        OcrNet { _, _ -> map to intArrayOf(1, 1, h, w) }, oldPost(post))

    private fun oldPost(p: DetPost) = OldDetPost(p.threshold, p.boxThreshold, p.unclipRatio)

    private fun check(label: String, map: FloatArray, probW: Int, probH: Int, srcW: Int, srcH: Int, post: DetPost) {
        val before = map.copyOf()
        val old = oldDetector(map, probW, probH, post)
        val now = newDetector(map, probW, probH, post)
        val src = image(srcW, srcH)
        assertSameBoxes(label, old.detect(src, 64), now.detect(src, 64))
        assertArrayEquals("$label: map must not be modified", before, map, 0f)
        assertSameBoxes(label + " repeated", old.detect(src, 64), now.detect(src, 64))
        assertSameBoxes(label + " new repeated", now.detect(src, 64), now.detect(src, 64))
        assertArrayEquals("$label: repeated runs leave the map alone", before, map, 0f)
    }

    @Test
    fun randomMapsIncludingDenseOnesMatch() {
        for (seed in 0 until 60) {
            val w = 1 + random.nextInt(160)
            val h = 1 + random.nextInt(120)
            // Every fifth map is nearly all foreground, so the queue has to grow past its start.
            val density = if (seed % 5 == 0) 0.97f else random.nextFloat()
            val map = FloatArray(w * h) {
                if (random.nextFloat() < density) 0.4f + random.nextFloat() * 0.6f else random.nextFloat() * 0.35f
            }
            check("random ${w}x$h seed $seed", map, w, h, w * 3 + 1, h * 3 + 2, if (seed % 2 == 0) DetPost.V5 else DetPost.V6)
        }
    }

    @Test
    fun edgeShapesAndSpecialValuesMatch() {
        for ((w, h) in listOf(1 to 1, 1 to 5000, 5000 to 1, 64 to 64, 100 to 70, 960 to 960)) {
            check("all on ${w}x$h", FloatArray(w * h) { 0.9f }, w, h, w * 3, h * 2, DetPost.V5)
            check("all off ${w}x$h", FloatArray(w * h) { 0.3f }, w, h, w * 3, h * 2, DetPost.V5)
        }
        for (mode in 0 until 5) {
            val map = FloatArray(96 * 64) { i ->
                when (mode) {
                    0 -> 0.35f
                    1 -> if (i % 7 == 0) Float.NaN else 0.6f
                    2 -> if (i % 11 == 0) Float.POSITIVE_INFINITY else 0f
                    3 -> if (i % 5 == 0) 1f else -Float.MAX_VALUE
                    else -> if ((i / 96 + i % 96) % 2 == 0) 0.9f else 0.05f
                }
            }
            check("special mode $mode", map, 96, 64, 301, 177, DetPost.V5)
        }
        val wide = 70_000
        val map = FloatArray(wide * 10)
        for (y in 2..5) for (x in 65_500..65_511) map[y * wide + x] = 0.9f
        check("wide map past 16 bits", map, wide, 10, 200, 200, DetPost.V5)
    }

    @Test
    fun realDetectorMapsOnFixtureImagesMatch() {
        val det = Fixtures.file("ocr/det.onnx")
        assumeTrue("det.onnx fixture is missing", det.isFile)
        val images = listOf("light_ui.png", "dark_ui.png", "colored.png")
            .map { Fixtures.file("ocr/images/$it") }
            .filter { it.isFile }
        assumeTrue("OCR image fixtures are missing", images.isNotEmpty())
        val session = ai.onnxruntime.OrtEnvironment.getEnvironment().createSession(det.absolutePath)
        try {
            val net = OrtNet(session)
            val old = OldDetPost421PaddleDetector(net, oldPost(DetPost.V5))
            val now = PaddleDetector(net, DetPost.V5)
            for (file in images) {
                val img = Fixtures.loadImage("ocr/images/${file.name}")
                assertSameBoxes(file.name, old.detect(img), now.detect(img))
                assertSameBoxes("${file.name} repeated", old.detect(img), now.detect(img))
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun aFailedScanStillRecovers() {
        val w = 120
        val h = 40
        val map = FloatArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if ((y in 2..20 && x in 4..60) || (y in 10..35 && x in 70..110)) 0.9f else 0.05f
        }
        val expected = oldDetector(map, w, h, DetPost.V5).detect(image(320, 240), 64)
        val now = newDetector(map, w, h, DetPost.V5)
        now.afterScan = { throw IllegalStateException("injected") }
        try {
            now.detect(image(320, 240), 64)
        } catch (expectedFailure: IllegalStateException) {
            // The injected hook is meant to fail the scan.
        } finally {
            now.afterScan = null
        }
        assertSameBoxes("after a failed scan", expected, now.detect(image(320, 240), 64))
        // Also dirty a larger map, then scan it again: clearing must cover the old bits.
        val large = FloatArray(w * 2 * h * 2) { 0.9f }
        val expectedLarge = oldDetector(large, w * 2, h * 2, DetPost.V5).detect(image(320, 240), 64)
        val largeDetector = newDetector(large, w * 2, h * 2, DetPost.V5)
        largeDetector.afterScan = { throw IllegalStateException("injected") }
        try {
            largeDetector.detect(image(320, 240), 64)
        } catch (expectedFailure: IllegalStateException) {
            // The injected hook is meant to fail the scan.
        } finally {
            largeDetector.afterScan = null
        }
        assertSameBoxes("large map after a failed scan", expectedLarge, largeDetector.detect(image(320, 240), 64))
    }

    @Test
    fun detectTimingIsPrinted() {
        val w = 960
        val h = 960
        val src = image(320, 240)
        for ((name, map) in listOf(
            "dense" to FloatArray(w * h) { i ->
                val x = i % w
                val y = i / w
                if ((y % 48 < 30) && (x % 500 < 380)) 0.85f else 0.05f
            },
            // A text-like page: thin glyph strokes at about 10 % coverage.
            "text" to FloatArray(w * h) { i ->
                val x = i % w
                val y = i / w
                if ((y % 40 < 14) && ((x + y / 40) % 23 < 9)) 0.85f else 0.05f
            },
        )) {
            val old = oldDetector(map, w, h, DetPost.V5)
            val now = newDetector(map, w, h, DetPost.V5)
            repeat(60) {
                old.detect(src, 64)
                now.detect(src, 64)
            }
            fun measure(oldRun: Boolean): Long {
                val start = System.nanoTime()
                repeat(10) { if (oldRun) old.detect(src, 64) else now.detect(src, 64) }
                return (System.nanoTime() - start) / 10
            }
            // Alternating per-sample order cancels slow drift; the median is robust to GC/host spikes.
            val samples = 20
            val oldSamples = LongArray(samples)
            val newSamples = LongArray(samples)
            for (i in 0 until samples) {
                if (i % 2 == 0) {
                    oldSamples[i] = measure(true)
                    newSamples[i] = measure(false)
                } else {
                    newSamples[i] = measure(false)
                    oldSamples[i] = measure(true)
                }
            }
            java.util.Arrays.sort(oldSamples)
            java.util.Arrays.sort(newSamples)
            val oldMedian = (oldSamples[samples / 2 - 1] + oldSamples[samples / 2]) / 2
            val newMedian = (newSamples[samples / 2 - 1] + newSamples[samples / 2]) / 2
            println(
                "DetPost 960x960 $name median: old=${oldMedian / 1000}us new=${newMedian / 1000}us " +
                    "(min old=${oldSamples.first() / 1000}us new=${newSamples.first() / 1000}us, " +
                    "samples=$samples, not asserted)",
            )
            assertTrue("detection must find boxes", now.detect(src, 64).isNotEmpty())
        }
    }
}
