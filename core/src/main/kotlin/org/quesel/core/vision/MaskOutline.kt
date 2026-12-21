package org.quesel.core.vision

import org.quesel.core.geom.Box
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Outlines of a segmentation mask given as a logit grid (positive = inside), traced with
 * marching squares so the edge falls between grid cells where the logits cross zero: a
 * 112 x 256 grid over a phone screen still gives smooth outlines instead of 10 px steps.
 *
 * Only the cells inside a window (the detector's box, a little larger) count, so a mask that
 * leaks across the screen stays with its object. Holes and specks are dropped: the glow follows
 * the outer edge of the object's main parts.
 */
object MaskOutline {
    /**
     * Closed outer outlines in grid coordinates (cell centres at integer positions), each as
     * interleaved x, y. [window] is in grid coordinates; [minShare] drops parts smaller than that
     * share of the largest part's area.
     */
    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
    fun trace(logits: FloatArray, width: Int, height: Int, window: Box? = null, minShare: Float = 0.05f): List<FloatArray> {
        require(logits.size >= width * height) { "logit grid is smaller than $width x $height" }
        val x0 = window?.let { max(0, it.left.toInt()) } ?: 0
        val y0 = window?.let { max(0, it.top.toInt()) } ?: 0
        val x1 = window?.let { min(width - 1, it.right.toInt() + 1) } ?: (width - 1)
        val y1 = window?.let { min(height - 1, it.bottom.toInt() + 1) } ?: (height - 1)
        if (x1 <= x0 || y1 <= y0) return emptyList()
        // Values outside the window read as outside, one cell beyond it on every side, so every
        // outline closes inside the padded window.
        fun v(x: Int, y: Int): Float =
            if (x < x0 || y < y0 || x > x1 || y > y1) OUTSIDE else logits[y * width + x]

        // Edge points: horizontal edge (x, y)-(x+1, y) and vertical edge (x, y)-(x, y+1), keyed.
        val gw = x1 - x0 + 3
        fun hKey(x: Int, y: Int) = ((y - y0 + 1) * gw + (x - x0 + 1)) * 2
        fun vKey(x: Int, y: Int) = ((y - y0 + 1) * gw + (x - x0 + 1)) * 2 + 1
        val px = HashMap<Int, Float>()
        val py = HashMap<Int, Float>()
        fun point(key: Int, ax: Int, ay: Int, bx: Int, by: Int): Int {
            if (key !in px) {
                val va = v(ax, ay)
                val vb = v(bx, by)
                val t = (va / (va - vb)).coerceIn(0f, 1f)
                px[key] = ax + (bx - ax) * t
                py[key] = ay + (by - ay) * t
            }
            return key
        }
        val next = HashMap<Int, Int>()
        val prev = HashMap<Int, Int>()
        fun link(a: Int, b: Int) { next[a] = b; prev[b] = a }

        for (y in y0 - 1..y1) for (x in x0 - 1..x1) {
            val tl = v(x, y) > 0; val tr = v(x + 1, y) > 0
            val br = v(x + 1, y + 1) > 0; val bl = v(x, y + 1) > 0
            val case = (if (tl) 8 else 0) or (if (tr) 4 else 0) or (if (br) 2 else 0) or (if (bl) 1 else 0)
            if (case == 0 || case == 15) continue
            val top = point(hKey(x, y), x, y, x + 1, y)
            val right = point(vKey(x + 1, y), x + 1, y, x + 1, y + 1)
            val bottom = point(hKey(x, y + 1), x, y + 1, x + 1, y + 1)
            val left = point(vKey(x, y), x, y, x, y + 1)
            // Every segment runs the same way round the inside, so the pieces chain into loops.
            when (case) {
                1 -> link(bottom, left)
                2 -> link(right, bottom)
                3 -> link(right, left)
                4 -> link(top, right)
                5 -> if (center(v(x, y), v(x + 1, y), v(x + 1, y + 1), v(x, y + 1)) > 0) {
                    link(top, left); link(bottom, right)
                } else { link(top, right); link(bottom, left) }
                6 -> link(top, bottom)
                7 -> link(top, left)
                8 -> link(left, top)
                9 -> link(bottom, top)
                10 -> if (center(v(x, y), v(x + 1, y), v(x + 1, y + 1), v(x, y + 1)) > 0) {
                    link(left, bottom); link(right, top)
                } else { link(left, top); link(right, bottom) }
                11 -> link(right, top)
                12 -> link(left, right)
                13 -> link(bottom, right)
                14 -> link(left, bottom)
            }
        }

        val loops = ArrayList<FloatArray>()
        val areas = ArrayList<Float>()
        val seen = HashSet<Int>()
        for (start in next.keys) {
            if (start in seen) continue
            val xs = ArrayList<Float>()
            var k = start
            while (k !in seen) {
                seen.add(k)
                xs.add(px.getValue(k)); xs.add(py.getValue(k))
                k = next[k] ?: break
            }
            if (k != start || xs.size < 6) continue
            val loop = xs.toFloatArray()
            loops.add(loop)
            areas.add(signedArea(loop))
        }
        // Outer outlines and holes wind in opposite directions; the outer ones share the sign
        // of the largest loop.
        val biggest = areas.indices.maxByOrNull { abs(areas[it]) } ?: return emptyList()
        val sign = areas[biggest] > 0
        val keep = abs(areas[biggest]) * minShare
        return loops.indices.filter { (areas[it] > 0) == sign && abs(areas[it]) >= keep }
            .sortedByDescending { abs(areas[it]) }.map { loops[it] }
    }

    /** Maps grid outlines to frame pixels for a grid of [gridW] x [gridH] cells over [frameW] x [frameH]. */
    fun toFrame(loops: List<FloatArray>, gridW: Int, gridH: Int, frameW: Int, frameH: Int): List<FloatArray> {
        val sx = frameW.toFloat() / gridW
        val sy = frameH.toFloat() / gridH
        return loops.map { l -> FloatArray(l.size) { i -> if (i % 2 == 0) (l[i] + 0.5f) * sx else (l[i] + 0.5f) * sy } }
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

    private fun center(a: Float, b: Float, c: Float, d: Float) = (a + b + c + d) / 4f

    private const val OUTSIDE = -1f
}
