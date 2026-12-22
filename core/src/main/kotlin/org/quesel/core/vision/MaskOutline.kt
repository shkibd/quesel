package org.quesel.core.vision

import kotlin.math.abs
import kotlin.math.hypot

/**
 * The outline of a segmentation mask given as a logit grid (positive = inside), traced with
 * marching squares so the edge falls between grid cells where the logits cross zero: a
 * 112 x 256 grid over a phone screen still gives smooth outlines instead of 10 px steps.
 */
object MaskOutline {
    /**
     * The outer edge of the mask's largest part as one closed loop in grid coordinates (cell
     * centres at integer positions, interleaved x, y); null for an empty mask. Holes and smaller
     * parts are left out.
     */
    fun trace(logits: FloatArray, width: Int, height: Int, offset: Int = 0): FloatArray? {
        require(width > 0 && height > 0 && logits.size >= offset + width * height) { "logit grid is smaller than $width x $height" }
        // Values off the grid read as outside, so every outline closes one cell beyond it.
        fun v(x: Int, y: Int): Float =
            if (x < 0 || y < 0 || x >= width || y >= height) OUTSIDE else logits[offset + y * width + x]
        // An edge point is named by the grid edge it lies on: the horizontal one right of cell
        // (x, y) or the vertical one below it. Each has exactly one successor along the outline.
        val stride = width + 2
        fun right(x: Int, y: Int) = ((y + 1) * stride + x + 1) * 2
        fun below(x: Int, y: Int) = ((y + 1) * stride + x + 1) * 2 + 1
        val next = IntArray(stride * (height + 2) * 2) { NONE }
        for (y in -1 until height) for (x in -1 until width) {
            val tl = v(x, y); val tr = v(x + 1, y); val br = v(x + 1, y + 1); val bl = v(x, y + 1)
            val case = (if (tl > 0) 8 else 0) or (if (tr > 0) 4 else 0) or (if (br > 0) 2 else 0) or (if (bl > 0) 1 else 0)
            if (case == 0 || case == 15) continue
            val top = right(x, y); val bottom = right(x, y + 1); val left = below(x, y); val rightEdge = below(x + 1, y)
            val joined = tl + tr + br + bl > 0 // a saddle: whether the two inside corners touch
            // Every segment runs the same way round the inside, so the pieces chain into loops.
            when (case) {
                1 -> next[bottom] = left
                2 -> next[rightEdge] = bottom
                3 -> next[rightEdge] = left
                4 -> next[top] = rightEdge
                5 -> if (joined) { next[top] = left; next[bottom] = rightEdge } else { next[top] = rightEdge; next[bottom] = left }
                6 -> next[top] = bottom
                7 -> next[top] = left
                8 -> next[left] = top
                9 -> next[bottom] = top
                10 -> if (joined) { next[left] = bottom; next[rightEdge] = top } else { next[left] = top; next[rightEdge] = bottom }
                11 -> next[rightEdge] = top
                12 -> next[left] = rightEdge
                13 -> next[bottom] = rightEdge
                14 -> next[left] = bottom
            }
        }
        var best: FloatArray? = null
        var bestArea = 0f
        for (start in next.indices) {
            if (next[start] == NONE) continue
            var points = FloatArray(64)
            var n = 0
            var k = start
            while (next[k] != NONE) {
                val cell = k / 2
                val x = cell % stride - 1
                val y = cell / stride - 1
                val a = v(x, y)
                val b = if (k % 2 == 0) v(x + 1, y) else v(x, y + 1)
                val t = a / (a - b)
                if (n == points.size) points = points.copyOf(n * 2)
                points[n++] = if (k % 2 == 0) x + t else x.toFloat()
                points[n++] = if (k % 2 == 0) y.toFloat() else y + t
                val following = next[k]
                next[k] = NONE
                k = following
            }
            val loop = points.copyOf(n)
            // A hole is always smaller than the part it is in, so the largest loop is an outer edge.
            val area = abs(signedArea(loop))
            if (n >= 6 && area > bestArea) { best = loop; bestArea = area }
        }
        return best
    }

    /** Maps a grid outline to frame pixels for a grid of [gridW] x [gridH] cells over [frameW] x [frameH]. */
    fun toFrame(loop: FloatArray, gridW: Int, gridH: Int, frameW: Int, frameH: Int): FloatArray {
        val sx = frameW.toFloat() / gridW
        val sy = frameH.toFloat() / gridH
        return FloatArray(loop.size) { i ->
            if (i % 2 == 0) ((loop[i] + 0.5f) * sx).coerceIn(0f, frameW.toFloat())
            else ((loop[i] + 0.5f) * sy).coerceIn(0f, frameH.toFloat())
        }
    }

    /** Shoelace area of an interleaved x, y loop (sign tells the winding). */
    fun signedArea(loop: FloatArray): Float {
        var s = 0f
        val n = loop.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            s += loop[2 * i] * loop[2 * j + 1] - loop[2 * j] * loop[2 * i + 1]
        }
        return s / 2f
    }

    fun perimeter(loop: FloatArray): Float {
        var s = 0f
        val n = loop.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            s += hypot(loop[2 * j] - loop[2 * i], loop[2 * j + 1] - loop[2 * i + 1])
        }
        return s
    }

    /** The convex hull of [loop], in the same form (Andrew's monotone chain). */
    fun hull(loop: FloatArray): FloatArray {
        val order = (0 until loop.size / 2).sortedWith(compareBy({ loop[2 * it] }, { loop[2 * it + 1] }))
        if (order.size < 3) return loop
        val h = IntArray(order.size * 2)
        var n = 0
        fun add(i: Int, floor: Int) {
            while (n >= floor + 2 && cross(loop, h[n - 2], h[n - 1], i) <= 0f) n--
            h[n++] = i
        }
        for (i in order) add(i, 0)
        val lower = n - 1
        for (k in order.size - 2 downTo 0) add(order[k], lower)
        n-- // the start point was added again at the end
        return FloatArray(n * 2) { i -> loop[2 * h[i / 2] + i % 2] }
    }

    /** [loop] with fewer points: none of those left out is further than [slack] from the new line (Ramer, Douglas, Peucker). */
    fun simplify(loop: FloatArray, slack: Float): FloatArray {
        val n = loop.size / 2
        if (n < 4) return loop
        fun x(i: Int) = loop[2 * (i % n)]
        fun y(i: Int) = loop[2 * (i % n) + 1]
        val keep = BooleanArray(n)
        // A closed line has no ends to start from: the first point and the one furthest from it are kept.
        val far = (1 until n).maxBy { hypot(x(it) - x(0), y(it) - y(0)) }
        keep[0] = true; keep[far] = true
        val open = arrayListOf(0 to far, far to n)
        while (open.isNotEmpty()) {
            val (a, b) = open.removeAt(open.size - 1)
            val dx = x(b) - x(a); val dy = y(b) - y(a)
            val length = maxOf(hypot(dx, dy), 1e-6f)
            var worst = -1
            var most = slack
            for (i in a + 1 until b) {
                val off = abs(dx * (y(i) - y(a)) - dy * (x(i) - x(a))) / length
                if (off > most) { most = off; worst = i }
            }
            if (worst < 0) continue
            keep[worst] = true
            open += a to worst; open += worst to b
        }
        val kept = (0 until n).filter { keep[it] }
        return if (kept.size < 3) loop else FloatArray(kept.size * 2) { loop[2 * kept[it / 2] + it % 2] }
    }

    /** Whether ([x], [y]) lies inside [loop] (even-odd rule). */
    fun contains(loop: FloatArray, x: Float, y: Float): Boolean {
        var inside = false
        val n = loop.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val yi = loop[2 * i + 1]
            val yj = loop[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (loop[2 * j] - loop[2 * i]) * (y - yi) / (yj - yi) + loop[2 * i]) inside = !inside
            j = i
        }
        return inside
    }

    private fun cross(p: FloatArray, o: Int, a: Int, b: Int): Float =
        (p[2 * a] - p[2 * o]) * (p[2 * b + 1] - p[2 * o + 1]) - (p[2 * a + 1] - p[2 * o + 1]) * (p[2 * b] - p[2 * o])

    private const val OUTSIDE = -1f
    private const val NONE = -1
}
