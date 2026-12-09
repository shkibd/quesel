package org.quesel.core.ocr

/** A word with its box in image pixels and the index of the line it came from (reading order). */
class OcrWord(val left: Float, val top: Float, val right: Float, val bottom: Float, val text: String, val line: Int)

/** Splits OCR lines into words with image-space boxes using the CTC character positions. */
object OcrTextWords {
    /**
     * The overlay's base reading order: upright bounds, lines sorted by top, rows sharing half
     * the smaller height, left to right within a row. This is the order word selection and the
     * panel text were built on; the OCR pipeline has its own [TextLayout] order.
     */
    private fun overlayOrder(lines: List<TextLine>): List<TextLine> {
        val sorted = lines.sortedBy { it.quad.bounds()[1] }
        val rows = ArrayList<MutableList<TextLine>>()
        var rowTop = 0f; var rowBottom = 0f
        for (l in sorted) {
            val b = l.quad.bounds()
            val overlap = minOf(b[3], rowBottom) - maxOf(b[1], rowTop)
            if (rows.isNotEmpty() && overlap >= 0.5f * minOf(b[3] - b[1], rowBottom - rowTop)) {
                rows.last() += l; rowBottom = maxOf(rowBottom, b[3])
            } else { rows += mutableListOf(l); rowTop = b[1]; rowBottom = b[3] }
        }
        return rows.flatMap { r -> r.sortedBy { it.quad.bounds()[0] } }
    }

    fun words(lines: List<TextLine>, dx: Float = 0f, dy: Float = 0f): List<OcrWord> {
        val out = ArrayList<OcrWord>()
        overlayOrder(lines).forEachIndexed { li, line ->
            val b = line.quad.bounds(); val l = b[0] + dx; val t = b[1] + dy; val w = b[2] - b[0]; val h = b[3] - b[1]
            val txt = line.text; var i = 0
            while (i < txt.length) {
                if (txt[i] == ' ') { i++; continue }
                var j = i; while (j < txt.length && txt[j] != ' ') j++
                val pos = line.charPos; val n = txt.length
                val exact = pos.size == n
                // Word edges sit at the CTC positions of the surrounding spaces (or line ends).
                val left = if (i == 0) 0f else if (exact) pos[i - 1] else i / n.toFloat()
                val right = if (j >= n) 1f else if (exact) pos[j] else j / n.toFloat()
                out += OcrWord(l + w * left, t, l + w * right, t + h, txt.substring(i, j), li)
                i = j
            }
        }
        return out
    }
}
