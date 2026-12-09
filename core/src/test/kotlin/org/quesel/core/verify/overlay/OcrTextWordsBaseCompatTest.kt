package org.quesel.core.verify.overlay

import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.ocr.OcrTextWords
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine

/**
 * Independent base-compatibility check for the word splitter moved from `ui/TextWords.kt` to
 * `core/ocr/OcrTextWords.kt`. The base overlay order and splitter are copied here; every line,
 * word box, text and line index must be the same for upright text.
 */
class OcrTextWordsBaseCompatTest {

    private data class OldWord(val left: Float, val top: Float, val right: Float, val bottom: Float, val text: String, val line: Int)

    /** Base `TextWords.readingOrder`: upright bounds, top sort, half-overlap rows, left in a row. */
    private fun baseUiOrder(lines: List<TextLine>): List<TextLine> {
        val sorted = lines.sortedBy { it.quad.bounds()[1] }
        val rows = ArrayList<MutableList<TextLine>>()
        var rowTop = 0f
        var rowBottom = 0f
        for (l in sorted) {
            val b = l.quad.bounds()
            val overlap = minOf(b[3], rowBottom) - maxOf(b[1], rowTop)
            if (rows.isNotEmpty() && overlap >= 0.5f * minOf(b[3] - b[1], rowBottom - rowTop)) {
                rows.last() += l; rowBottom = maxOf(rowBottom, b[3])
            } else { rows += mutableListOf(l); rowTop = b[1]; rowBottom = b[3] }
        }
        return rows.flatMap { r -> r.sortedBy { it.quad.bounds()[0] } }
    }

    /** Base `textWordsOf`. */
    private fun baseWords(lines: List<TextLine>, dx: Float = 0f, dy: Float = 0f): List<OldWord> {
        val out = ArrayList<OldWord>()
        baseUiOrder(lines).forEachIndexed { li, line ->
            val b = line.quad.bounds(); val l = b[0] + dx; val t = b[1] + dy; val w = b[2] - b[0]; val h = b[3] - b[1]
            val txt = line.text; var i = 0
            while (i < txt.length) {
                if (txt[i] == ' ') { i++; continue }
                var j = i; while (j < txt.length && txt[j] != ' ') j++
                val pos = line.charPos; val n = txt.length
                val exact = pos.size == n
                val left = if (i == 0) 0f else if (exact) pos[i - 1] else i / n.toFloat()
                val right = if (j >= n) 1f else if (exact) pos[j] else j / n.toFloat()
                out += OldWord(l + w * left, t, l + w * right, t + h, txt.substring(i, j), li)
                i = j
            }
        }
        return out
    }

    private fun line(text: String, l: Float, t: Float, r: Float, b: Float, pos: FloatArray = FloatArray(0)) =
        TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)), 0.99f, pos)

    private fun slanted(text: String, x: Float, y: Float, w: Float, h: Float, deg: Double): TextLine {
        val a = Math.toRadians(deg); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
        val px = floatArrayOf(0f, w, w, 0f); val py = floatArrayOf(0f, 0f, h, h)
        return TextLine(
            text,
            Quad(FloatArray(4) { x + px[it] * c - py[it] * s }, FloatArray(4) { y + px[it] * s + py[it] * c }),
            0.99f, FloatArray(0),
        )
    }

    private fun liveWords(lines: List<TextLine>, dx: Float = 0f, dy: Float = 0f) =
        OcrTextWords.words(lines, dx, dy).map { OldWord(it.left, it.top, it.right, it.bottom, it.text, it.line) }

    @Test
    fun uprightWordsKeepTheBaseBoxesAndOrder() {
        val lines = listOf(
            line("hello world", 10f, 10f, 200f, 30f, floatArrayOf(0.05f, 0.15f, 0.25f, 0.35f, 0.45f, 0.55f, 0.65f, 0.75f, 0.85f, 0.95f, 0.99f)),
            line("second line here", 10f, 34f, 220f, 54f),
            line("right column", 300f, 11f, 420f, 31f),
        )
        assertEquals(baseWords(lines), liveWords(lines))
        assertEquals(baseWords(lines, 7f, -3f), liveWords(lines, 7f, -3f))
    }

    @Test
    fun slantedMixedHeightPiecesKeepTheBaseOrder() {
        // Same -12 degree frame: a tall piece on the left and a small, higher piece on the right.
        // The base upright-box rows read the small one first; the app-side splitter must keep
        // that order (the OCR pipeline's own order is TextLayout and is tested separately).
        val tall = slanted("left", 3f, 87f, 99f, 56f, -12.0)
        val small = slanted("right", 153f, 64f, 207f, 17f, -12.0)
        val input = listOf(tall, small)
        assertEquals(listOf("right", "left"), baseWords(input).map { it.text })
        assertEquals(baseWords(input), liveWords(input))
    }
}
