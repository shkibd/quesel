package org.quesel.core.ocr

import org.quesel.core.ui.BlockOrder

/** A word with its box in image pixels and the index of the line it came from (reading order). */
class OcrWord(val left: Float, val top: Float, val right: Float, val bottom: Float, val text: String, val line: Int)

/** Splits OCR lines into words with image-space boxes using the CTC character positions. */
object OcrTextWords {
    /**
     * The overlay's reading order ([BlockOrder]) over upright bounds: the order word selection and
     * the panel text were built on. The OCR pipeline has its own [TextLayout] order.
     */
    private fun overlayOrder(lines: List<TextLine>): List<TextLine> =
        BlockOrder.order(lines.map { it.quad.bounds() }).map { lines[it] }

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
