package org.quesel.core.ocr

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.sqrt

/** Rotated rectangle: centre, side lengths and the angle of the [width] axis. */
internal data class RotatedRect(
    val cx: Double,
    val cy: Double,
    val width: Double,
    val height: Double,
    val angle: Double,
) {
    val minSide: Double get() = min(width, height)

    /** Corners in cyclic order, starting at the (-width/2, -height/2) corner. */
    fun corners(): DoubleArray {
        val c = kotlin.math.cos(angle); val s = kotlin.math.sin(angle)
        val hw = width * 0.5; val hh = height * 0.5
        val ux = c * hw; val uy = s * hw
        val vx = -s * hh; val vy = c * hh
        return doubleArrayOf(
            cx - ux - vx, cy - uy - vy, cx + ux - vx, cy + uy - vy,
            cx + ux + vx, cy + uy + vy, cx - ux + vx, cy - uy + vy,
        )
    }
}

/**
 * Caller-owned working arrays for [Geometry.minAreaRect]'s pixel path: one per detector thread,
 * reused for every text box instead of allocating per box.
 */
internal class HullScratch {
    var columnMin = IntArray(0)
    var columnMax = IntArray(0)
    var hullXs = DoubleArray(0)
    var hullYs = DoubleArray(0)
    /** Points written to [hullXs]/[hullYs] by the last [Geometry.minAreaRect] call. */
    var hullSize = 0

    fun ensure(columns: Int) {
        if (columnMin.size >= columns) return
        columnMin = IntArray(columns); columnMax = IntArray(columns)
        // The monotone chain can stack up to twice the point count while the upper hull is built.
        hullXs = DoubleArray(4 * columns + 2); hullYs = DoubleArray(4 * columns + 2)
    }
}

/** Geometry used by the DB post-process: convex hull, minimum-area rectangle and unclip. */
internal object Geometry {

    fun minAreaRect(xs: IntArray, ys: IntArray, count: Int): RotatedRect {
        require(count > 0 && xs.size >= count && ys.size >= count)
        if (count == 1) return RotatedRect(xs[0].toDouble(), ys[0].toDouble(), 0.0, 0.0, 0.0)
        return minAreaRect(xs, ys, count, HullScratch())
    }

    /**
     * The same rectangle, reusing [scratch]: the detection hot path fits one per component, so
     * nothing is allocated per box once the buffers have grown.
     *
     * Only the lowest and highest point of an x can be a hull vertex; visiting those columns in
     * order replaces sorting every point. The chain keeps the old vertex order and start point,
     * which the rotating calipers rely on for identical rectangles. Coordinates are pixel
     * positions inside the probability map, so their span fits its width.
     */
    fun minAreaRect(xs: IntArray, ys: IntArray, count: Int, scratch: HullScratch): RotatedRect {
        require(count > 0 && xs.size >= count && ys.size >= count)
        if (count == 1) {
            scratch.ensure(1)
            scratch.hullXs[0] = xs[0].toDouble(); scratch.hullYs[0] = ys[0].toDouble(); scratch.hullSize = 1
            return RotatedRect(xs[0].toDouble(), ys[0].toDouble(), 0.0, 0.0, 0.0)
        }
        var minX = xs[0]; var maxX = xs[0]
        for (i in 0 until count) {
            val x = xs[i]
            if (x < minX) minX = x
            if (x > maxX) maxX = x
        }
        val columns = maxX - minX + 1
        scratch.ensure(columns)
        val columnMin = scratch.columnMin; val columnMax = scratch.columnMax
        java.util.Arrays.fill(columnMin, 0, columns, Int.MAX_VALUE)
        java.util.Arrays.fill(columnMax, 0, columns, Int.MIN_VALUE)
        for (i in 0 until count) {
            val x = xs[i]; val y = ys[i]
            require(x >= 0 && y >= 0) { "pixel coordinates must be non-negative" }
            val column = x - minX
            if (y < columnMin[column]) columnMin[column] = y
            if (y > columnMax[column]) columnMax[column] = y
        }
        val hullXs = scratch.hullXs; val hullYs = scratch.hullYs
        var points = 0
        for (column in 0 until columns) {
            val low = columnMin[column]; val high = columnMax[column]
            if (low == Int.MAX_VALUE) continue // no point at this x
            val x = (minX + column).toDouble()
            hullXs[points] = x; hullYs[points] = low.toDouble(); points++
            if (high != low) { hullXs[points] = x; hullYs[points] = high.toDouble(); points++ }
        }
        if (points == 1) { scratch.hullSize = 1; return RotatedRect(hullXs[0], hullYs[0], 0.0, 0.0, 0.0) }
        var size = 0
        for (i in 0 until points) {
            val x = hullXs[i]; val y = hullYs[i]
            while (size >= 2 && cross(hullXs, hullYs, size - 2, size - 1, x, y) <= 0.0) size--
            hullXs[size] = x; hullYs[size] = y; size++
        }
        val lowerSize = size + 1
        var first = true
        for (column in columns - 1 downTo 0) {
            val low = columnMin[column]; val high = columnMax[column]
            if (low == Int.MAX_VALUE) continue
            var pass = 0
            val passes = if (low == high) 1 else 2
            while (pass < passes) {
                val y = if (pass == 0) high else low
                pass++
                if (first) { first = false; continue }
                val x = (minX + column).toDouble(); val yd = y.toDouble()
                while (size >= lowerSize && cross(hullXs, hullYs, size - 2, size - 1, x, yd) <= 0.0) size--
                hullXs[size] = x; hullYs[size] = yd; size++
            }
        }
        if (size > 1) size--
        if (size == 2) {
            scratch.hullSize = 2
            val dx = hullXs[1] - hullXs[0]; val dy = hullYs[1] - hullYs[0]
            return RotatedRect(
                (hullXs[0] + hullXs[1]) * 0.5, (hullYs[0] + hullYs[1]) * 0.5,
                sqrt(dx * dx + dy * dy), 0.0, atan2(dy, dx),
            )
        }
        scratch.hullSize = size
        return rotatingCalipers(hullXs, hullYs, size)
    }

    /** The cold decimal path: sorts and de-duplicates the points, then runs the same calipers. */
    fun minAreaRect(xs: DoubleArray, ys: DoubleArray): RotatedRect {
        require(xs.size == ys.size && xs.isNotEmpty())
        val order = sortedIndices(xs, ys)
        val px = DoubleArray(order.size); val py = DoubleArray(order.size)
        var unique = 0
        for (index in order) {
            val x = xs[index]; val y = ys[index]
            if (unique == 0 || x != px[unique - 1] || y != py[unique - 1]) {
                px[unique] = x; py[unique] = y; unique++
            }
        }
        if (unique == 1) return RotatedRect(px[0], py[0], 0.0, 0.0, 0.0)
        val hull = convexHull(px, py, unique)
        val hullSize = hull.size
        val hx = DoubleArray(hullSize); val hy = DoubleArray(hullSize)
        for (i in 0 until hullSize) { hx[i] = px[hull[i]]; hy[i] = py[hull[i]] }
        if (hullSize == 1) return RotatedRect(hx[0], hy[0], 0.0, 0.0, 0.0)
        if (hullSize == 2) {
            val dx = hx[1] - hx[0]; val dy = hy[1] - hy[0]
            return RotatedRect(
                (hx[0] + hx[1]) * 0.5, (hy[0] + hy[1]) * 0.5,
                sqrt(dx * dx + dy * dy), 0.0, atan2(dy, dx),
            )
        }
        return rotatingCalipers(hx, hy, hullSize)
    }

    /** Grows all four sides of a rectangle by `area * ratio / perimeter`. */
    fun unclip(rect: RotatedRect, ratio: Double = 1.5): RotatedRect {
        val perimeter = 2.0 * (rect.width + rect.height)
        val distance = if (perimeter > 0.0) rect.width * rect.height * ratio / perimeter else 0.0
        return RotatedRect(rect.cx, rect.cy, rect.width + 2.0 * distance, rect.height + 2.0 * distance, rect.angle)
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
        var a = 0; var b = 1; var c = 2; var d = 3
        if (before(b, a)) { val t = a; a = b; b = t }
        if (before(d, c)) { val t = c; c = d; d = t }
        if (before(c, a)) { val t = a; a = c; c = t }
        if (before(d, b)) { val t = b; b = d; d = t }
        if (before(c, b)) { val t = b; b = c; c = t }
        val l0: Int; val l1: Int
        if (ys[a] <= ys[b]) { l0 = a; l1 = b } else { l0 = b; l1 = a }
        val r0: Int; val r1: Int
        if (ys[c] <= ys[d]) { r0 = c; r1 = d } else { r0 = d; r1 = c }
        val tlX = xs[l0]; val tlY = ys[l0]; val blX = xs[l1]; val blY = ys[l1]
        val trX = xs[r0]; val trY = ys[r0]; val brX = xs[r1]; val brY = ys[r1]
        xs[0] = tlX; ys[0] = tlY
        xs[1] = trX; ys[1] = trY
        xs[2] = brX; ys[2] = brY
        xs[3] = blX; ys[3] = blY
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
        var i = left; var j = right
        val pivot = indices[(left + right) ushr 1]
        while (i <= j) {
            while (less(indices[i], pivot, xs, ys)) i++
            while (less(pivot, indices[j], xs, ys)) j--
            if (i <= j) { val tmp = indices[i]; indices[i] = indices[j]; indices[j] = tmp; i++; j-- }
        }
        if (left < j) quickSort(indices, xs, ys, left, j)
        if (i < right) quickSort(indices, xs, ys, i, right)
    }

    private fun less(a: Int, b: Int, xs: DoubleArray, ys: DoubleArray): Boolean =
        xs[a] < xs[b] || (xs[a] == xs[b] && ys[a] < ys[b])

    private fun cross(xs: DoubleArray, ys: DoubleArray, o: Int, a: Int, b: Int): Double =
        (xs[a] - xs[o]) * (ys[b] - ys[o]) - (ys[a] - ys[o]) * (xs[b] - xs[o])

    /** The same cross product against a point that is not stored in the arrays yet. */
    private fun cross(xs: DoubleArray, ys: DoubleArray, o: Int, a: Int, bx: Double, by: Double): Double =
        (xs[a] - xs[o]) * (by - ys[o]) - (ys[a] - ys[o]) * (bx - xs[o])

    private fun rotatingCalipers(xs: DoubleArray, ys: DoubleArray, n: Int): RotatedRect {
        var bestArea = Double.MAX_VALUE
        var bestCx = 0.0; var bestCy = 0.0
        var bestWidth = 0.0; var bestHeight = 0.0; var bestAngle = 0.0
        var maxUIndex = 0; var minUIndex = 0; var maxVIndex = 0; var minVIndex = 0

        for (i in 0 until n) {
            // The last edge wraps to 0: a branch is cheaper than integer division on ARM64.
            val j = if (i + 1 == n) 0 else i + 1
            val ex = xs[j] - xs[i]; val ey = ys[j] - ys[i]
            val length = sqrt(ex * ex + ey * ey)
            if (length < 1e-12) continue
            val ux = ex / length; val uy = ey / length
            val vx = -uy; val vy = ux

            if (i == 0) {
                var maxU = Double.NEGATIVE_INFINITY; var minU = Double.POSITIVE_INFINITY
                var maxV = Double.NEGATIVE_INFINITY; var minV = Double.POSITIVE_INFINITY
                for (k in 0 until n) {
                    val rx = xs[k] - xs[i]; val ry = ys[k] - ys[i]
                    val pu = ux * rx + uy * ry; val pv = vx * rx + vy * ry
                    if (pu > maxU) { maxU = pu; maxUIndex = k }
                    if (pu < minU) { minU = pu; minUIndex = k }
                    if (pv > maxV) { maxV = pv; maxVIndex = k }
                    if (pv < minV) { minV = pv; minVIndex = k }
                }
            } else {
                maxUIndex = advanceMax(xs, ys, n, i, ux, uy, maxUIndex)
                minUIndex = advanceMin(xs, ys, n, i, ux, uy, minUIndex)
                maxVIndex = advanceMax(xs, ys, n, i, vx, vy, maxVIndex)
                minVIndex = advanceMin(xs, ys, n, i, vx, vy, minVIndex)
            }

            val maxU = ux * (xs[maxUIndex] - xs[i]) + uy * (ys[maxUIndex] - ys[i])
            val minU = ux * (xs[minUIndex] - xs[i]) + uy * (ys[minUIndex] - ys[i])
            val maxV = vx * (xs[maxVIndex] - xs[i]) + vy * (ys[maxVIndex] - ys[i])
            val minV = vx * (xs[minVIndex] - xs[i]) + vy * (ys[minVIndex] - ys[i])
            val width = maxU - minU; val height = maxV - minV
            val area = width * height
            if (area < bestArea) {
                bestArea = area; bestWidth = width; bestHeight = height; bestAngle = atan2(uy, ux)
                bestCx = xs[i] + ux * (minU + maxU) * 0.5 + vx * (minV + maxV) * 0.5
                bestCy = ys[i] + uy * (minU + maxU) * 0.5 + vy * (minV + maxV) * 0.5
            }
        }

        if (bestArea == Double.MAX_VALUE) {
            var minX = xs[0]; var maxX = xs[0]; var minY = ys[0]; var maxY = ys[0]
            for (i in 1 until n) {
                if (xs[i] < minX) minX = xs[i]
                if (xs[i] > maxX) maxX = xs[i]
                if (ys[i] < minY) minY = ys[i]
                if (ys[i] > maxY) maxY = ys[i]
            }
            return RotatedRect((minX + maxX) * 0.5, (minY + maxY) * 0.5, maxX - minX, maxY - minY, 0.0)
        }
        return RotatedRect(bestCx, bestCy, bestWidth, bestHeight, bestAngle)
    }

    private fun projection(xs: DoubleArray, ys: DoubleArray, i: Int, k: Int, ux: Double, uy: Double): Double =
        ux * (xs[k] - xs[i]) + uy * (ys[k] - ys[i])

    private fun advanceMax(xs: DoubleArray, ys: DoubleArray, n: Int, i: Int, ux: Double, uy: Double, current: Int): Int {
        var index = current; var steps = 0
        var value = projection(xs, ys, i, index, ux, uy)
        while (steps < n) {
            val next = if (index + 1 == n) 0 else index + 1
            val nextValue = projection(xs, ys, i, next, ux, uy)
            if (nextValue <= value + 1e-9) break
            index = next; value = nextValue; steps++
        }
        return index
    }

    private fun advanceMin(xs: DoubleArray, ys: DoubleArray, n: Int, i: Int, ux: Double, uy: Double, current: Int): Int {
        var index = current; var steps = 0
        var value = projection(xs, ys, i, index, ux, uy)
        while (steps < n) {
            val next = if (index + 1 == n) 0 else index + 1
            val nextValue = projection(xs, ys, i, next, ux, uy)
            if (nextValue >= value - 1e-9) break
            index = next; value = nextValue; steps++
        }
        return index
    }
}
