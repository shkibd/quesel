package org.quesel.core.ocr

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit 4.1c/4.1d: the visited bookkeeping (no full-map fill) and the row-extreme geometry must
 * produce exactly the boxes of the 7b16e4b detector in [OldPerfPaddleDetector].
 */
class PerfDetPostTest {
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

    private fun check(label: String, map: FloatArray, probW: Int, probH: Int, srcW: Int, srcH: Int, post: DetPost) {
        val before = map.copyOf()
        val old = OldPerfPaddleDetector(OcrNet { _, _ -> map to intArrayOf(1, 1, probH, probW) }, post)
        val new = PaddleDetector(OcrNet { _, _ -> map to intArrayOf(1, 1, probH, probW) }, post)
        assertSameBoxes(label, old.detect(image(srcW, srcH), 64), new.detect(image(srcW, srcH), 64))
        assertArrayEquals("$label: the caller's probability map must not be modified", before, map, 0f)
        // A second detection on the same reusable map must be identical too.
        assertSameBoxes(label + " repeated", new.detect(image(srcW, srcH), 64), new.detect(image(srcW, srcH), 64))
        assertArrayEquals("$label: repeated run leaves the map alone", before, map, 0f)
    }

    @Test
    fun singleCellsRowsAndColumns() {
        for (v in listOf(0f, 0.349f, 0.35f, 0.351f, 1f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            check("1x1 $v", floatArrayOf(v), 1, 1, 7, 5, DetPost.V5)
        }
        val row = FloatArray(64) { if (it in 8..40) 0.8f else 0.1f }
        check("1x64 row", row, 64, 1, 300, 9, DetPost.V5)
        check("64x1 column", row, 1, 64, 9, 300, DetPost.V6)
        val alternating = FloatArray(64) { if (it % 2 == 0) 0.35f else 0.36f }
        check("alternating threshold", alternating, 64, 1, 128, 2, DetPost.V5)
    }

    @Test
    fun randomDensityMapsMatch() {
        for (seed in 0 until 60) {
            val w = 1 + random.nextInt(160)
            val h = 1 + random.nextInt(120)
            val density = if (seed % 5 == 0) 0.97f else random.nextFloat()
            val map = FloatArray(w * h) {
                if (random.nextFloat() < density) 0.4f + random.nextFloat() * 0.6f else random.nextFloat() * 0.35f
            }
            check("random ${w}x$h seed $seed", map, w, h, w * 3 + 1, h * 3 + 2, if (seed % 2 == 0) DetPost.V5 else DetPost.V6)
        }
    }

    @Test
    fun largeSolidAndThresholdEdgeMapsMatch() {
        for ((w, h) in listOf(64 to 64, 80 to 80, 100 to 70, 1 to 5000, 5000 to 1)) {
            val on = FloatArray(w * h) { 0.9f }
            check("all on ${w}x$h", on, w, h, w * 3, h * 2, DetPost.V5)
            val off = FloatArray(w * h) { 0.3f }
            check("all off ${w}x$h", off, w, h, w * 3, h * 2, DetPost.V5)
        }
        for (mode in 0 until 6) {
            val map = FloatArray(32 * 24) { i ->
                when (mode) {
                    0 -> 0.35f
                    1 -> 0.2f
                    2 -> if (i % 7 == 0) Float.NaN else 0.6f
                    3 -> if (i % 11 == 0) Float.POSITIVE_INFINITY else 0f
                    4 -> if (i % 5 == 0) 1f else -Float.MAX_VALUE
                    else -> if ((i / 32 + i % 32) % 2 == 0) 0.9f else 0.05f
                }
            }
            check("special mode $mode", map, 32, 24, 101, 77, DetPost.V5)
            check("special mode $mode", map, 32, 24, 101, 77, DetPost.V6)
        }
    }

    @Test
    fun wideMapPast16BitsStillMatches() {
        val probW = 70_000
        val probH = 10
        val map = FloatArray(probW * probH)
        for (y in 2..5) for (x in 65_500..65_511) map[y * probW + x] = 0.9f
        check("wide map", map, probW, probH, 200, 200, DetPost.V5)
    }

    @Test
    fun aScanThatThrowsDoesNotPoisonTheNextDetect() {
        val w = 120
        val h = 40
        val map = FloatArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if ((y in 2..20 && x in 4..60) || (y in 10..35 && x in 70..110)) 0.9f else 0.05f
        }
        val net = OcrNet { _, _ -> map to intArrayOf(1, 1, h, w) }
        val old = OldPerfPaddleDetector(net, DetPost.V5)
        val new = PaddleDetector(net, DetPost.V5)
        val expected = old.detect(image(320, 240), 64)
        assertTrue("the map must produce boxes", expected.isNotEmpty())

        new.afterScan = { throw IllegalStateException("injected scan failure") }
        var thrown = false
        try {
            new.detect(image(320, 240), 64)
        } catch (e: IllegalStateException) {
            thrown = true
        } finally {
            new.afterScan = null
        }
        assertTrue("the injected failure must be thrown", thrown)
        // Without the dirty flag the second scan sees every foreground cell as visited and
        // returns no boxes; it must equal a fresh old detector.
        assertSameBoxes("after a failed scan", expected, new.detect(image(320, 240), 64))
        assertSameBoxes("after two clean scans", expected, new.detect(image(320, 240), 64))
    }

    @Test
    fun detectTimingIsPrinted() {
        val w = 960
        val h = 960
        val map = FloatArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if ((y % 48 < 30) && (x % 500 < 380)) 0.85f else 0.05f
        }
        val old = OldPerfPaddleDetector(OcrNet { _, _ -> map to intArrayOf(1, 1, h, w) }, DetPost.V5)
        val new = PaddleDetector(OcrNet { _, _ -> map to intArrayOf(1, 1, h, w) }, DetPost.V5)
        val src = image(320, 240)
        fun run(oldRun: Boolean): Long {
            val start = System.nanoTime()
            repeat(20) { if (oldRun) old.detect(src, 64) else new.detect(src, 64) }
            return System.nanoTime() - start
        }
        repeat(10) {
            run(true)
            run(false)
        }
        val oldNanos = (0 until 5).minOf { run(true) / 20 }
        val newNanos = (0 until 5).minOf { run(false) / 20 }
        println("PaddleDetector 960x960: old=${oldNanos / 1000}us new=${newNanos / 1000}us per detect (not asserted)")
        assertTrue("detection must find boxes", new.detect(src, 64).isNotEmpty())
    }
}
