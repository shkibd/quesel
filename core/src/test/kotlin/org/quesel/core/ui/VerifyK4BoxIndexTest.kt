package org.quesel.core.ui

import java.util.Random
import org.junit.Assert.fail
import org.junit.Test

/**
 * Differential test of [BoxIndex] against the old LensView check at 421d694:
 * `translatedWords.none { it.first.contains(x, y) }`, i.e. `!boxes.any { RectF.contains }`.
 * RectF.contains is `left < right && top < bottom && x >= left && x < right && y >= top &&
 * y < bottom`: empty and inverted boxes contain nothing, left/top are inclusive, right/bottom
 * exclusive.
 */
class VerifyK4BoxIndexTest {
    private fun oldContains(boxes: List<FloatArray>, x: Float, y: Float): Boolean =
        boxes.any { b -> b[0] < b[2] && b[1] < b[3] && x >= b[0] && x < b[2] && y >= b[1] && y < b[3] }

    private fun check(boxes: List<FloatArray>, cell: Float, points: List<Pair<Float, Float>>, label: String) {
        val index: BoxIndex
        try {
            index = BoxIndex(boxes, cell)
        } catch (e: RuntimeException) {
            fail("$label: BoxIndex(${sum(boxes)}, ${fmt(cell)}) threw ${e.javaClass.name}: ${e.message}")
            return
        }
        for ((x, y) in points) {
            val old = oldContains(boxes, x, y)
            val new: Boolean
            try {
                new = index.contains(x, y)
            } catch (e: RuntimeException) {
                fail("$label: contains(${fmt(x)}, ${fmt(y)}) threw ${e.javaClass.name}: ${e.message}; boxes=${sum(boxes)} cell=${fmt(cell)}")
                return
            }
            if (old != new) {
                fail("$label: contains(${fmt(x)}, ${fmt(y)}) old=$old new=$new; boxes=${sum(boxes)} cell=${fmt(cell)}")
            }
        }
    }

    // ---- hand-picked boundaries -------------------------------------------------------------

    @Test
    fun handPickedBoxes() {
        // Empty list and one box over the whole cell range.
        val rnd = Random(0x4B34_424F_5830L)
        val far = (0 until 1000).map { (rnd.nextFloat() * 2e7f - 1e7f) to (rnd.nextFloat() * 2e7f - 1e7f) }
        val singles = listOf(
            floatArrayOf(0f, 0f, 10f, 10f),
            floatArrayOf(-10f, -10f, 0f, 0f),
            floatArrayOf(-3.25f, 2.5f, 6.75f, 12.5f),
            floatArrayOf(0f, 0f, 0f, 10f), // empty width
            floatArrayOf(0f, 0f, 10f, 0f), // empty height
            floatArrayOf(10f, 10f, 0f, 0f), // inverted both
            floatArrayOf(10f, 0f, 0f, 10f), // inverted x
            floatArrayOf(0f, 10f, 10f, 0f), // inverted y
        )
        for (cell in CELLS) {
            check(emptyList(), cell, far, "empty list")
            for (box in singles) check(listOf(box), cell, edgePoints(box) + far.take(50), "single box")
        }

        // Left/top inclusive, right/bottom exclusive, -0.0 and one float next to each edge.
        val edgeBox = floatArrayOf(-2.5f, -1.5f, 7.5f, 8.5f)
        val edgePts = listOf(
            -2.5f to -1.5f, -2.5f to 8.5f, 7.5f to -1.5f, 7.5f to 8.5f,
            Math.nextDown(-2.5f) to 0f, Math.nextUp(7.5f) to 0f,
            0f to Math.nextDown(-1.5f), 0f to Math.nextUp(8.5f),
            Math.nextUp(-2.5f) to Math.nextUp(-1.5f), Math.nextDown(7.5f) to Math.nextDown(8.5f),
            -0.0f to -0.0f, 0.0f to -0.0f, -0.0f to 0.0f,
        )
        for (cell in CELLS) check(listOf(edgeBox), cell, edgePts, "edges cell=$cell")

        // Points exactly on cell borders and cell centres of a mixed box set.
        val borderBoxes = listOf(
            floatArrayOf(0f, 0f, 10f, 10f),
            floatArrayOf(-10f, -10f, 0f, 0f),
            floatArrayOf(-3.25f, 2.5f, 6.75f, 12.5f),
            floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f),
            floatArrayOf(5f, 5f, 1f, 1f),
        )
        for (cell in CELLS) {
            val pts = ArrayList<Pair<Float, Float>>()
            for (b in borderBoxes) pts.addAll(edgePoints(b))
            for (k in -25..25) {
                for (m in -3..3) {
                    pts.add((k * cell) to (m * cell))
                    pts.add(((k + 0.5f) * cell) to ((m + 0.5f) * cell))
                }
                pts.add((k * cell) to 0.5f)
                pts.add(0.5f to (k * cell))
                pts.add((k * cell) to -0.5f)
                pts.add(-0.5f to (k * cell))
            }
            check(borderBoxes, cell, pts, "borders cell=$cell")
        }

        // Adjacent boxes share an edge: the left box owns it, the right box does not.
        val adjacent = (0 until 100).map { i -> floatArrayOf(i * 10f, 0f, i * 10f + 10f, 10f) }
        for (cell in CELLS) {
            val pts = ArrayList<Pair<Float, Float>>()
            for (i in 0..100) {
                pts.add(i * 10f to 5f)
                pts.add(i * 10f to 0f)
                pts.add(i * 10f to 10f)
                pts.add(Math.nextUp(i * 10f) to 5f)
                pts.add(Math.nextDown(i * 10f) to 5f)
                pts.add(i * 10f to Math.nextUp(0f))
                pts.add(i * 10f to Math.nextDown(10f))
            }
            check(adjacent, cell, pts, "adjacent cell=$cell")
        }

        // Negative coordinates spanning several cells.
        val negative = listOf(
            floatArrayOf(-3.5f, -3.5f, -0.5f, -0.5f),
            floatArrayOf(-1000f, -1000f, -900f, -900f),
            floatArrayOf(-0.25f, 0f, 0.25f, 1f),
            floatArrayOf(-1e5f, -1f, -9.9999e4f, 1f),
        )
        for (cell in CELLS) {
            val pts = ArrayList<Pair<Float, Float>>()
            for (b in negative) pts.addAll(edgePoints(b))
            for (k in -30..30) {
                pts.add((k * cell) to (k * cell))
                pts.add((k * cell - cell / 2f) to (k * cell + cell / 2f))
            }
            check(negative, cell, pts, "negative cell=$cell")
        }

        // Non-finite boxes that are empty or inverted by the rule: everything is false.
        val emptyNonFinite = listOf(
            floatArrayOf(Float.NaN, 0f, 10f, 10f),
            floatArrayOf(0f, Float.NaN, 10f, 10f),
            floatArrayOf(0f, 0f, Float.NaN, 10f),
            floatArrayOf(0f, 0f, 10f, Float.NaN),
            floatArrayOf(Float.POSITIVE_INFINITY, 0f, Float.POSITIVE_INFINITY, 10f),
            floatArrayOf(0f, Float.NEGATIVE_INFINITY, 10f, Float.NEGATIVE_INFINITY),
            floatArrayOf(Float.POSITIVE_INFINITY, 0f, Float.NEGATIVE_INFINITY, 10f),
            floatArrayOf(0f, Float.POSITIVE_INFINITY, 10f, Float.NEGATIVE_INFINITY),
            floatArrayOf(Float.NEGATIVE_INFINITY, 0f, Float.NEGATIVE_INFINITY, 10f),
            floatArrayOf(0f, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, 10f),
        )
        val specialPts = listOf(
            Float.NaN to Float.NaN, 0f to Float.NaN, Float.NaN to 0f,
            Float.POSITIVE_INFINITY to 0f, Float.NEGATIVE_INFINITY to 0f,
            0f to Float.POSITIVE_INFINITY, 0f to Float.NEGATIVE_INFINITY,
            Float.MAX_VALUE to -Float.MAX_VALUE, -Float.MAX_VALUE to Float.MAX_VALUE,
            -0.0f to -0.0f, 0f to 0f, 5f to 5f,
        )
        for (cell in CELLS) check(emptyNonFinite, cell, specialPts, "non-finite empty cell=$cell")

        // Finite boxes asked with NaN, infinite, MAX and -0.0 points.
        val finite = listOf(floatArrayOf(0f, 0f, 10f, 10f), floatArrayOf(-10f, -10f, 0f, 0f))
        for (cell in CELLS) check(finite, cell, specialPts, "special points cell=$cell")

        // Valid boxes whose horizontal span is huge but whose row count is small.
        val wide = listOf(
            floatArrayOf(-Float.MAX_VALUE, 0f, Float.MAX_VALUE, 1f),
            floatArrayOf(Float.NEGATIVE_INFINITY, 0f, Float.POSITIVE_INFINITY, 1f),
            floatArrayOf(-1e20f, 0f, 1e20f, 10f),
        )
        val max = Float.MAX_VALUE
        val widePts = listOf(
            -max to 0f, max to 0f, Float.NEGATIVE_INFINITY to 0f, Float.POSITIVE_INFINITY to 0f,
            0f to 0f, 0f to 10f, 0f to Math.nextDown(10f), -max to 10f, max to Math.nextUp(0f),
            -1e20f to 5f, 1e20f to 5f, 5f to 5f,
        )
        for (cell in CELLS) check(wide, cell, widePts, "huge x cell=$cell")
    }

    @Test
    fun hugeOffsetTinyBoxes() {
        val rnd = Random(0x4B34_424F_5834L)
        val scale = floatArrayOf(1e6f, 1e9f, 1e12f, 1e20f, 1e30f, 1e38f)
        repeat(10_000) { round ->
            val cell = 0.5f + rnd.nextFloat() * 199.5f
            val sx = scale[rnd.nextInt(scale.size)]
            val sy = scale[rnd.nextInt(scale.size)]
            val l = (rnd.nextFloat() * 2f - 1f) * sx
            val t = (rnd.nextFloat() * 2f - 1f) * sy
            val w = (1 + rnd.nextInt(100)) * cell
            val h = (1 + rnd.nextInt(100)) * cell
            val box = floatArrayOf(l, t, l + w, t + h)
            val pts = ArrayList<Pair<Float, Float>>()
            pts.addAll(edgePoints(box))
            repeat(3) { pts.add((l + w * rnd.nextFloat()) to (t + h * rnd.nextFloat())) }
            check(listOf(box), cell, pts, "huge offset $round")
        }
    }

    // ---- memory: boxes spanning many cells --------------------------------------------------

    /**
     * The old check is O(boxes) and allocates nothing. A box of 8e6 x 8e6 float units at cell 0.5
     * once exhausted the 2 GB test heap (a row per cell). Old: contains(-4e6, -4e6) = true, (4e6, 4e6) = false.
     */
    @Test
    fun singleLargeBoxIsAnsweredWithoutRows() {
        val box = floatArrayOf(-4e6f, -4e6f, 4e6f, 4e6f)
        check(listOf(box), 0.5f, listOf(-4e6f to -4e6f, 0f to 0f, 4e6f to 4e6f, 3.9e6f to 3.9e6f), "large box")
    }

    /**
     * Zero width means the box contains nothing, so the old answer is false for every point with
     * no work. The index once built a row per vertical cell for it and exhausted the 2 GB heap.
     */
    @Test
    fun emptyBoxWithHugeVerticalSpanNeedsNoRows() {
        val box = floatArrayOf(-4e6f, -4e6f, -4e6f, 4e6f)
        check(listOf(box), 0.5f, listOf(-4e6f to -4e6f, 0f to 0f, 4e6f to 4e6f), "empty tall box")
    }

    @Test
    fun boxesSpanningManyCells() {
        val boxes = listOf(
            floatArrayOf(-1e7f, -1e7f, 1e7f, 1e7f),
            floatArrayOf(-3e7f, -3e7f, -2.9e7f, -2.9e7f),
            floatArrayOf(2.9e7f, 2.9e7f, 3e7f, 3e7f),
            floatArrayOf(-1f, -1f, 1f, 1f),
            floatArrayOf(-1e20f, -1e20f, 1e20f, 1e20f),
        )
        val rnd = Random(7)
        val pts = ArrayList<Pair<Float, Float>>()
        for (b in boxes) pts.addAll(edgePoints(b))
        repeat(500) { pts.add((rnd.nextFloat() * 6e7f - 3e7f) to (rnd.nextFloat() * 6e7f - 3e7f)) }
        for (cell in floatArrayOf(0.5f, 1f, 200f)) check(boxes, cell, pts, "many cells cell=$cell")
    }

    @Test
    fun specialCoordinates() {
        val max = Float.MAX_VALUE
        val boxes = listOf(
            floatArrayOf(Float.NaN, 0f, 10f, 10f),
            floatArrayOf(0f, 0f, 10f, Float.NaN),
            floatArrayOf(Float.POSITIVE_INFINITY, 0f, Float.POSITIVE_INFINITY, 10f),
            floatArrayOf(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
            floatArrayOf(-max, -max, max, max),
            floatArrayOf(-0.0f, -0.0f, 0.0f, 10f),
            floatArrayOf(0f, 0f, Float.MIN_VALUE, Float.MIN_VALUE),
        )
        val pts = listOf(
            Float.NaN to Float.NaN, 0f to Float.NaN, Float.POSITIVE_INFINITY to 0f,
            Float.NEGATIVE_INFINITY to 0f, 0f to Float.POSITIVE_INFINITY,
            max to 0f, -max to 0f, max to max, -max to -max,
            Math.nextDown(-max) to 0f, -0.0f to -0.0f, Float.MIN_VALUE to Float.MIN_VALUE,
        )
        for (cell in floatArrayOf(0.5f, 1f, 2.5f, 200f)) check(boxes, cell, pts, "special cell=$cell")
    }

    // ---- seeded random inputs ---------------------------------------------------------------

    @Test
    fun randomBoxSets() {
        val rnd = Random(0x4B34_424F_5831L)
        repeat(1100) { round ->
            val cell = 0.5f + rnd.nextFloat() * 199.5f
            val n = if (round < 1000) rnd.nextInt(301) else 300
            val boxes = ArrayList<FloatArray>(n)
            repeat(n) { boxes.add(randomBox(rnd)) }
            val pts = ArrayList<Pair<Float, Float>>()
            if (boxes.isNotEmpty()) {
                repeat(8) { pts.addAll(edgePoints(boxes[rnd.nextInt(boxes.size)])) }
                for (i in 0 until minOf(boxes.size, 5)) {
                    val b = boxes[i]
                    pts.add(b[0] to b[1])
                    pts.add(b[2] to b[3])
                    pts.add(Math.nextDown(b[0]) to b[1])
                    pts.add(b[0] to Math.nextDown(b[1]))
                    pts.add(Math.nextUp(b[2]) to b[3])
                    pts.add(b[2] to Math.nextUp(b[3]))
                }
            }
            repeat(12) { pts.add((rnd.nextFloat() * 2400f - 1200f) to (rnd.nextFloat() * 2400f - 1200f)) }
            pts.addAll(gridPoints(rnd, cell, 8))
            check(boxes, cell, pts, "random set $round")
        }
    }

    @Test
    fun largeButFeasibleBoxesStayExact() {
        val rnd = Random(0x4B34_424F_5836L)
        val box = floatArrayOf(-2e6f, -2e6f, 2e6f, 2e6f)
        val pts = ArrayList<Pair<Float, Float>>()
        pts.addAll(edgePoints(box))
        repeat(5000) { pts.add((rnd.nextFloat() * 4.4e6f - 2.2e6f) to (rnd.nextFloat() * 4.4e6f - 2.2e6f)) }
        check(listOf(box), 0.5f, pts, "large feasible box")
    }

    @Test
    fun randomEmptyAndInvertedBoxes() {
        val rnd = Random(0x4B34_424F_5835L)
        repeat(10_000) { round ->
            val cell = 0.5f + rnd.nextFloat() * 199.5f
            // Huge and non-finite values only on x: a vertical span drives row storage, and these
            // boxes are empty or inverted by the RectF rule anyway.
            val box = floatArrayOf(
                randomCoord(rnd, rnd.nextInt(6)),
                randomCoord(rnd, rnd.nextInt(3)),
                randomCoord(rnd, rnd.nextInt(6)),
                randomCoord(rnd, rnd.nextInt(3)),
            )
            perturb(box, rnd)
            if (box[0] < box[2] && box[1] < box[3]) box[2] = box[0] // a swap can make it valid again
            val pts = ArrayList<Pair<Float, Float>>()
            pts.addAll(edgePoints(box))
            pts.add(randomCoord(rnd, 4) to randomCoord(rnd, 5))
            check(listOf(box), cell, pts, "empty random $round")
        }
    }

    // ---- generators -------------------------------------------------------------------------

    private fun perturb(box: FloatArray, rnd: Random) {
        when (rnd.nextInt(4)) {
            0 -> box[2] = box[0]
            1 -> box[3] = box[1]
            2 -> {
                val t = box[0]
                box[0] = box[2]
                box[2] = t
            }
            else -> {
                val t = box[1]
                box[1] = box[3]
                box[3] = t
            }
        }
    }

    /** Small finite boxes: normal, tiny and half-integer edges, sometimes empty or inverted. */
    private fun randomBox(rnd: Random): FloatArray {
        val box = floatArrayOf(
            randomCoord(rnd, rnd.nextInt(3)),
            randomCoord(rnd, rnd.nextInt(3)),
            randomCoord(rnd, rnd.nextInt(3)),
            randomCoord(rnd, rnd.nextInt(3)),
        )
        if (rnd.nextBoolean()) perturb(box, rnd)
        return box
    }

    private fun randomCoord(rnd: Random, kind: Int): Float = when (kind) {
        0 -> rnd.nextFloat() * 2000f - 1000f
        1 -> rnd.nextFloat() * 4f - 2f
        2 -> (rnd.nextInt(4001) - 2000).toFloat() / 2f
        3 -> (rnd.nextFloat() * 2f - 1f) * 1e7f
        4 -> (rnd.nextFloat() * 2f - 1f) * Float.MAX_VALUE
        else -> when (rnd.nextInt(4)) {
            0 -> Float.NaN
            1 -> Float.POSITIVE_INFINITY
            2 -> Float.NEGATIVE_INFINITY
            else -> -0.0f
        }
    }

    /** Corners, exact edges, the floats next to the edges and the centre. */
    private fun edgePoints(box: FloatArray): List<Pair<Float, Float>> {
        val l = box[0]
        val t = box[1]
        val r = box[2]
        val b = box[3]
        val xs = listOf(l, r, Math.nextUp(l), Math.nextDown(r), l + (r - l) / 2f)
        val ys = listOf(t, b, Math.nextUp(t), Math.nextDown(b), t + (b - t) / 2f)
        val out = ArrayList<Pair<Float, Float>>(xs.size * ys.size)
        for (x in xs) for (y in ys) out.add(x to y)
        return out
    }

    /** Points exactly on and halfway between cell borders. */
    private fun gridPoints(rnd: Random, cell: Float, count: Int): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>(count)
        repeat(count) {
            val kx = rnd.nextInt(1601) - 800
            val ky = rnd.nextInt(1601) - 800
            if (rnd.nextBoolean()) out.add((kx * cell) to (ky * cell))
            else out.add(((kx + 0.5f) * cell) to ((ky + 0.5f) * cell))
        }
        return out
    }

    private fun fmt(f: Float): String = "$f [0x${Integer.toHexString(f.toRawBits())}]"

    private fun sum(boxes: List<FloatArray>): String {
        val b = StringBuilder("n=${boxes.size}")
        for (i in 0 until minOf(boxes.size, 6)) {
            b.append(" [").append(boxes[i].joinToString(", ") { fmt(it) }).append("]")
        }
        if (boxes.size > 6) b.append(" ...")
        return b.toString()
    }

    private companion object {
        val CELLS = floatArrayOf(0.5f, 1f, 2.5f, 7.3f, 16f, 200f)
    }
}
