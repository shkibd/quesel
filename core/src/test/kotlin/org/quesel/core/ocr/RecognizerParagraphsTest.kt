package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

/** Lines a recognizer already grouped into paragraphs (Cloud Vision) keep that grouping. */
class RecognizerParagraphsTest {
    private fun line(text: String, l: Float, t: Float, r: Float, b: Float) =
        TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)), 0.99f, FloatArray(0))

    private fun texts(lines: List<TextLine>) = TextLayout.groupBlocks(lines).map { b -> b.lines.map { it.text } }

    private fun inParagraph(p: Int, text: String, l: Float, t: Float, r: Float, b: Float) =
        TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)), 1f, FloatArray(0), p)

    @Test
    fun aRecognizersParagraphStaysOneBlockAcrossAWideGap() {
        // Tight Cloud Vision boxes: the gap is wider than the line, which geometry would split.
        val lines = listOf(
            inParagraph(0, "This site uses cookies,", 60f, 960f, 380f, 990f),
            inParagraph(0, "to improve our services.", 60f, 1030f, 380f, 1060f),
        )
        assertEquals(listOf(listOf(lines[0].text, lines[1].text)), texts(lines))
    }

    @Test
    fun separateParagraphsStaySeparateWhenGeometryWouldJoinThem() {
        val lines = listOf(
            inParagraph(0, "Weekend weather", 60f, 100f, 500f, 140f),
            inParagraph(1, "On Saturday it will be cloudy", 60f, 145f, 500f, 185f),
            inParagraph(1, "in the north of the country", 60f, 190f, 500f, 230f),
        )
        assertEquals(listOf(listOf(lines[0].text), listOf(lines[1].text, lines[2].text)), texts(lines))
    }

    @Test
    fun anIndependentLineBetweenParagraphLinesSplitsTheBlock() {
        // The apps' own text replaces the middle cloud line: joining the outer cloud lines
        // across it would make their block cover the independent line.
        val lines = listOf(
            inParagraph(0, "alpha", 0f, 0f, 100f, 10f),
            line("beta", 0f, 13f, 100f, 23f),
            inParagraph(0, "gamma", 0f, 26f, 100f, 36f),
        )
        assertEquals(
            listOf(listOf("alpha"), listOf("beta"), listOf("gamma")),
            texts(lines),
        )
    }

    @Test
    fun linesWithoutAParagraphNeverJoinOneFromTheRecognizer() {
        // An app's own text read beside a Cloud Vision answer: grouped among itself only.
        val lines = listOf(
            inParagraph(0, "Read the full article", 60f, 100f, 500f, 140f),
            line("Subscribe", 60f, 145f, 500f, 185f),
            line("to the newsletter", 60f, 190f, 500f, 230f),
        )
        assertEquals(listOf(listOf(lines[0].text), listOf(lines[1].text, lines[2].text)), texts(lines))
    }
}
