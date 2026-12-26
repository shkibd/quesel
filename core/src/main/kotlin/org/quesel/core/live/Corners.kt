package org.quesel.core.live

import kotlin.random.Random

/**
 * Points of a frame that can be found again in the next one, each with what is around it as 256
 * comparisons of brightness (the BRIEF descriptor). The strongest corner of every small cell is
 * taken, so they are spread over the screen instead of crowding on its busiest part.
 */
class Corners private constructor(val count: Int, val x: IntArray, val y: IntArray) {
    /** What is around each point, seen at [scale]: 1.5 compares as if the frame were enlarged that much. */
    fun describe(smooth: Smooth, scale: Float): LongArray {
        val out = LongArray(count * WORDS)
        val dx = IntArray(PAIRS * 2) { (PATTERN[it * 2] / scale).toRounded() }
        val dy = IntArray(PAIRS * 2) { (PATTERN[it * 2 + 1] / scale).toRounded() }
        for (i in 0 until count) for (w in 0 until WORDS) {
            var bits = 0L
            for (b in 0 until 64) {
                val k = (w * 64 + b) * 2
                if (smooth.at(x[i] + dx[k], y[i] + dy[k]) < smooth.at(x[i] + dx[k + 1], y[i] + dy[k + 1])) bits = bits or (1L shl b)
            }
            out[i * WORDS + w] = bits
        }
        return out
    }

    private fun Float.toRounded() = Math.round(this)

    /** At most [most] of them, taken evenly from all over the screen. */
    fun some(most: Int): Corners {
        if (count <= most) return this
        val pick = IntArray(most) { (it.toLong() * count / most).toInt() }
        return Corners(most, IntArray(most) { x[pick[it]] }, IntArray(most) { y[pick[it]] })
    }

    companion object {
        const val WORDS = 4
        private const val PAIRS = WORDS * 64
        private const val CELL = 12
        private const val REACH = 14
        /** The same pairs of points for every frame, denser towards the middle. */
        private val PATTERN = Random(41).let { r -> FloatArray(PAIRS * 4) { (r.nextFloat() - r.nextFloat()) * REACH } }

        fun of(img: Luma): Corners {
            val cols = img.width / CELL; val rows = img.height / CELL
            val best = IntArray(cols * rows); val at = IntArray(cols * rows)
            val w = img.width
            for (y in EDGE until minOf(img.height - EDGE, rows * CELL)) for (x in EDGE until minOf(w - EDGE, cols * CELL)) {
                val score = strength(img, x, y)
                val c = y / CELL * cols + x / CELL
                if (score > best[c]) { best[c] = score; at[c] = y * w + x }
            }
            val found = best.indices.filter { best[it] > WEAK }
            return Corners(found.size, IntArray(found.size) { at[found[it]] % w }, IntArray(found.size) { at[found[it]] / w })
        }

        /** How much brightness changes in the direction it changes least: high only at corners. */
        private fun strength(img: Luma, x: Int, y: Int): Int {
            val c = img.at(x, y)
            var least = Int.MAX_VALUE
            for (k in 0 until 4) {
                val a = img.at(x + AX[k], y + AY[k]) - c; val b = img.at(x - AX[k], y - AY[k]) - c
                val d = a * a + b * b
                if (d < least) least = d
            }
            return least
        }

        private const val EDGE = 3
        private const val WEAK = 200
        private val AX = intArrayOf(2, 0, 2, 2)
        private val AY = intArrayOf(0, 2, 2, -2)
    }
}

/** A frame blurred over 5 by 5 pixels, so one pixel more or less does not turn a comparison round. */
class Smooth(img: Luma) {
    private val width = img.width
    private val height = img.height
    private val sum = IntArray((width + 1) * (height + 1)).also { s ->
        for (y in 0 until height) {
            var row = 0
            for (x in 0 until width) { row += img.at(x, y); s[(y + 1) * (width + 1) + x + 1] = s[y * (width + 1) + x + 1] + row }
        }
    }

    fun at(x: Int, y: Int): Int {
        val cx = x.coerceIn(R, width - 1 - R); val cy = y.coerceIn(R, height - 1 - R)
        val w = width + 1
        return sum[(cy + R + 1) * w + cx + R + 1] - sum[(cy - R) * w + cx + R + 1] - sum[(cy + R + 1) * w + cx - R] + sum[(cy - R) * w + cx - R]
    }

    private companion object { const val R = 2 }
}

/** One frame and what was worked out about it, so the next comparison does not do it again. */
class Sight(val luma: Luma) {
    internal val corners by lazy(LazyThreadSafetyMode.NONE) { Corners.of(luma) }
    internal val smooth by lazy(LazyThreadSafetyMode.NONE) { Smooth(luma) }
    internal val marks by lazy(LazyThreadSafetyMode.NONE) { corners.describe(smooth, 1f) }
}
