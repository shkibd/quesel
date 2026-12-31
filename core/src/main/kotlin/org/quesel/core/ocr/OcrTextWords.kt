package org.quesel.core.ocr

import org.quesel.core.geom.TurnedBox
import org.quesel.core.ui.BlockOrder

/**
 * A word with its upright box in image pixels and the index of the line it came from (reading
 * order). [turned] is the box the word really fills when its line is slanted.
 */
class OcrWord(
    val left: Float, val top: Float, val right: Float, val bottom: Float, val text: String, val line: Int,
    val turned: TurnedBox? = null,
)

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
            val slant = line.quad.turned()?.let { TurnedBox(it.cx + dx, it.cy + dy, it.width, it.height, it.angle) }
            val txt = line.text; var i = 0
            val rtl = line.charPos.size == txt.length && RightToLeft.line(txt)
            while (i < txt.length) {
                if (txt[i] == ' ') { i++; continue }
                var j = i; while (j < txt.length && txt[j] != ' ') j++
                val pos = line.charPos; val n = txt.length
                val exact = pos.size == n
                // Word edges sit at the CTC positions of the surrounding spaces (or line ends).
                val (left, right) = if (rtl && j - i < n) RightToLeft.span(pos, i, j - 1) else
                    (if (i == 0) 0f else if (exact) pos[i - 1] else i / n.toFloat()) to (if (j >= n) 1f else if (exact) pos[j] else j / n.toFloat())
                val turned = slant?.part(left, right)
                // A word that is the whole line keeps the line's own bounds.
                val box = turned?.takeIf { left > 0f || right < 1f }?.bounds()
                val word = txt.substring(i, j)
                out += if (box != null) OcrWord(box.left, box.top, box.right, box.bottom, word, li, turned)
                    else OcrWord(l + w * left, t, l + w * right, t + h, word, li, turned)
                i = j
            }
        }
        return out
    }
}
