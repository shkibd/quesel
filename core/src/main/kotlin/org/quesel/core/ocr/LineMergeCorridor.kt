package org.quesel.core.ocr

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The whitespace-corridor test of [LineMerge], in its own file because LineMerge is at its line
 * budget. A difference array counts how many other lines cross each x of the gap, replacing the
 * per-x rescan of every line; the crossing counts, and with them the result, are identical.
 */
internal object LineMergeCorridor {
    /**
     * Upper bound for a gap width: every pair of pieces lies inside the union of the line bounds,
     * so the offset array only has to cover that span once per merge call.
     */
    fun width(all: Array<FloatArray>): Int {
        var minLeft = Float.POSITIVE_INFINITY
        var maxRight = Float.NEGATIVE_INFINITY
        for (bounds in all) {
            if (bounds[0] < minLeft) minLeft = bounds[0]
            if (bounds[2] > maxRight) maxRight = bounds[2]
        }
        return (maxRight - minLeft).toInt().coerceAtLeast(0)
    }

    /**
     * Whether a whitespace corridor separates the pieces: within ±2.5 text heights around them,
     * some stretch of the gap is crossed by at most one other line. Word gaps in a paragraph are
     * crossed by the lines above and below; gaps between columns, table cells or a label and its
     * value are not. [diff] is scratch of at least [width] + 1 entries; [band] at least [all]'s size.
     */
    fun crossed(
        p: FloatArray,
        q: FloatArray,
        h: Float,
        all: Array<FloatArray>,
        band: BooleanArray,
        diff: IntArray,
    ): Boolean {
        if (all.size < 4) return false
        val yc = ((p[1] + p[3]) / 2 + (q[1] + q[3]) / 2) / 2
        var bandSize = 0
        for (i in all.indices) {
            val inBand = abs((all[i][1] + all[i][3]) / 2 - yc) <= 2.5f * h
            band[i] = inBand
            if (inBand) bandSize++
        }
        if (bandSize < 4) return false
        val left = max(0, p[2].toInt()); val right = q[0].toInt()
        if (right <= left) return false
        val width = right - left
        java.util.Arrays.fill(diff, 0, width + 1, 0)
        // x is covered by a line when left <= x <= right (inclusive), exactly as the old test.
        for (i in all.indices) {
            if (!band[i]) continue
            val from = max(left, all[i][0].toInt())
            val to = min(right - 1, all[i][2].toInt())
            if (from <= to) {
                diff[from - left]++
                diff[to - left + 1]--
            }
        }
        var run = 0; var best = 0; var crossing = 0
        for (x in 0 until width) {
            crossing += diff[x]
            if (crossing <= 1) { run++; if (run > best) best = run } else run = 0
        }
        return best >= max(4f, 0.2f * h)
    }
}
