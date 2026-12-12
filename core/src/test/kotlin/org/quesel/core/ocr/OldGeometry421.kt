package org.quesel.core.ocr

import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * The pre-change double-point [Geometry.minAreaRect] path, copied from 421d694: its rotating
 * calipers still wrap with `% n`. The new branch must produce the same rectangle, bit for bit.
 */
internal object OldGeometry421 {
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

    private fun rotatingCalipers(xs: DoubleArray, ys: DoubleArray, n: Int): RotatedRect {
        var bestArea = Double.MAX_VALUE
        var bestCx = 0.0; var bestCy = 0.0
        var bestWidth = 0.0; var bestHeight = 0.0; var bestAngle = 0.0
        var maxUIndex = 0; var minUIndex = 0; var maxVIndex = 0; var minVIndex = 0

        for (i in 0 until n) {
            val j = (i + 1) % n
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
            val next = (index + 1) % n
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
            val next = (index + 1) % n
            val nextValue = projection(xs, ys, i, next, ux, uy)
            if (nextValue >= value - 1e-9) break
            index = next; value = nextValue; steps++
        }
        return index
    }
}
