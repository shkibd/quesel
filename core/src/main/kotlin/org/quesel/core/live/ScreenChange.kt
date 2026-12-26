package org.quesel.core.live

import org.quesel.core.geom.Box

/**
 * What of a screen is new since the last frame, in cells of [CELL] by [CELL] pixels of [Luma].
 * A cell is known when one of the [motions] brings the same content there.
 */
class ScreenChange private constructor(
    private val width: Int, private val height: Int, val motions: List<Motion>,
    /** For every cell the motions that explain it, one bit each. */
    private val fits: IntArray,
    /** Cells with anything on them; a plain area holds no text. */
    private val inked: BooleanArray,
    /** The same for the last frame. */
    private val before: BooleanArray,
) {
    val cols = width / CELL
    val rows = height / CELL

    fun isNew(col: Int, row: Int) = (row * cols + col).let { inked[it] && fits[it] == 0 }

    /** The share of cells that hold something new. */
    val share: Float get() = inked.indices.count { inked[it] && fits[it] == 0 } / inked.size.toFloat()

    /** The share of what there is to see that is new: a list with few words on it is another one long before [share] says so. */
    val turned: Float get() = inked.indices.count { inked[it] && fits[it] == 0 } / inked.count { it }.coerceAtLeast(1).toFloat()

    /** A good part of what there is to see came from elsewhere: a scroll or a zoom, not a change in place. */
    val moved get() = steps.isNotEmpty()

    /** The movements that explain a good part of the screen. */
    private val steps: List<Motion> by lazy(LazyThreadSafetyMode.NONE) {
        val all = inked.count { it }
        motions.filterIndexed { k, m -> !m.still && inked.indices.count { inked[it] && fits[it] and (1 shl k) != 0 } > all * MOVED }
    }

    /**
     * The share of what can be seen beside [veils] that is new, without what came in from the edge
     * when the content went on by [step], or by what the two pictures tell: much of it means that
     * the page itself is another one, and nothing under the veils is what it was.
     */
    fun shareBeside(veils: List<Veil>, step: Motion): Float {
        val veiled = BooleanArray(inked.size)
        for (v in veils) cells(v.box) { veiled[it] = true }
        var all = 0; var new = 0
        for (i in inked.indices) if (inked[i] && !veiled[i] && wasSeen(i, step) && steps.all { wasSeen(i, it) }) { all++; if (fits[i] == 0) new++ }
        return if (all < FEW) 0f else new / all.toFloat()
    }

    /**
     * Where the content of a box went, which share of it is still the same, and the part of its new
     * place that shows it. [sideways]: its lines go on beyond the left or right edge of the screen.
     * [intact]: all that can be compared is the same, whatever left the screen or came in over its
     * edge; [visible] is the part with what came in.
     */
    class Track(val motion: Motion, val share: Float, val shown: Box, val sideways: Boolean, val intact: Boolean, val visible: Box) {
        val same get() = share > SAME
    }

    /** What became of [box] (a place in the last frame); null when nothing of it is on the screen any more. */
    fun follow(box: Box): Track? {
        var best: Track? = null
        var had = 0
        cells(box) { i -> if (before[i]) had++ }
        for ((k, m) in motions.withIndex()) {
            val to = m.of(box)
            var all = 0; var same = 0
            var l = cols; var t = rows; var r = 0; var b = 0
            var came = 0; var top = rows; var end = 0
            cells(to) { i ->
                if (inked[i]) all++
                if (inked[i] && fits[i] == 0 && !wasSeen(i, m)) { came++; top = minOf(top, i / cols); end = maxOf(end, i / cols + 1) }
                if (inked[i] && fits[i] and (1 shl k) != 0) {
                    same++; val x = i % cols; val y = i / cols
                    l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x + 1); b = maxOf(b, y + 1)
                }
            }
            // A cell or two that look alike by chance, where a whole word was, do not make it the same.
            if (same == 0 || same < had * LEAST) continue
            // What went over the edge counts as lost.
            val seen = Areas.cut(to, Box(0f, 0f, width.toFloat(), height.toFloat()))
            val inside = seen.area
            val share = same / all.toFloat() * if (inside >= to.area - to.width * SLACK) 1f else inside / to.area
            if (share <= (best?.share ?: 0f)) continue
            best = Track(m, share, Areas.cut(to, Box(l * CELL.toFloat(), t * CELL.toFloat(), r * CELL.toFloat(), b * CELL.toFloat())),
                sideways = seen.width < to.width - CELL, intact = same > (all - came) * SAME,
                visible = Areas.cut(seen, Box(0f, minOf(t, top) * CELL.toFloat(), width.toFloat(), maxOf(b, end) * CELL.toFloat())))
        }
        return best
    }

    /** Whether what [m] brings to cell [i] was on the last frame at all. */
    private fun wasSeen(i: Int, m: Motion): Boolean {
        val x = (i % cols * CELL + CELL / 2 - m.dx) / m.scale; val y = (i / cols * CELL + CELL / 2 - m.dy) / m.scale
        return x > CELL && y > CELL && x < width - CELL && y < height - CELL
    }

    /** Whether nothing is at [box] now, or something that was elsewhere on the screen. */
    fun left(box: Box): Boolean {
        val still = motions.indexOfFirst { it.still }
        var all = 0; var others = 0
        cells(box) { i -> if (inked[i]) { all++; if (fits[i] != 0 && (still < 0 || fits[i] and (1 shl still) == 0)) others++ } }
        return others * 2 >= all
    }

    /** The areas that hold something new, with the whole of each line they are in. A cell or two (a blinking cursor) is no news. */
    val news: List<Box> by lazy(LazyThreadSafetyMode.NONE) { areas(BooleanArray(inked.size) { inked[it] && fits[it] == 0 }) }

    /** The same for the [open] cells of this frame. */
    fun areas(open: BooleanArray): List<Box> = Areas.joined(clusters(open).filter { it.size >= FEW }.map(::whole))

    /** Cells of the last frame, [open] there, where their content is in this one; with [news] also those that hold something new. */
    fun carried(open: BooleanArray?, news: Boolean): BooleanArray = BooleanArray(inked.size) { i ->
        if (!inked[i]) return@BooleanArray false
        if (fits[i] == 0) return@BooleanArray news
        if (open == null || open.size != inked.size) return@BooleanArray false
        val x = i % cols * CELL + CELL / 2f; val y = i / cols * CELL + CELL / 2f
        motions.indices.any { k ->
            if (fits[i] and (1 shl k) == 0) return@any false
            val m = motions[k]
            val col = ((x - m.dx) / m.scale / CELL).toInt(); val row = ((y - m.dy) / m.scale / CELL).toInt()
            col in 0 until cols && row in 0 until rows && open[row * cols + col]
        }
    }

    /** The cells inside [boxes]. */
    fun within(boxes: List<Box>): BooleanArray = BooleanArray(inked.size).also { out -> for (b in boxes) cells(b) { i -> out[i] = true } }

    /**
     * Opens in [open] what is to be seen in [cells] outside of [known], when it is as high as a line
     * of text: the edges of letters and what is left of a line under a bar are not worth reading.
     */
    fun reopen(open: BooleanArray, cells: BooleanArray, known: List<Box>) {
        val left = BooleanArray(inked.size) { cells[it] && inked[it] }
        for (b in known) cells(b.wider()) { i -> left[i] = false }
        for (i in left.indices) if (left[i] && (left.getOrElse(i - cols) { false } || left.getOrElse(i + cols) { false })) open[i] = true
    }

    /** A letter's edge reaches into the next cell. */
    private fun Box.wider() = Box(left - CELL, top - CELL / 2, right + CELL, bottom + CELL / 2)

    /** Takes the cells in [areas] out of [open]. */
    fun take(open: BooleanArray, areas: List<Box>): BooleanArray {
        val out = BooleanArray(open.size)
        for (b in areas) cells(b) { i -> if (open[i]) { open[i] = false; out[i] = true } }
        return out
    }

    /**
     * What there is to see in [areas] outside of [known], close things joined. With [plain] lone
     * marks as high as they are wide (icons beside text that is known) are left out.
     */
    fun inkIn(areas: List<Box>, known: List<Box>, plain: Boolean): List<Box> {
        val open = BooleanArray(inked.size)
        for (b in areas) cells(b) { i -> open[i] = inked[i] }
        for (b in known) cells(b.wider()) { i -> open[i] = false }
        return Areas.joined(clusters(open).filter { it.size >= FEW && !(plain && it.mark) }.map { it.box })
    }

    /**
     * [area] in parts about [tall] high, from the top, so that the first can be shown before the last
     * is read. It is only cut where nothing is written over more than the space between two lines;
     * a picture or a long paragraph stays whole.
     */
    fun bands(area: Box, tall: Float): List<Box> {
        val left = (area.left / CELL).toInt().coerceIn(0, cols); val right = kotlin.math.ceil(area.right / CELL).toInt().coerceIn(left, cols)
        fun empty(y: Int) = (left until right).none { inked[y * cols + it] }
        val out = ArrayList<Box>()
        var top = area.top
        while (area.bottom - top > tall * 1.5f) {
            val from = ((top + tall / 2) / CELL).toInt().coerceIn(0, rows); val to = ((minOf(top + tall * 1.5f, area.bottom - tall / 2)) / CELL).toInt().coerceIn(from, rows)
            // The widest gap; of those as wide the first.
            var best = -1; var size = 0; var y = from
            while (y < to) {
                val start = y
                while (y < to && empty(y)) y++
                if (y - start > size) { size = y - start; best = start }
                y++
            }
            if (size < BREAK) break
            val cut = (best + size / 2f) * CELL
            out += Box(area.left, top, area.right, cut); top = cut
        }
        return out + Box(area.left, top, area.right, area.bottom)
    }

    /** Cells that belong together: [l], [t] to [r], [b] (not included), [size] of them. */
    private class Cluster(val l: Int, val t: Int, val r: Int, val b: Int, val size: Int) {
        val box get() = Box(l * CELL.toFloat(), t * CELL.toFloat(), r * CELL.toFloat(), b * CELL.toFloat())
        val mark get() = b - t <= MARK && r - l <= (b - t) * 1.5f + 1
    }

    private fun clusters(open: BooleanArray): List<Cluster> {
        val seen = BooleanArray(open.size)
        val out = ArrayList<Cluster>()
        val stack = ArrayDeque<Int>()
        for (start in open.indices) {
            if (!open[start] || seen[start]) continue
            seen[start] = true; stack += start
            var n = 0; var l = cols; var t = rows; var r = 0; var b = 0
            while (stack.isNotEmpty()) {
                val i = stack.removeLast(); val x = i % cols; val y = i / cols
                n++; l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x + 1); b = maxOf(b, y + 1)
                for (ny in maxOf(0, y - GAP)..minOf(rows - 1, y + GAP)) for (nx in maxOf(0, x - GAP)..minOf(cols - 1, x + GAP)) {
                    val j = ny * cols + nx
                    if (open[j] && !seen[j]) { seen[j] = true; stack += j }
                }
            }
            out += Cluster(l, t, r, b, n)
        }
        return out
    }

    /** [c] as far to the left and right as its lines go on: half a word cannot be read. */
    private fun whole(c: Cluster): Box {
        var l = c.l; var r = c.r
        fun ink(x: Int) = (c.t until c.b).any { inked[it * cols + x] }
        while (true) { val x = (maxOf(0, l - GAP) until l).firstOrNull(::ink) ?: break; l = x }
        while (true) { val x = (r until minOf(cols, r + GAP)).lastOrNull(::ink) ?: break; r = x + 1 }
        return Cluster(l, c.t, r, c.b, c.size).box
    }

    private inline fun cells(b: Box, each: (Int) -> Unit) {
        // Only cells mostly inside: a neighbour's letters say nothing about this box.
        val l = Math.round(b.left / CELL).coerceIn(0, cols); val r = Math.round(b.right / CELL).coerceIn(0, cols)
        val t = Math.round(b.top / CELL).coerceIn(0, rows); val d = Math.round(b.bottom / CELL).coerceIn(0, rows)
        for (y in t until maxOf(d, minOf(t + 1, rows))) for (x in l until maxOf(r, minOf(l + 1, cols))) each(y * cols + x)
    }

    companion object {
        const val CELL = 8
        /** The share of a box's cells that have to be the same as before. */
        private const val SAME = 0.8f
        private const val SLACK = 2f
        /** The least part of a text's cells that has to be found again. */
        private const val LEAST = 0.15f
        private const val GAP = 2
        private const val FEW = 3
        /** So many empty rows are more than the space between two lines. */
        private const val BREAK = 2
        /** Icons are at most so many cells high. */
        private const val MARK = 5
        private const val MOVED = 0.25f
        private const val LITTLE = 0.004f
        /** Brightness that varies less than this within a cell is a plain area. */
        private const val PLAIN = 12f
        /** The part of a cell's detail that may differ: finer than a pixel, letters look different after every scroll. */
        private const val DIFFERENT = 0.5f

        fun between(from: Sight, to: Sight): ScreenChange {
            // Most frames show what the last one did: no need to look for movement then.
            val still = between(from.luma, to.luma, listOf(Motion.STILL))
            return if (still.share <= LITTLE) still else between(from.luma, to.luma, Motions.between(from, to))
        }

        /** Everything is new: the first frame. */
        fun first(to: Sight) = between(to.luma, to.luma, emptyList())

        private fun between(a: Luma, b: Luma, motions: List<Motion>): ScreenChange {
            val cols = b.width / CELL; val rows = b.height / CELL
            val fits = IntArray(cols * rows); val inked = BooleanArray(cols * rows); val before = BooleanArray(cols * rows)
            val alike = a.width == b.width && a.height == b.height
            for (row in 0 until rows) for (col in 0 until cols) {
                val x0 = col * CELL; val y0 = row * CELL
                val variance = variance(b, x0, y0)
                val i = row * cols + col
                inked[i] = variance > PLAIN
                if (!alike) continue
                before[i] = if (a === b) inked[i] else variance(a, x0, y0) > PLAIN
                for ((k, m) in motions.withIndex()) if (same(a, b, m, x0, y0, variance)) fits[i] = fits[i] or (1 shl k)
            }
            return ScreenChange(b.width, b.height, motions, fits, inked, before)
        }

        private fun variance(l: Luma, x0: Int, y0: Int): Float {
            var sum = 0; var squares = 0L
            for (y in y0 until y0 + CELL) for (x in x0 until x0 + CELL) { val v = l.at(x, y); sum += v; squares += v * v }
            val n = CELL * CELL
            return squares / n.toFloat() - (sum / n.toFloat()).let { it * it }
        }

        private fun same(a: Luma, b: Luma, m: Motion, x0: Int, y0: Int, variance: Float): Boolean {
            val allowed = (variance * DIFFERENT + PLAIN) * CELL * CELL
            var off = 0f
            for (y in y0 until y0 + CELL) for (x in x0 until x0 + CELL) {
                val v = if (m.still) a.at(x, y).toFloat() else a.at((x - m.dx) / m.scale, (y - m.dy) / m.scale)
                if (v < 0f) return false
                val d = v - b.at(x, y)
                off += d * d
                if (off > allowed) return false
            }
            return true
        }
    }
}
