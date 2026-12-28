package org.quesel.core.ocr

import kotlin.math.abs
import kotlin.math.max

/**
 * Where a box of a screenshot is inked: every pixel that is not its background. Only for boxes on
 * a plain background, which is what text in apps and pages stands on; see [plain].
 */
internal class Ink private constructor(private val at: BooleanArray, val left: Int, val top: Int, val width: Int, val height: Int, val plain: Boolean) {
    /** A run of rows with ink, and its first and last inked column; [bottom] and [right] are exclusive. */
    class Band(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        fun with(o: Band) = Band(minOf(left, o.left), minOf(top, o.top), maxOf(right, o.right), maxOf(bottom, o.bottom))
    }

    /** Whether column [x] of the picture has ink between [from] and [to]. */
    fun column(x: Int, from: Int = top, to: Int = top + height): Boolean {
        val i = x - left
        if (i !in 0 until width) return false
        for (y in max(from - top, 0) until minOf(to - top, height)) if (at[y * width + i]) return true
        return false
    }

    /**
     * The pixel rows that can hold the letters of a line whose box this is. Inked from side to
     * side is an underline or the bar the box lies under; a little at the edge is what the box
     * cuts off its neighbours.
     */
    fun letters(): List<IntRange> {
        val out = ArrayList<IntRange>()
        var from = -1
        for (y in 0..height) {
            val n = if (y < height) (0 until width).count { at[y * width + it] } else 0
            val written = n > 0 && n < width * SIDE_TO_SIDE
            if (written && from < 0) from = y
            if (!written && from >= 0) {
                if (from > 0 && y < height || y - from >= height * CUT_OFF) out += top + from until top + y
                from = -1
            }
        }
        return out
    }

    /**
     * The rows of text in the box. A dot, an accent or an underline that stands apart belongs to
     * the row it is nearest to; a line drawn between things is none.
     */
    fun bands(): List<Band> {
        val rows = ArrayList<Band>()
        var from = -1
        for (y in 0..height) {
            val inked = y < height && (0 until width).any { at[y * width + it] }
            if (inked && from < 0) from = y
            if (!inked && from >= 0) { rows += band(from, y); from = -1 }
        }
        val usual = rows.map { it.height }.sorted().let { if (it.isEmpty()) return rows else it[it.size / 2].coerceAtLeast(it.last() / 2) }
        var i = 0
        while (i < rows.size) {
            val b = rows[i]
            if (rows.size > 1 && b.height < usual * PART) {
                val up = if (i > 0) b.top - rows[i - 1].bottom else Int.MAX_VALUE
                val down = if (i < rows.lastIndex) rows[i + 1].top - b.bottom else Int.MAX_VALUE
                val to = if (up <= down) i - 1 else i + 1
                if (minOf(up, down) < usual * PART) {
                    rows[to] = rows[to].with(b); rows.removeAt(i); i = max(0, minOf(i, to)); continue
                }
                if ((b.top until b.bottom).all { ruled(it, b, usual) }) { rows.removeAt(i); continue }
            }
            i++
        }
        return rows
    }

    private fun band(from: Int, to: Int): Band {
        var l = width; var r = 0
        for (y in from until to) {
            for (x in 0 until l) if (at[y * width + x]) { l = x; break }
            for (x in width - 1 downTo r) if (at[y * width + x]) { r = x + 1; break }
        }
        return Band(left + l, top + from, left + r, top + to)
    }

    /** Whether row [y] of [b] belongs to an underline or a divider: no letter of a row [high] is that wide. */
    private fun ruled(y: Int, b: Band, high: Int): Boolean {
        var run = 0
        for (x in b.left until b.right) {
            if (at[(y - top) * width + x - left]) { if (++run > high * RULE) return true } else run = 0
        }
        return false
    }

    /** Runs of columns inside [b] without ink but that of an underline, as start and length. */
    fun gaps(b: Band): List<IntArray> {
        val out = ArrayList<IntArray>()
        val inked = BooleanArray(b.width)
        for (y in b.top until b.bottom) if (!ruled(y, b, b.height)) {
            for (x in 0 until b.width) if (at[(y - top) * width + b.left - left + x]) inked[x] = true
        }
        var from = -1
        for (x in b.left until b.right) {
            if (!inked[x - b.left]) { if (from < 0) from = x }
            else if (from >= 0) { out += intArrayOf(from, x - from); from = -1 }
        }
        return out
    }

    companion object {
        /** A piece this much lower than the rows is a part of one. */
        private const val PART = 0.35f
        private const val SIDE_TO_SIDE = 0.95f
        /** In the box's height. */
        private const val CUT_OFF = 0.35f
        /** In row heights. */
        private const val RULE = 1.5f
        /** A channel this far from the background's is ink; the edges of letters mostly are not. */
        private const val CONTRAST = 40
        /** Letters cover less of a box than what they stand on. */
        private const val PLAIN = 0.55f

        /** The ink of the box, or null where the picture has less than a few pixels of it. */
        fun of(img: ArgbImage, l: Float, t: Float, r: Float, b: Float): Ink? {
            val left = l.toInt().coerceIn(0, img.width); val top = t.toInt().coerceIn(0, img.height)
            val right = kotlin.math.ceil(r).toInt().coerceIn(0, img.width); val bottom = kotlin.math.ceil(b).toInt().coerceIn(0, img.height)
            val w = right - left; val h = bottom - top
            if (w < 2 || h < 4) return null
            val ground = ground(img, left, top, w, h)
            val gr = ground shr 16 and 0xff; val gg = ground shr 8 and 0xff; val gb = ground and 0xff
            val at = BooleanArray(w * h); var inked = 0
            for (y in 0 until h) for (x in 0 until w) {
                val p = img.pixels[(top + y) * img.width + left + x]
                if (abs((p shr 16 and 0xff) - gr) > CONTRAST || abs((p shr 8 and 0xff) - gg) > CONTRAST || abs((p and 0xff) - gb) > CONTRAST) { at[y * w + x] = true; inked++ }
            }
            return Ink(at, left, top, w, h, inked <= w * h * (1 - PLAIN))
        }

        /** The commonest colour of the box, of a grid of samples. */
        private fun ground(img: ArgbImage, left: Int, top: Int, w: Int, h: Int): Int {
            val step = max(1, kotlin.math.sqrt(w * h / 3000f).toInt())
            val counts = HashMap<Int, Int>()
            for (y in 0 until h step step) for (x in 0 until w step step) counts.merge(img.pixels[(top + y) * img.width + left + x], 1, Int::plus)
            return counts.maxBy { it.value }.key
        }
    }
}
