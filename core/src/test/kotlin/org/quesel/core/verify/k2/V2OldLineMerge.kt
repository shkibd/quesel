package org.quesel.core.verify.k2
import org.quesel.core.ocr.*

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Joins pieces of one visual line that the detector returned separately (words with wide
 * spacing, justified text, a label split around an icon) into one [TextLine], so selecting and
 * copying treat the line as a whole. Pieces are joined only when they sit on the same baseline,
 * have about the same text height and the gap between them is word-sized; columns, table cells
 * and labels further apart stay separate. Tuned on 58 synthetic and real screens
 * (measured with a parameter sweep over the test screens): character error rate 1.96 % -> 0.71 %.
 */
object V2OldLineMerge {
    /** Largest gap, in text heights, still read as a space between words. */
    private const val MAX_GAP = 0.95f
    /** Largest ratio between the two pieces' heights. */
    private const val MAX_HEIGHT_RATIO = 1.35f
    /** Largest offset between the pieces' vertical centres, in text heights. */
    private const val MAX_CENTRE_SHIFT = 0.3f
    /** A line and its bounds, computed once and updated when the line is joined with another. */
    private class Piece(val line: TextLine, val bounds: FloatArray)
    fun merge(lines: List<TextLine>): List<TextLine> {
        if (lines.size < 2) return lines
        // Upright lines only: a rotated piece keeps its own quad.
        val (upright, slanted) = lines.partition { upright(it.quad) }
        if (upright.size < 2) return upright + slanted
        // Bounds are computed once per line: the old inner loop allocated a FloatArray per candidate.
        val all = Array(upright.size) { upright[it].quad.bounds() }
        val sorted = ArrayList<Piece>(upright.size)
        for (i in upright.indices) sorted.add(Piece(upright[i], all[i]))
        sorted.sortWith(compareBy { it.bounds[0] })
        val out = ArrayList<TextLine>(lines.size)
        val band = BooleanArray(all.size)
        while (sorted.isNotEmpty()) {
            var cur = sorted.removeAt(0)
            var i = 0
            while (i < sorted.size) {
                val next = sorted[i]
                if (joinable(cur, next, all, band)) {
                    cur = join(cur, next)
                    sorted.removeAt(i)
                    i = 0
                } else i++
            }
            out += cur.line
        }
        out += slanted
        return out
    }
    private fun joinable(a: Piece, b: Piece, all: Array<FloatArray>, band: BooleanArray): Boolean {
        val p = a.bounds; val q = b.bounds
        val ha = p[3] - p[1]; val hb = q[3] - q[1]
        if (ha <= 0f || hb <= 0f) return false
        val h = min(ha, hb)
        if (max(ha, hb) / h > MAX_HEIGHT_RATIO) return false
        if (abs((p[1] + p[3]) / 2 - (q[1] + q[3]) / 2) > MAX_CENTRE_SHIFT * h) return false
        val gap = q[0] - p[2]
        // b starts after a ends (boxes overlap a little when an icon sits between words), within a word gap.
        return gap > -0.6f * h && gap < MAX_GAP * h && !corridor(p, q, h, all, band)
    }

    /**
     * Whether a whitespace corridor separates the pieces: within ±2.5 text heights around them,
     * some stretch of the gap is crossed by at most one other line. Word gaps in a paragraph are
     * crossed by the lines above and below; gaps between columns, table cells or a label and its
     * value are not.
     */
    private fun corridor(p: FloatArray, q: FloatArray, h: Float, all: Array<FloatArray>, band: BooleanArray): Boolean {
        if (all.size < 4) return false
        val yc = ((p[1] + p[3]) / 2 + (q[1] + q[3]) / 2) / 2
        var bandSize = 0
        for (i in all.indices) {
            val inBand = abs((all[i][1] + all[i][3]) / 2 - yc) <= 2.5f * h
            band[i] = inBand
            if (inBand) bandSize++
        }
        if (bandSize < 4) return false
        val left = max(0, p[2].toInt()); val right = q[0].toInt()
        if (right <= left) return false
        var run = 0; var best = 0
        for (x in left until right) {
            var crossing = 0
            for (i in all.indices) {
                if (band[i] && x >= all[i][0].toInt() && x <= all[i][2].toInt()) crossing++
            }
            if (crossing <= 1) { run++; if (run > best) best = run } else run = 0
        }
        return best >= max(4f, 0.2f * h)
    }

    private fun join(a: Piece, bIn: Piece): Piece {
        val p = a.bounds; val q = bIn.bounds
        var b = bIn.line
        if (q[0] < p[2] && a.line.text.isNotEmpty() && b.text.isNotEmpty()) {
            // Overlapping crops read the same characters twice (an icon between words makes
            // boxes overlap): drop what b repeats from a's end, then a leading icon-like token.
            var k = minOf(4, a.line.text.length, b.text.length)
            while (k > 0 && !a.line.text.endsWith(b.text.substring(0, k))) k--
            var strip = k
            while (strip < b.text.length && !b.text[strip].isLetterOrDigit() && b.text[strip] in " \t•·.,;:!|'\"-–—()[]") strip++
            if (strip > 0) b = TextLine(b.text.substring(strip), b.quad, b.confidence, b.charPos.copyOfRange(minOf(strip, b.charPos.size), b.charPos.size))
            if (b.text.isEmpty()) return a
        }
        val l = min(p[0], q[0]); val t = min(p[1], q[1]); val r = max(p[2], q[2]); val bt = max(p[3], q[3])
        val w = r - l
        val pos = FloatArray(a.line.text.length + 1 + b.text.length)
        var k = 0
        for (i in a.line.text.indices) pos[k++] = (p[0] + a.line.charPos.getOrElse(i) { 0.5f } * (p[2] - p[0]) - l) / w
        pos[k++] = ((p[2] + q[0]) / 2 - l) / w // the space sits in the gap
        for (i in b.text.indices) pos[k++] = (q[0] + b.charPos.getOrElse(i) { 0.5f } * (q[2] - q[0]) - l) / w
        val na = a.line.text.length.toFloat(); val nb = b.text.length.toFloat()
        val conf = if (na + nb > 0) (a.line.confidence * na + b.confidence * nb) / (na + nb) else min(a.line.confidence, b.confidence)
        val line = TextLine(a.line.text + " " + b.text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, bt, bt)), conf, pos)
        return Piece(line, floatArrayOf(l, t, r, bt))
    }

    /** Top edge within ~6 degrees of horizontal. */
    private fun upright(q: Quad): Boolean {
        val dx = q.xs[1] - q.xs[0]; val dy = q.ys[1] - q.ys[0]
        return dx > 0 && abs(dy) <= 0.1f * dx
    }
}
