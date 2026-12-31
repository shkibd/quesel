package org.quesel.core.ocr

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Puts together what an app reports in pieces: every link, bold word and footnote of a web page is
 * a text of its own, so one row of a paragraph arrives as five or ten. Translated one by one they
 * make no sense. The characters are exact and so are their places: a gap is a space or it is none.
 * (OCR lines are joined by [LineMerge], whose boxes and characters are guesses.)
 */
object TextRows {
    /** Up to so many text heights two pieces are neighbours in a sentence; tabs and columns are further apart. */
    private const val MAX_GAP = 0.5f
    /** Letters stand closer together than this, words do not. */
    private const val SPACE = 0.1f
    private const val OVERLAP = 0.25f
    private val WORD = Regex("""\S*[\p{L}\p{N}]\S*""")
    private const val MAX_HEIGHT_RATIO = 1.35f
    private const val MAX_CENTRE_SHIFT = 0.3f
    /** A footnote's mark: "[123]", "*", "a)", this much of the row's height at least. */
    private const val MARK_HEIGHT = 0.4f
    private val MARK = Regex("""[(\[]?([\p{N}*†‡]{1,3}|\p{L})[)\]]?""")
    /** Anything lower does not count for the row's height. */
    private const val MARK_LIMIT = 0.75f

    private class Row(val first: Int, piece: TextLine, var b: FloatArray) {
        val pieces = arrayListOf(piece)
        /** Of the row itself, not of a mark raised above it. */
        var top = b[1]; var bottom = b[3]
    }

    /** [lines] with the pieces of each row joined; everything else, and the order, stays. */
    fun join(lines: List<TextLine>): List<TextLine> {
        if (lines.size < 2) return lines
        val bounds = lines.map { it.quad.bounds() }
        val rows = ArrayList<Row>()
        for (i in lines.indices.sortedBy { bounds[it][0] }) {
            val line = lines[i]; val b = bounds[i]
            val row = if (line.paragraph != TextLine.NO_PARAGRAPH || line.quad.angle() != 0f) null
                else rows.filter { follows(it, line, b) }.minByOrNull { abs(b[0] - it.b[2]) }
            if (row == null) { rows += Row(i, line, b); continue }
            row.pieces += line
            if (b[3] - b[1] > (row.bottom - row.top) * MARK_LIMIT) { row.top = min(row.top, b[1]); row.bottom = max(row.bottom, b[3]) }
            row.b = floatArrayOf(row.b[0], min(row.b[1], b[1]), max(row.b[2], b[2]), max(row.b[3], b[3]))
        }
        return rows.sortedBy { it.first }.map(::line)
    }

    /** The words of [line], each at its own place, as far as the places of its letters are known. */
    fun words(line: TextLine): List<TextLine> {
        val text = line.text; val at = line.charPos
        if (at.size < text.length || text.isBlank()) return listOf(line)
        val q = line.quad; val out = ArrayList<TextLine>()
        // Half a letter to both sides of the first and last letter's middle.
        val half = 0.5f / text.length
        fun x(f: Float, a: Int, b: Int) = q.xs[a] + (q.xs[b] - q.xs[a]) * f
        fun y(f: Float, a: Int, b: Int) = q.ys[a] + (q.ys[b] - q.ys[a]) * f
        for (m in WORD.findAll(text)) {
            val a = at[m.range.first]; val z = at[m.range.last] // the other way round in Hebrew or Arabic
            val l = (min(a, z) - half).coerceIn(0f, 1f); val r = (max(a, z) + half).coerceIn(0f, 1f)
            if (r <= l) continue
            out += TextLine(m.value, Quad(floatArrayOf(x(l, 0, 1), x(r, 0, 1), x(r, 3, 2), x(l, 3, 2)),
                floatArrayOf(y(l, 0, 1), y(r, 0, 1), y(r, 3, 2), y(l, 3, 2))), line.confidence, FloatArray(0))
        }
        return out.ifEmpty { listOf(line) }
    }

    private fun follows(row: Row, line: TextLine, b: FloatArray): Boolean {
        val last = row.pieces.last()
        if (last.paragraph != TextLine.NO_PARAGRAPH || last.quad.angle() != 0f) return false
        val high = row.bottom - row.top; val h = b[3] - b[1]
        if (high <= 0f || h <= 0f) return false
        val gap = b[0] - row.b[2]
        if (gap < -OVERLAP * high || gap > MAX_GAP * max(high, h)) return false
        val mark = MARK.matches(line.text.trim()) && h >= MARK_HEIGHT * high && h < high &&
            b[1] > row.top - high / 2 && b[3] < row.bottom + high / 2
        return mark || max(high, h) / min(high, h) <= MAX_HEIGHT_RATIO &&
            abs((b[1] + b[3]) / 2 - (row.top + row.bottom) / 2) <= MAX_CENTRE_SHIFT * min(high, h)
    }

    private fun line(row: Row): TextLine {
        row.pieces.singleOrNull()?.let { return it }
        val b = row.b; val w = b[2] - b[0]
        val text = StringBuilder(); val pos = ArrayList<Float>()
        var right = 0f
        for (p in row.pieces) {
            val q = p.quad.bounds()
            if (text.isNotEmpty() && q[0] - right > SPACE * (row.bottom - row.top) && !text.last().isWhitespace() && !p.text.first().isWhitespace()) {
                text.append(' '); pos += ((right + q[0]) / 2 - b[0]) / w
            }
            text.append(p.text)
            for (i in p.text.indices) pos += (q[0] + p.charPos.getOrElse(i) { (i + 0.5f) / p.text.length } * (q[2] - q[0]) - b[0]) / w
            right = max(right, q[2])
        }
        return TextLine(text.toString(), Quad(floatArrayOf(b[0], b[2], b[2], b[0]), floatArrayOf(row.top, row.top, row.bottom, row.bottom)),
            row.pieces.minOf { it.confidence }, pos.toFloatArray())
    }
}
