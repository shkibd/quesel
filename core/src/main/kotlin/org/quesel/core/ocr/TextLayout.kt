package org.quesel.core.ocr

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Reading order and paragraph grouping for recognised lines. Pure text geometry: it needs the
 * lines' quads and text only, not a network, so it is testable without a model and shared by the
 * overlay's translation blocks.
 */
object TextLayout {
    /** Lines are ordered top to bottom, then left to right. */
    fun readingOrder(lines: List<TextLine>): List<TextLine> {
        if (lines.size < 2) return lines
        val keyed = ArrayList<PositionedLine>(lines.size)
        for (line in lines) {
            val bounds = line.quad.bounds()
            keyed.add(PositionedLine(line, bounds[1], bounds[0]))
        }
        keyed.sortWith(compareBy<PositionedLine> { it.top }.thenBy { it.left })
        return keyed.map { it.line }
    }

    /**
     * Groups lines into paragraphs/blocks for translation overlays. Lines must be in reading
     * order; the result preserves that order. A line the recognizer already placed in a paragraph
     * ([TextLine.paragraph], Cloud Vision) joins the other lines of that paragraph: its grouping
     * sees the whole page and beats spacing rules tuned for on-device boxes. A line without a
     * paragraph id between two of its lines (the apps' own text) interrupts the paragraph, so a
     * block never covers a line that belongs to someone else. Lines without an id are grouped by
     * geometry among themselves.
     */
    fun groupBlocks(lines: List<TextLine>): List<TextBlock> {
        if (lines.isEmpty()) return emptyList()
        val ordered = if (lines.size < 2) lines else readingOrder(lines)
        val blocks = ArrayList<MutableBlock>()
        var lastIndependent = -1
        for ((index, line) in ordered.withIndex()) {
            val target = if (line.paragraph != TextLine.NO_PARAGRAPH) {
                // A paragraph line only continues its block while no independent line has come
                // between them: joining across one would stretch the block over its box.
                blocks.lastOrNull { it.paragraph == line.paragraph && it.lastOrdinal > lastIndependent }
            } else {
                // The next line's keys do not depend on the candidate block: compute them once.
                val nextAngle = line.quad.angle(); val nextBounds0 = line.quad.bounds()
                blocks.lastOrNull {
                    it.paragraph == TextLine.NO_PARAGRAPH && !it.closedQuote() &&
                        canFollow(it.lastAngle, it.lastBounds, it.lastBulleted, line.quad, nextAngle, nextBounds0)
                }
            } ?: MutableBlock(line.paragraph).also { blocks.add(it) }
            target.append(line, index)
            if (line.paragraph == TextLine.NO_PARAGRAPH) lastIndependent = index
        }
        return blocks.map { TextBlock(inRows(it.lines)) }
    }

    /**
     * [block] cut where its rows change colour: a heading, a link or a caption set under a
     * paragraph close enough to join it by spacing alone. [ink] is each of the block's lines' ink
     * colour, in order; [same] tells whether two inks are one colour. Pieces of one row stay
     * together, so a row is never split. A sentence that runs on from one row to the next is not
     * cut either when [shared] finds a colour both rows have: one is only mostly link.
     */
    fun splitByInk(block: TextBlock, ink: List<Int>, same: (Int, Int) -> Boolean,
                   shared: (Int, Int) -> Boolean = { _, _ -> false }): List<TextBlock> {
        require(ink.size == block.lines.size) { "one ink per line" }
        if (block.lines.size < 2) return listOf(block)
        val out = ArrayList<TextBlock>()
        val all = block.lines.map { it.quad.bounds() }
        val width = all.maxOf { it[2] } - all.minOf { it[0] }
        var start = 0
        for (i in 1 until block.lines.size) {
            val prev = all[i - 1]; val next = all[i]
            val newRow = (next[1] + next[3]) / 2 > prev[3]
            if (newRow && !same(ink[i - 1], ink[i]) &&
                !(runsOn(block.lines[i - 1], prev, block.lines[i], next, width) && shared(i - 1, i))) { out += TextBlock(block.lines.subList(start, i)); start = i }
        }
        out += TextBlock(block.lines.subList(start, block.lines.size))
        return out
    }

    /** Whether a sentence may go on from [prev] to [next]: a caption over a heading does not. */
    private fun runsOn(prev: TextLine, pb: FloatArray, next: TextLine, nb: FloatArray, width: Float) =
        !Paragraphs.hadRoom(prev, pb, next, nb, width) &&
            (next.text.firstOrNull { it.isLetterOrDigit() }?.isLowerCase() == true || prev.text.length >= SENTENCE)

    private class MutableBlock(val paragraph: Int) {
        val lines = ArrayList<TextLine>()
        /** Reading-order index of the last appended line; see [groupBlocks]. */
        var lastOrdinal = -1; private set
        /** See [closedQuote]; recomputed only when a line is appended, not for every candidate. */
        private var closed = false
        /** The last line's angle and bounds in its own frame, reused by [canFollow]. */
        var lastAngle = 0f; private set
        var lastBounds = FloatArray(0); private set
        /** The last line starts with a bullet or a number: its wrap is indented to the item's text. */
        var lastBulleted = false; private set

        fun append(line: TextLine, ordinal: Int) {
            lines.add(line); lastOrdinal = ordinal; closed = computeClosedQuote()
            lastBulleted = BULLET.containsMatchIn(line.text)
            val quad = line.quad; lastAngle = quad.angle()
            lastBounds = quad.boundsIn(if (abs(lastAngle) < TextBlock.UPRIGHT) 0f else lastAngle)
        }

        fun closedQuote(): Boolean = closed

        /** A quotation that opened on the first line and closed on the last: the next line is its reply. */
        private fun computeClosedQuote(): Boolean {
            val first = lines[0].text.trimStart()
            val last = lines[lines.size - 1].text.trimEnd().trimEnd('.', ',', '!', '?', ':', ';', '…')
            return first.isNotEmpty() && first[0] in OPEN_QUOTES && last.length > 1 && last[last.length - 1] in CLOSE_QUOTES
        }
    }

    /**
     * Whether [nextQuad] continues the paragraph that the last line of a block ends. Compared in
     * that line's frame ([lastAngle]/[lastBounds]); [nextBounds0] is the next line's upright bounds.
     * [bulleted]: the last line starts a list item, whose wrap may start further right.
     */
    private fun canFollow(
        lastAngle: Float, lastBounds: FloatArray, bulleted: Boolean, nextQuad: Quad, nextAngle: Float, nextBounds0: FloatArray,
    ): Boolean {
        if (abs(lastAngle - nextAngle) > MAX_ANGLE_DIFFERENCE) return false
        val theta = if (abs(lastAngle) < TextBlock.UPRIGHT) 0f else lastAngle
        val last = lastBounds
        val next = if (theta == 0f) nextBounds0 else nextQuad.boundsIn(theta)
        val lastHeight = last[3] - last[1]
        val nextHeight = next[3] - next[1]
        if (lastHeight <= 0.0f || nextHeight <= 0.0f) return false
        val maxHeight = max(lastHeight, nextHeight)
        val minHeight = min(lastHeight, nextHeight)
        if (maxHeight / minHeight > MAX_HEIGHT_RATIO) return false
        // Another piece of the same slanted row (LineMerge joins upright pieces only, and keeps
        // columns apart): within a word gap.
        if (theta != 0f && abs((next[1] + next[3]) / 2 - (last[1] + last[3]) / 2) < 0.5f * minHeight) {
            val hGap = max(next[0] - last[2], last[0] - next[2])
            return hGap < maxHeight * MAX_WORD_GAP
        }
        val gap = next[1] - last[3]
        if (gap > maxHeight * MAX_LINE_GAP) return false
        val overlap = min(last[2], next[2]) - max(last[0], next[0])
        if (overlap > 0.0f) {
            if ((next[1] + next[3]) / 2 <= last[3]) return true // another piece of the same row
            // Lines of one paragraph share an edge or a centre, or the next starts further left
            // (after an indented first line). A line that starts further right without either is
            // another field: a table's next value set beside an icon, not a wrap of this one.
            val tolerance = max(8.0f, 0.5f * minHeight)
            return next[0] <= last[0] + tolerance || abs(next[2] - last[2]) <= tolerance ||
                abs((next[0] + next[2]) - (last[0] + last[2])) / 2 <= tolerance || bulleted
        }
        val lastWidth = last[2] - last[0]
        val nextWidth = next[2] - next[0]
        val leftDifference = abs(next[0] - last[0])
        return leftDifference <= max(8.0f, max(lastWidth, nextWidth) * LEFT_EDGE_TOLERANCE)
    }

    /**
     * [lines] of one block in reading order within the block's own frame: rows top to bottom,
     * pieces of one row left to right. A slanted row split into pieces (not merged, since only
     * upright pieces are) otherwise reads in the order of their raised or lowered tops.
     */
    private fun inRows(lines: List<TextLine>): List<TextLine> {
        if (lines.size < 2) return lines
        val theta = TextBlock.frameAngle(lines)
        val framed = lines.map { it to it.quad.boundsIn(theta) }.sortedBy { (it.second[1] + it.second[3]) / 2 }
        val rows = ArrayList<MutableList<Pair<TextLine, FloatArray>>>()
        for (f in framed) {
            val b = f.second; val c = (b[1] + b[3]) / 2; val h = b[3] - b[1]
            val row = rows.lastOrNull()?.takeIf { r ->
                val rb = r[0].second; abs((rb[1] + rb[3]) / 2 - c) < 0.5f * min(h, rb[3] - rb[1])
            }
            if (row != null) row.add(f) else rows.add(mutableListOf(f))
        }
        return rows.flatMap { r -> r.sortedBy { it.second[0] }.map { it.first } }
    }

    private data class PositionedLine(val line: TextLine, val top: Float, val left: Float)

    /** A row of so many letters is part of a sentence rather than a label. */
    private const val SENTENCE = 20
    private const val MAX_HEIGHT_RATIO = 1.45f
    private const val MAX_LINE_GAP = 0.75f
    private const val LEFT_EDGE_TOLERANCE = 0.15f
    private val BULLET = Regex("""^\s*([•·▪◦‣*–—-]|\d{1,2}[.)])\s""")
    /** Largest space between pieces of one row, in text heights. */
    private const val MAX_WORD_GAP = 1.2f
    /** About 8 degrees. */
    private const val MAX_ANGLE_DIFFERENCE = 0.14f
    private const val OPEN_QUOTES = "\"„“«‘'‚"
    private const val CLOSE_QUOTES = "\"”“»’'"
}
