package org.quesel.core.ui

import kotlin.math.floor

/**
 * Point-in-box queries over boxes given as left, top, right, bottom, for the text overlay's
 * merged word list. Boxes are bucketed by [cell]-high rows, so a point is tested only against the
 * boxes that can contain its row rather than against every box. The answer is exactly the one a
 * test of every box gives: the rows only prune candidates.
 */
class BoxIndex(boxes: List<FloatArray>, private val cell: Float) {
    private val rows = HashMap<Int, MutableList<FloatArray>>()
    /** Boxes taller than [MAX_ROWS] rows: tested for every point instead of filling rows. */
    private val tall = ArrayList<FloatArray>()

    init {
        require(cell > 0f) { "cell must be positive" }
        for (box in boxes) {
            // An empty, inverted or NaN box contains no point: it needs no row at all.
            if (!(box[0] < box[2] && box[1] < box[3])) continue
            // A point inside the box has a row between these two, so no other row can match.
            val first = rowOf(box[1]); val last = rowOf(box[3])
            // Long arithmetic: the span of huge coordinates overflows an Int.
            if (last.toLong() - first > MAX_ROWS) { tall += box; continue }
            for (row in first..last) rows.getOrPut(row) { ArrayList() } += box
        }
    }

    /** Whether any box contains ([x], [y]); the same rule as Android's `RectF.contains`. */
    fun contains(x: Float, y: Float): Boolean =
        rows[rowOf(y)]?.any { b -> inside(b, x, y) } == true || tall.any { b -> inside(b, x, y) }

    private fun inside(b: FloatArray, x: Float, y: Float) = b[0] <= x && x < b[2] && b[1] <= y && y < b[3]

    private fun rowOf(value: Float) = floor(value / cell).toInt()

    private companion object {
        // Screen boxes span a few rows; this only bounds pathological input (huge coordinates).
        const val MAX_ROWS = 4096L
    }
}
