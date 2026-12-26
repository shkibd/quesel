package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.quesel.core.ui.TextColors

/** Rows as a browser reports them: 20 pixels a letter, 50 high, a text for every link. */
class TextRowsTest {
    private fun piece(text: String, left: Float, top: Float = 100f, height: Float = 50f) = text.length.let { n ->
        val right = left + 20 * n
        TextLine(text, Quad(floatArrayOf(left, right, right, left), floatArrayOf(top, top, top + height, top + height)), 1f, FloatArray(n) { (it + 0.5f) / n })
    }

    /** [text] with its links in [brackets], as pieces next to each other. */
    private fun row(text: String, left: Float = 40f, top: Float = 100f): List<TextLine> {
        val out = ArrayList<TextLine>(); var x = left
        for (part in text.split('[', ']')) {
            val shown = part.trim()
            if (shown.isNotEmpty()) out += piece(shown, x + 20 * part.indexOf(shown), top)
            x += 20 * part.length
        }
        return out
    }

    @Test fun piecesOfARowBecomeOneText() {
        val rows = TextRows.join(row("in [Mitteleuropa] beiderseits ([Oder]), des") + row("[Sudeten] und [Beskiden].", top = 170f))
        assertEquals(listOf("in Mitteleuropa beiderseits (Oder), des", "Sudeten und Beskiden."), rows.map { it.text })
        assertEquals(rows[0].text.length, rows[0].charPos.size)
        val b = rows[0].quad.bounds()
        assertEquals("letters keep their places", 40f + 20 * 3 + 10, b[0] + rows[0].charPos[3] * (b[2] - b[0]), 0.5f)
    }

    @Test fun footnotesDoNotCutTheRow() {
        val rows = TextRows.join(listOf(piece("Polen", 40f), piece("[12]", 140f, 92f, 28f), piece("und", 240f)))
        assertEquals(listOf("Polen[12] und"), rows.map { it.text })
        assertEquals("the row is as high as its words", 50f, rows[0].quad.bounds().let { it[3] - it[1] }, 0f)
    }

    @Test fun tabsAndColumnsStayApart() {
        val lines = listOf(piece("Artikel", 40f), piece("Diskussion", 220f), piece("Titel", 40f, 300f, 90f), piece("klein", 150f, 330f, 40f))
        assertEquals(lines.map { it.text }, TextRows.join(lines).map { it.text })
        assertSame(lines[1], TextRows.join(lines)[1])
    }

    private val body = 0xFF202122.toInt()
    private val link = 0xFF3366CC.toInt()

    private fun blocks(vararg rows: Pair<String, Int>, words: List<List<Int>>): List<String> {
        val lines = rows.mapIndexed { i, r -> piece(r.first, 40f, 100f + 70 * i) }
        return TextLayout.splitByInk(TextBlock(lines), rows.map { it.second }, TextColors::sameInk,
            shared = { i, j -> words[i].any { it in words[j] } }).map { Paragraphs.paragraph(it.lines) }
    }

    @Test fun aSentenceIsNotCutWhereARowIsMostlyLink() {
        assertEquals(1, blocks("Ein kleiner Teil gehört zu" to body, "Deutschland und Tschechien im" to link, "Süden der Provinz." to body,
            words = listOf(listOf(body), listOf(link, body), listOf(body))).size)
    }

    @Test fun aLinkBelowAParagraphIsItsOwn() {
        assertEquals(listOf("Ein kleiner Teil gehört zu Polen.", "Mehr über Schlesien"),
            blocks("Ein kleiner Teil gehört zu" to body, "Polen." to body, "Mehr über Schlesien" to link, words = listOf(listOf(body), listOf(body, link), listOf(link))))
    }

    @Test fun wordsAreWhereTheirLettersAre() {
        val words = TextRows.words(piece("ab (cde) f", 0f))
        assertEquals(listOf("ab", "(cde)", "f"), words.map { it.text })
        assertEquals(listOf(0f, 60f, 180f), words.map { Math.round(it.quad.bounds()[0]).toFloat() })
        assertEquals(listOf(40f, 160f, 200f), words.map { Math.round(it.quad.bounds()[2]).toFloat() })
    }
}
