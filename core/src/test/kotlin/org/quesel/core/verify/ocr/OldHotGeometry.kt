package org.quesel.core.verify.ocr

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt
import org.quesel.core.ocr.RotatedRect

/**
 * The pre-3.6.1 `Geometry` (commit d72b8c2) with its functions unchanged. [hullPoints] only
 * exposes the same pipeline's hull vertices so the tests can compare the vertex sequence too.
 */
internal object OldHotGeometry {

    fun minAreaRect(xs: IntArray, ys: IntArray, count: Int): RotatedRect {
        require(count > 0 && xs.size >= count && ys.size >= count)
        if (count == 1) return RotatedRect(xs[0].toDouble(), ys[0].toDouble(), 0.0, 0.0, 0.0)
        val packed = LongArray(count)
        for (i in 0 until count) {
            val x = xs[i]
            val y = ys[i]
            require(x >= 0 && y >= 0) { "pixel coordinates must be non-negative" }
            packed[i] = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)
        }
        return minAreaRectPacked(packed)
    }

    fun minAreaRect(xs: DoubleArray, ys: DoubleArray): RotatedRect {
        require(xs.size == ys.size && xs.isNotEmpty())
        val order = sortedIndices(xs, ys)
        val px = DoubleArray(order.size)
        val py = DoubleArray(order.size)
        var unique = 0
        for (index in order) {
            val x = xs[index]
            val y = ys[index]
            if (unique == 0 || x != px[unique - 1] || y != py[unique - 1]) {
                px[unique] = x
                py[unique] = y
                unique++
            }
        }
        return minAreaRectUnique(px, py, unique)
    }

    /** Grows all four sides of a rectangle by `area * ratio / perimeter`. */
    fun unclip(rect: RotatedRect, ratio: Double = 1.5): RotatedRect {
        val perimeter = 2.0 * (rect.width + rect.height)
        val distance = if (perimeter > 0.0) rect.width * rect.height * ratio / perimeter else 0.0
        return RotatedRect(
            rect.cx,
            rect.cy,
            rect.width + 2.0 * distance,
            rect.height + 2.0 * distance,
            rect.angle,
        )
    }

    /**
     * Orders the four corners top-left, top-right, bottom-right, bottom-left exactly like
     * PaddleOCR's get_mini_boxes: the two leftmost points by x give TL/BL (smaller y is TL),
     * the two rightmost give TR/BR. Picking the minimum-y corner instead breaks on boxes tilted
     * slightly clockwise (the top-right corner is then the highest) and rotates the crop by 90°.
     *
     * A compare-exchange network on local indices: the per-box IntArray and boxed sort of the
     * obvious implementation are avoided in this hot path.
     */
    fun startAtTopLeft(xs: FloatArray, ys: FloatArray) {
        fun before(i: Int, j: Int) = xs[i] < xs[j] || (xs[i] == xs[j] && ys[i] < ys[j])
        var a = 0
        var b = 1
        var c = 2
        var d = 3
        if (before(b, a)) { val t = a; a = b; b = t }
        if (before(d, c)) { val t = c; c = d; d = t }
        if (before(c, a)) { val t = a; a = c; c = t }
        if (before(d, b)) { val t = b; b = d; d = t }
        if (before(c, b)) { val t = b; b = c; c = t }
        val l0: Int
        val l1: Int
        if (ys[a] <= ys[b]) { l0 = a; l1 = b } else { l0 = b; l1 = a }
        val r0: Int
        val r1: Int
        if (ys[c] <= ys[d]) { r0 = c; r1 = d } else { r0 = d; r1 = c }
        val tlX = xs[l0]; val tlY = ys[l0]
        val blX = xs[l1]; val blY = ys[l1]
        val trX = xs[r0]; val trY = ys[r0]
        val brX = xs[r1]; val brY = ys[r1]
        xs[0] = tlX; ys[0] = tlY
        xs[1] = trX; ys[1] = trY
        xs[2] = brX; ys[2] = brY
        xs[3] = blX; ys[3] = blY
    }

    private fun minAreaRectPacked(packed: LongArray): RotatedRect {
        packed.sort()
        var unique = 0
        var previous = Long.MIN_VALUE
        for (value in packed) {
            if (value == previous) continue
            previous = value
            packed[unique++] = value
        }
        val hx = DoubleArray(unique)
        val hy = DoubleArray(unique)
        for (i in 0 until unique) {
            hx[i] = (packed[i] ushr 32).toDouble()
            hy[i] = (packed[i] and 0xffffffffL).toDouble()
        }
        return minAreaRectUnique(hx, hy, unique)
    }

    private fun minAreaRectUnique(hx: DoubleArray, hy: DoubleArray, unique: Int): RotatedRect {
        if (unique == 1) {
            return RotatedRect(hx[0], hy[0], 0.0, 0.0, 0.0)
        }

        val hullIndices = convexHull(hx, hy, unique)
        val hullSize = hullIndices.size
        val px = DoubleArray(hullSize)
        val py = DoubleArray(hullSize)
        for (i in 0 until hullSize) {
            px[i] = hx[hullIndices[i]]
            py[i] = hy[hullIndices[i]]
        }
        if (hullSize == 1) return RotatedRect(px[0], py[0], 0.0, 0.0, 0.0)
        if (hullSize == 2) {
            val dx = px[1] - px[0]
            val dy = py[1] - py[0]
            return RotatedRect(
                (px[0] + px[1]) * 0.5,
                (py[0] + py[1]) * 0.5,
                sqrt(dx * dx + dy * dy),
                0.0,
                atan2(dy, dx),
            )
        }
        return rotatingCalipers(px, py)
    }

    private fun convexHull(xs: DoubleArray, ys: DoubleArray, count: Int): IntArray {
        if (count <= 2) return IntArray(count) { it }
        val hull = IntArray(count * 2)
        var size = 0
        for (i in 0 until count) {
            while (size >= 2 && cross(xs, ys, hull[size - 2], hull[size - 1], i) <= 0.0) size--
            hull[size++] = i
        }
        val lowerSize = size + 1
        for (i in count - 2 downTo 0) {
            while (size >= lowerSize && cross(xs, ys, hull[size - 2], hull[size - 1], i) <= 0.0) size--
            hull[size++] = i
        }
        if (size > 1) size--
        return hull.copyOf(size)
    }

    private fun sortedIndices(xs: DoubleArray, ys: DoubleArray): IntArray {
        val indices = IntArray(xs.size) { it }
        quickSort(indices, xs, ys, 0, indices.size - 1)
        return indices
    }

    private fun quickSort(indices: IntArray, xs: DoubleArray, ys: DoubleArray, left: Int, right: Int) {
        var i = left
        var j = right
        val pivot = indices[(left + right) ushr 1]
        while (i <= j) {
            while (less(indices[i], pivot, xs, ys)) i++
            while (less(pivot, indices[j], xs, ys)) j--
            if (i <= j) {
                val tmp = indices[i]
                indices[i] = indices[j]
                indices[j] = tmp
                i++
                j--
            }
        }
        if (left < j) quickSort(indices, xs, ys, left, j)
        if (i < right) quickSort(indices, xs, ys, i, right)
    }

    private fun less(a: Int, b: Int, xs: DoubleArray, ys: DoubleArray): Boolean {
        return xs[a] < xs[b] || (xs[a] == xs[b] && ys[a] < ys[b])
    }

    private fun cross(xs: DoubleArray, ys: DoubleArray, o: Int, a: Int, b: Int): Double {
        return (xs[a] - xs[o]) * (ys[b] - ys[o]) - (ys[a] - ys[o]) * (xs[b] - xs[o])
    }

    private fun rotatingCalipers(xs: DoubleArray, ys: DoubleArray): RotatedRect {
        val n = xs.size
        var bestArea = Double.MAX_VALUE
        var bestCx = 0.0
        var bestCy = 0.0
        var bestWidth = 0.0
        var bestHeight = 0.0
        var bestAngle = 0.0

        var maxUIndex = 0
        var minUIndex = 0
        var maxVIndex = 0
        var minVIndex = 0

        for (i in 0 until n) {
            val j = (i + 1) % n
            val ex = xs[j] - xs[i]
            val ey = ys[j] - ys[i]
            val length = sqrt(ex * ex + ey * ey)
            if (length < 1e-12) continue
            val ux = ex / length
            val uy = ey / length
            val vx = -uy
            val vy = ux

            if (i == 0) {
                var maxU = Double.NEGATIVE_INFINITY
                var minU = Double.POSITIVE_INFINITY
                var maxV = Double.NEGATIVE_INFINITY
                var minV = Double.POSITIVE_INFINITY
                for (k in 0 until n) {
                    val rx = xs[k] - xs[i]
                    val ry = ys[k] - ys[i]
                    val pu = ux * rx + uy * ry
                    val pv = vx * rx + vy * ry
                    if (pu > maxU) { maxU = pu; maxUIndex = k }
                    if (pu < minU) { minU = pu; minUIndex = k }
                    if (pv > maxV) { maxV = pv; maxVIndex = k }
                    if (pv < minV) { minV = pv; minVIndex = k }
                }
            } else {
                maxUIndex = advanceMax(xs, ys, i, ux, uy, maxUIndex)
                minUIndex = advanceMin(xs, ys, i, ux, uy, minUIndex)
                maxVIndex = advanceMax(xs, ys, i, vx, vy, maxVIndex)
                minVIndex = advanceMin(xs, ys, i, vx, vy, minVIndex)
            }

            val maxU = ux * (xs[maxUIndex] - xs[i]) + uy * (ys[maxUIndex] - ys[i])
            val minU = ux * (xs[minUIndex] - xs[i]) + uy * (ys[minUIndex] - ys[i])
            val maxV = vx * (xs[maxVIndex] - xs[i]) + vy * (ys[maxVIndex] - ys[i])
            val minV = vx * (xs[minVIndex] - xs[i]) + vy * (ys[minVIndex] - ys[i])
            val width = maxU - minU
            val height = maxV - minV
            val area = width * height
            if (area < bestArea) {
                bestArea = area
                bestWidth = width
                bestHeight = height
                bestAngle = atan2(uy, ux)
                bestCx = xs[i] + ux * (minU + maxU) * 0.5 + vx * (minV + maxV) * 0.5
                bestCy = ys[i] + uy * (minU + maxU) * 0.5 + vy * (minV + maxV) * 0.5
            }
        }

        if (bestArea == Double.MAX_VALUE) {
            var minX = xs[0]
            var maxX = xs[0]
            var minY = ys[0]
            var maxY = ys[0]
            for (i in 1 until n) {
                if (xs[i] < minX) minX = xs[i]
                if (xs[i] > maxX) maxX = xs[i]
                if (ys[i] < minY) minY = ys[i]
                if (ys[i] > maxY) maxY = ys[i]
            }
            return RotatedRect(
                (minX + maxX) * 0.5,
                (minY + maxY) * 0.5,
                maxX - minX,
                maxY - minY,
                0.0,
            )
        }
        return RotatedRect(bestCx, bestCy, bestWidth, bestHeight, bestAngle)
    }

    private fun projection(xs: DoubleArray, ys: DoubleArray, i: Int, k: Int, ux: Double, uy: Double): Double {
        return ux * (xs[k] - xs[i]) + uy * (ys[k] - ys[i])
    }

    private fun advanceMax(
        xs: DoubleArray,
        ys: DoubleArray,
        i: Int,
        ux: Double,
        uy: Double,
        current: Int,
    ): Int {
        var index = current
        var steps = 0
        var value = projection(xs, ys, i, index, ux, uy)
        while (steps < xs.size) {
            val next = (index + 1) % xs.size
            val nextValue = projection(xs, ys, i, next, ux, uy)
            if (nextValue <= value + 1e-9) break
            index = next
            value = nextValue
            steps++
        }
        return index
    }

    private fun advanceMin(
        xs: DoubleArray,
        ys: DoubleArray,
        i: Int,
        ux: Double,
        uy: Double,
        current: Int,
    ): Int {
        var index = current
        var steps = 0
        var value = projection(xs, ys, i, index, ux, uy)
        while (steps < xs.size) {
            val next = (index + 1) % xs.size
            val nextValue = projection(xs, ys, i, next, ux, uy)
            if (nextValue >= value - 1e-9) break
            index = next
            value = nextValue
            steps++
        }
        return index
    }

    /** The old hull vertices, in order from the lexicographic minimum: for the 3.6.1 comparison. */
    fun hullPoints(xs: IntArray, ys: IntArray, count: Int): Pair<DoubleArray, DoubleArray> {
        val packed = LongArray(count)
        for (i in 0 until count) {
            val x = xs[i]
            val y = ys[i]
            require(x >= 0 && y >= 0) { "pixel coordinates must be non-negative" }
            packed[i] = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)
        }
        packed.sort()
        var unique = 0
        var previous = Long.MIN_VALUE
        for (value in packed) {
            if (value == previous) continue
            previous = value
            packed[unique++] = value
        }
        val hx = DoubleArray(unique)
        val hy = DoubleArray(unique)
        for (i in 0 until unique) {
            hx[i] = (packed[i] ushr 32).toDouble()
            hy[i] = (packed[i] and 0xffffffffL).toDouble()
        }
        val hull = convexHull(hx, hy, unique)
        return DoubleArray(hull.size) { hx[hull[it]] } to DoubleArray(hull.size) { hy[hull[it]] }
    }

}
