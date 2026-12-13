package org.quesel.core.ocr

import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * Copy of `DetPost` from 421d694, renamed so it cannot shadow the production class of the same
 * package on the test classpath (Q2). DB post-processing of a detector: pixel threshold, mean
 * box score and unclip ratio. Each detector generation is trained for its own values (its
 * `inference.yml`); they are not interchangeable.
 */
class OldDetPost(val threshold: Float, val boxThreshold: Double, val unclipRatio: Double) {
    companion object {
        /** PP-OCRv5 mobile: 0.3 / 0.6 / 1.5 upstream; 0.35 cuts faint bridges between lines (parameter sweep). */
        val V5 = OldDetPost(0.35f, 0.6, 1.5)
        /** PP-OCRv6 tiny/small/medium, as their `inference.yml` ships. */
        val V6 = OldDetPost(0.2f, 0.45, 1.4)
    }
}

/**
 * Text detection: the recognizer's input boxes from a detector network's probability map. Holds
 * the buffers of one detector call, so a copy is needed per thread that runs it.
 */
class OldDetPost421PaddleDetector(private val det: OcrNet, private val post: OldDetPost = OldDetPost.V5) {
    private var detTensor = FloatArray(0)
    private var detProbabilities = FloatArray(0)
    private var detVisited = BooleanArray(0)
    private var detQueue = IntArray(0)
    /** True while a scan has marked cells but has not reached the end-of-scan clearing loop. */
    private var visitedDirty = false
    /**
     * Test hook run after a map has been scanned and before the visited cells are cleared: a
     * throwing hook must leave [visitedDirty] set, so the next detect starts from a clean array.
     */
    internal var afterScan: (() -> Unit)? = null
    /** Per-row x extremes of the component being traced, and the rows it touched (reset after). */
    private var rowMin = IntArray(0)
    private var rowMax = IntArray(0)
    private var touchedRows = IntArray(0)
    /** Row-extreme points handed to [Geometry.minAreaRect], reused across components. */
    private var pointXs = IntArray(0)
    private var pointYs = IntArray(0)
    /** Per-box geometry scratch, reused instead of allocating six arrays for every component. */
    private val hull = HullScratch()

    val net: OcrNet get() = det

    /** The same network with fresh working buffers, for detecting on another thread. */
    fun copy() = OldDetPost421PaddleDetector(det, post)

    fun detect(img: ArgbImage, maxSide: Int = 960): List<Quad> {
        require(maxSide > 0) { "maxSide must be positive" }
        val srcW = img.width
        val srcH = img.height
        val scale = min(1.0, maxSide.toDouble() / max(srcW, srcH))
        val dstW = max(32, (round(srcW * scale / 32.0).toInt()) * 32)
        val dstH = max(32, (round(srcH * scale / 32.0).toInt()) * 32)
        val tensorSize = 3 * dstW * dstH
        if (detTensor.size != tensorSize) detTensor = FloatArray(tensorSize)
        ImageOps.resizeToBgrTensor(img, dstW, dstH, detTensor)

        val (out, shape) = det.run(detTensor, intArrayOf(1, 3, dstH, dstW))
        val probH = shape[shape.size - 2]
        val probW = shape[shape.size - 1]
        detProbabilities = out
        try {
            return postProcess(probW, probH, srcW, srcH)
        } finally {
            // Several MB: do not keep the last map alive for the whole recognition phase.
            detProbabilities = NO_PROBABILITIES
        }
    }

    private fun postProcess(probW: Int, probH: Int, srcW: Int, srcH: Int): List<Quad> {
        val total = probW * probH
        if (detVisited.size < total) {
            detVisited = BooleanArray(total)
            detQueue = IntArray(total)
            visitedDirty = false
        } else if (visitedDirty) {
            // A previous scan threw after marking cells; clear the whole array, not just the
            // current map's end, because it can still hold marks above a smaller map.
            java.util.Arrays.fill(detVisited, false)
            visitedDirty = false
        }
        if (rowMin.size < probH) {
            rowMin = IntArray(probH)
            rowMax = IntArray(probH)
            touchedRows = IntArray(probH)
        }
        // Touched rows are reset after every component; this covers the untouched rest and a
        // previous scan that threw after marking rows.
        java.util.Arrays.fill(rowMin, 0, probH, Int.MAX_VALUE)
        visitedDirty = true

        val boxes = ArrayList<Quad>()
        val scaleX = srcW.toFloat() / probW
        val scaleY = srcH.toFloat() / probH
        // BFS coordinates are packed into one Int: x in the low bits, y above them. The x field
        // is as wide as probW needs, so every map a FloatArray can hold is representable.
        val shift = Integer.SIZE - Integer.numberOfLeadingZeros(probW - 1)
        val mask = (1 shl shift) - 1
        // The queue is one append-only log of every visited pixel across all components: a
        // component's BFS consumes the entries it appends, so no pixel is enqueued twice and
        // the visited cells can be cleared once, after the whole map has been scanned. Clearing
        // them per component would let the outer scan revisit pixels ahead of its position.
        var head = 0
        var tail = 0
        for (y0 in 0 until probH) {
            val row0 = y0 * probW
            for (x0 in 0 until probW) {
                val start = row0 + x0
                if (detVisited[start] || detProbabilities[start] <= post.threshold) continue
                detQueue[tail++] = (y0 shl shift) or x0
                detVisited[start] = true
                var componentSize = 0
                var probabilitySum = 0.0
                var touched = 0
                while (head < tail) {
                    val pixel = detQueue[head++]
                    val x = pixel and mask
                    val y = pixel ushr shift
                    componentSize++
                    probabilitySum += detProbabilities[y * probW + x]
                    // Only a row's lowest and highest x can be a hull vertex; the rectangle is
                    // fitted on those endpoints instead of every interior pixel. The scan order
                    // of the pixels, and with it the probability sum, is unchanged.
                    if (rowMin[y] == Int.MAX_VALUE) {
                        rowMin[y] = x
                        rowMax[y] = x
                        touchedRows[touched++] = y
                    } else if (x < rowMin[y]) {
                        rowMin[y] = x
                    } else if (x > rowMax[y]) {
                        rowMax[y] = x
                    }

                    val xFrom = max(0, x - 1)
                    val xTo = min(probW - 1, x + 1)
                    val yFrom = max(0, y - 1)
                    val yTo = min(probH - 1, y + 1)
                    for (ny in yFrom..yTo) {
                        val row = ny * probW
                        val packedRow = ny shl shift
                        for (nx in xFrom..xTo) {
                            val next = row + nx
                            if (!detVisited[next] && detProbabilities[next] > post.threshold) {
                                detVisited[next] = true
                                detQueue[tail++] = packedRow or nx
                            }
                        }
                    }
                }

                // The cheap mean-confidence reject comes before the geometry: a rejected
                // component does not need its minimum-area rectangle fitted.
                val rejected = probabilitySum / componentSize < post.boxThreshold
                var pointCount = 0
                if (!rejected) {
                    for (i in 0 until touched) {
                        if (pointCount + 2 > pointXs.size) growPointBuffers()
                        val y = touchedRows[i]
                        val minX = rowMin[y]
                        val maxX = rowMax[y]
                        pointXs[pointCount] = minX
                        pointYs[pointCount] = y
                        pointCount++
                        if (maxX != minX) {
                            pointXs[pointCount] = maxX
                            pointYs[pointCount] = y
                            pointCount++
                        }
                    }
                }
                for (i in 0 until touched) rowMin[touchedRows[i]] = Int.MAX_VALUE
                if (rejected) continue
                val rect = Geometry.minAreaRect(pointXs, pointYs, pointCount, hull)
                if (rect.minSide < MIN_COMPONENT_SIDE) continue
                val unclipped = Geometry.unclip(rect, post.unclipRatio)
                if (unclipped.minSide < MIN_UNCLIPPED_SIDE) continue

                val corners = unclipped.corners()
                val xs = FloatArray(4)
                val ys = FloatArray(4)
                for (i in 0 until 4) {
                    xs[i] = (corners[2 * i] * scaleX).coerceIn(0.0, srcW.toDouble()).toFloat()
                    ys[i] = (corners[2 * i + 1] * scaleY).coerceIn(0.0, srcH.toDouble()).toFloat()
                }
                Geometry.startAtTopLeft(xs, ys)
                boxes.add(Quad(xs, ys))
            }
        }
        // Clear exactly what the scan set: a full-map fill per detect used to cost far more
        // than the visited cells on a typical detector map.
        afterScan?.invoke()
        for (i in 0 until tail) {
            val packed = detQueue[i]
            detVisited[(packed ushr shift) * probW + (packed and mask)] = false
        }
        visitedDirty = false
        // Bounds once per box: the comparator used to allocate a FloatArray on every comparison.
        if (boxes.size < 2) return boxes
        return boxes.map { q ->
            val b = q.bounds()
            OrderedBox(q, (b[1] / 10.0f).toInt(), b[0])
        }
            .sortedWith(compareBy<OrderedBox> { it.band }.thenBy { it.left })
            .map { it.quad }
    }

    private fun growPointBuffers() {
        val newSize = max(4096, pointXs.size * 2)
        pointXs = pointXs.copyOf(newSize)
        pointYs = pointYs.copyOf(newSize)
    }

    /** A detected box with its sort keys, so sorting does not recompute bounds per comparison. */
    private class OrderedBox(val quad: Quad, val band: Int, val left: Float)

    private companion object {
        const val MIN_COMPONENT_SIDE = 3.0
        const val MIN_UNCLIPPED_SIDE = 5.0
        val NO_PROBABILITIES = FloatArray(0)
    }
}
