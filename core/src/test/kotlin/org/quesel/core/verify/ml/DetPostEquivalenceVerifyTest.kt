package org.quesel.core.verify.ml

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.DetPost
import org.quesel.core.ocr.OcrNet
import org.quesel.core.ocr.PaddleDetector
import kotlin.math.max
import kotlin.math.min

/**
 * Independent verification of review item 3.6 (`DetPost` retention plus the BFS coordinate
 * packing) and of the scope's requirement that the OCR boxes stay exactly the same: the base
 * post-processing is copied verbatim below and run on the same probability maps as the current
 * `PaddleDetector`. The boxes must match bit for bit, including edge shapes, exact thresholds,
 * NaN/Inf cells, single rows/columns and components larger than the initial buffer.
 */
class DetPostEquivalenceVerifyTest {

    /** The base `PaddleDetector.postProcess` (commit 0e8c998) with its own working buffers. */
    private fun basePost(probabilities: FloatArray, probW: Int, probH: Int, srcW: Int, srcH: Int, post: DetPost): List<Quad> {
        val total = probW * probH
        var detVisited = BooleanArray(total)
        var detQueue = IntArray(total)
        var componentXs = IntArray(0)
        var componentYs = IntArray(0)
        fun grow() {
            val newSize = max(4096, componentXs.size * 2)
            componentXs = componentXs.copyOf(newSize)
            componentYs = componentYs.copyOf(newSize)
        }

        val boxes = ArrayList<Quad>()
        val scaleX = srcW.toFloat() / probW
        val scaleY = srcH.toFloat() / probH
        for (start in 0 until total) {
            if (detVisited[start] || probabilities[start] <= post.threshold) continue
            var head = 0
            var tail = 0
            detQueue[tail++] = start
            detVisited[start] = true
            var componentSize = 0
            var probabilitySum = 0.0
            while (head < tail) {
                val pixel = detQueue[head++]
                if (componentSize == componentXs.size) grow()
                val x = pixel % probW
                val y = pixel / probW
                componentXs[componentSize] = x
                componentYs[componentSize] = y
                componentSize++
                probabilitySum += probabilities[pixel]

                val xFrom = max(0, x - 1)
                val xTo = min(probW - 1, x + 1)
                val yFrom = max(0, y - 1)
                val yTo = min(probH - 1, y + 1)
                for (ny in yFrom..yTo) {
                    val row = ny * probW
                    for (nx in xFrom..xTo) {
                        val next = row + nx
                        if (!detVisited[next] && probabilities[next] > post.threshold) {
                            detVisited[next] = true
                            detQueue[tail++] = next
                        }
                    }
                }
            }

            if (probabilitySum / componentSize < post.boxThreshold) continue
            val rect = org.quesel.core.ocr.Geometry.minAreaRect(componentXs, componentYs, componentSize)
            if (rect.minSide < 3.0) continue
            val unclipped = org.quesel.core.ocr.Geometry.unclip(rect, post.unclipRatio)
            if (unclipped.minSide < 5.0) continue

            val corners = unclipped.corners()
            val xs = FloatArray(4)
            val ys = FloatArray(4)
            for (i in 0 until 4) {
                xs[i] = (corners[2 * i] * scaleX).coerceIn(0.0, srcW.toDouble()).toFloat()
                ys[i] = (corners[2 * i + 1] * scaleY).coerceIn(0.0, srcH.toDouble()).toFloat()
            }
            org.quesel.core.ocr.Geometry.startAtTopLeft(xs, ys)
            boxes.add(Quad(xs, ys))
        }
        if (boxes.size < 2) return boxes
        return boxes.map { q -> val b = q.bounds(); Ordered(q, (b[1] / 10.0f).toInt(), b[0]) }
            .sortedWith(compareBy<Ordered> { it.band }.thenBy { it.left })
            .map { it.quad }
    }

    private class Ordered(val quad: Quad, val band: Int, val left: Float)

    /** The current code, through the public detector with a network that answers with [map]. */
    private fun currentPost(map: FloatArray, probW: Int, probH: Int, srcW: Int, srcH: Int, post: DetPost): List<Quad> {
        val net = OcrNet { _, _ -> map to intArrayOf(1, 1, probH, probW) }
        val image = ArgbImage(srcW, srcH, IntArray(srcW * srcH))
        // maxSide only affects the input tensor the fake network ignores.
        return PaddleDetector(net, post).detect(image, 64)
    }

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
        assertSameBoxes(label + " (V5)", basePost(map, probW, probH, srcW, srcH, DetPost.V5), currentPost(map, probW, probH, srcW, srcH, DetPost.V5))
        assertSameBoxes(label + " (V6)", basePost(map, probW, probH, srcW, srcH, DetPost.V6), currentPost(map, probW, probH, srcW, srcH, DetPost.V6))
        // The post parameters are values, not singletons; pass the same instance twice.
        assertSameBoxes(label + " (pattern)", basePost(map, probW, probH, srcW, srcH, post), currentPost(map, probW, probH, srcW, srcH, post))
    }

    @Test
    fun singleCellMaps() {
        for (v in listOf(0f, 0.349f, 0.35f, 0.351f, 1f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            check("1x1 $v", floatArrayOf(v), 1, 1, 7, 5, DetPost.V5)
        }
    }

    @Test
    fun singleRowAndSingleColumnMaps() {
        val row = FloatArray(64) { if (it in 8..40) 0.8f else 0.1f }
        check("1x64 row", row, 64, 1, 300, 9, DetPost.V5)
        check("64x1 column", row, 1, 64, 9, 300, DetPost.V5)
        val rowThreshold = FloatArray(64) { if (it % 2 == 0) 0.35f else 0.36f }
        check("alternating at the threshold", rowThreshold, 64, 1, 128, 2, DetPost.V5)
    }

    @Test
    fun uniformMapsLargerThanTheInitialComponentBuffer() {
        for ((w, h) in listOf(64 to 64, 80 to 80, 100 to 70, 1 to 5000, 5000 to 1)) {
            // 80x80 = 6400 cells: one component grows the buffers past the initial 4096.
            val on = FloatArray(w * h) { 0.9f }
            if ((w.toLong() * h) <= 20_000) check("all on ${w}x$h", on, w, h, w * 3, h * 2, DetPost.V5)
            val off = FloatArray(w * h) { 0.3f }
            if ((w.toLong() * h) <= 20_000) check("all off ${w}x$h", off, w, h, w * 3, h * 2, DetPost.V5)
        }
    }

    @Test
    fun randomDensityMaps() {
        val r = Random(20261209)
        for (seed in 0 until 40) {
            val w = 1 + r.nextInt(180)
            val h = 1 + r.nextInt(140)
            val density = if (seed % 4 == 0) 0.95f else r.nextFloat()
            val map = FloatArray(w * h) {
                if (r.nextFloat() < density) 0.4f + r.nextFloat() * 0.6f else r.nextFloat() * 0.35f
            }
            check("random ${w}x$h density $density", map, w, h, w * 4 + 3, h * 4 + 1, DetPost.V5)
            check("random ${w}x$h density $density", map, w, h, w * 4 + 3, h * 4 + 1, DetPost.V6)
        }
    }

    @Test
    fun thresholdEdgesAndSpecialFloats() {
        val w = 32
        val h = 24
        for (mode in 0 until 6) {
            val map = FloatArray(w * h) { i ->
                when (mode) {
                    0 -> 0.35f // exactly the V5 threshold: not foreground
                    1 -> 0.2f // exactly the V6 threshold
                    2 -> if (i % 7 == 0) Float.NaN else 0.6f
                    3 -> if (i % 11 == 0) Float.POSITIVE_INFINITY else 0f
                    4 -> if (i % 5 == 0) 1f else -Float.MAX_VALUE
                    else -> if ((i / w + i % w) % 2 == 0) 0.9f else 0.05f
                }
            }
            check("mode $mode", map, w, h, 101, 77, DetPost.V5)
            check("mode $mode", map, w, h, 101, 77, DetPost.V6)
        }
    }

    @Test
    fun repeatedDetectionsOnADifferentMapAreStable() {
        // The detector reuses its visited and queue buffers; a stale buffer would change the
        // second result. Compare the same map twice, interleaved with another shape.
        val a = FloatArray(80 * 60) { if (it % 13 < 4) 0.8f else 0f }
        val b = FloatArray(40 * 30) { if (it % 5 < 2) 0.9f else 0f }
        val first = currentPost(a, 80, 60, 320, 240, DetPost.V5)
        currentPost(b, 40, 30, 160, 120, DetPost.V5)
        val second = currentPost(a, 80, 60, 320, 240, DetPost.V5)
        assertSameBoxes("repeated A", first, second)
        assertSameBoxes("A against base", basePost(a, 80, 60, 320, 240, DetPost.V5), second)
    }

    @Test
    fun theProbabilityMapIsNotRetainedAfterDetection() {
        val map = FloatArray(80 * 60) { 0.5f }
        val detector = PaddleDetector(OcrNet { _, _ -> map to intArrayOf(1, 1, 60, 80) }, DetPost.V5)
        detector.detect(ArgbImage(320, 240, IntArray(320 * 240)), 320)
        val field = PaddleDetector::class.java.getDeclaredField("detProbabilities")
        field.isAccessible = true
        val kept = field.get(detector) as FloatArray
        assertEquals("the last probability map must be dropped", 0, kept.size)
    }
}
