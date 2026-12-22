package org.quesel.core.vision

/**
 * The largest connected part of one mask on the outline network's grid, as a bit set, with its
 * bounds ([right] and [bottom] exclusive). Comparing two masks is a few hundred word operations,
 * so every answer can be compared with every other.
 */
class ObjectMask private constructor(
    val width: Int, val height: Int, private val bits: LongArray, val area: Int,
    val left: Int, val top: Int, val right: Int, val bottom: Int,
) {
    operator fun get(x: Int, y: Int): Boolean {
        if (x < 0 || y < 0 || x >= width || y >= height) return false
        val i = y * width + x
        return bits[i shr 6] ushr (i and 63) and 1L != 0L
    }

    /** Cells the two masks share. */
    fun shared(o: ObjectMask): Int {
        var n = 0
        for (i in bits.indices) n += java.lang.Long.bitCount(bits[i] and o.bits[i])
        return n
    }

    fun iou(o: ObjectMask): Float {
        val both = shared(o)
        return both.toFloat() / (area + o.area - both)
    }

    /** Sides of the grid the mask touches. */
    val edges: Int get() = listOf(left == 0, top == 0, right == width, bottom == height).count { it }

    /** Runs [cell] for every cell outside the mask that is [from] to [to] cells away from it (the larger of dx and dy). */
    fun forEachAround(from: Int, to: Int, cell: (x: Int, y: Int) -> Unit) {
        val l = maxOf(0, left - to); val t = maxOf(0, top - to)
        val r = minOf(width, right + to); val b = minOf(height, bottom + to)
        // Summed over rectangles: one look per cell however wide the band is.
        val w = r - l
        val sum = IntArray((w + 1) * (b - t + 1))
        for (y in t until b) {
            var row = 0
            for (x in l until r) {
                if (this[x, y]) row++
                sum[(y - t + 1) * (w + 1) + x - l + 1] = sum[(y - t) * (w + 1) + x - l + 1] + row
            }
        }
        fun near(x: Int, y: Int, d: Int): Boolean {
            val x0 = maxOf(l, x - d) - l; val x1 = minOf(r, x + d + 1) - l; val y0 = maxOf(t, y - d) - t; val y1 = minOf(b, y + d + 1) - t
            return sum[y1 * (w + 1) + x1] - sum[y0 * (w + 1) + x1] - sum[y1 * (w + 1) + x0] + sum[y0 * (w + 1) + x0] > 0
        }
        for (y in t until b) for (x in l until r) if (near(x, y, to) && !near(x, y, from - 1)) cell(x, y)
    }

    /** Runs [cell] for every cell of the mask that has a neighbour outside it. */
    inline fun forEachEdge(cell: (x: Int, y: Int) -> Unit) {
        for (y in top until bottom) for (x in left until right) {
            if (this[x, y] && !(this[x - 1, y] && this[x + 1, y] && this[x, y - 1] && this[x, y + 1])) cell(x, y)
        }
    }

    inline fun forEach(cell: (x: Int, y: Int) -> Unit) {
        for (y in top until bottom) for (x in left until right) if (this[x, y]) cell(x, y)
    }

    companion object {
        /** Null when no logit from [offset] on is positive. */
        fun of(logits: FloatArray, width: Int, height: Int, offset: Int = 0): ObjectMask? {
            val cells = width * height
            val seen = BooleanArray(cells)
            val queue = IntArray(cells)
            var from = 0
            var bestFrom = 0
            var bestTo = 0
            // The parts are queued one after another, so the largest one is a range of the queue.
            for (start in 0 until cells) {
                if (seen[start] || logits[offset + start] <= 0f) continue
                var head = from
                var tail = from
                seen[start] = true
                queue[tail++] = start
                while (head < tail) {
                    val i = queue[head++]
                    val x = i % width
                    if (x > 0) tail = visit(i - 1, logits, offset, seen, queue, tail)
                    if (x < width - 1) tail = visit(i + 1, logits, offset, seen, queue, tail)
                    if (i >= width) tail = visit(i - width, logits, offset, seen, queue, tail)
                    if (i < cells - width) tail = visit(i + width, logits, offset, seen, queue, tail)
                }
                if (tail - from > bestTo - bestFrom) { bestFrom = from; bestTo = tail }
                from = tail
            }
            return if (bestTo == bestFrom) null else ofCells(queue, bestFrom, bestTo, width, height)
        }

        /** The mask of the cells listed in [queue] between [from] and [to]. */
        internal fun ofCells(queue: IntArray, from: Int, to: Int, width: Int, height: Int): ObjectMask {
            val bits = LongArray((width * height + 63) / 64)
            var l = width; var t = height; var r = 0; var b = 0
            for (k in from until to) {
                val i = queue[k]
                bits[i shr 6] = bits[i shr 6] or (1L shl (i and 63))
                val x = i % width; val y = i / width
                if (x < l) l = x; if (x >= r) r = x + 1; if (y < t) t = y; if (y >= b) b = y + 1
            }
            return ObjectMask(width, height, bits, to - from, l, t, r, b)
        }

        @Suppress("LongParameterList")
        private fun visit(i: Int, logits: FloatArray, offset: Int, seen: BooleanArray, queue: IntArray, tail: Int): Int {
            if (seen[i] || logits[offset + i] <= 0f) return tail
            seen[i] = true
            queue[tail] = i
            return tail + 1
        }
    }
}
