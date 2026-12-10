package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupBlocksTest {
    private fun line(text: String, l: Float, t: Float, r: Float, b: Float) =
        TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)), 0.99f, FloatArray(0))

    private fun texts(lines: List<TextLine>) = TextLayout.groupBlocks(lines).map { b -> b.lines.map { it.text } }

    @Test
    fun quotationEndsItsBlock() {
        val lines = listOf(
            line("\"chciałbym żeby ktoś wymyślił jakąś", 61f, 19f, 850f, 88f),
            line("zajebistą kaszę\"", 57f, 94f, 405f, 158f),
            line("Gryczan:", 60f, 168f, 263f, 228f),
        )
        assertEquals(listOf(listOf(lines[0].text, lines[1].text), listOf("Gryczan:")), texts(lines))
    }

    @Test
    fun quoteMarksInsideAParagraphDoNotSplitIt() {
        val lines = listOf(
            line("Mój kot, gdy wreszcie siadam do pracy: „Idealny", 34f, 909f, 1019f, 965f),
            line("moment, żeby poleżeć na klawiaturze”", 34f, 970f, 900f, 1026f),
            line("i dalej tekst", 34f, 1031f, 500f, 1087f),
        )
        assertEquals(1, texts(lines).size)
    }

    /** A line of [w] x [h] whose top-left corner is at ([x], [y]), turned by [deg] degrees. */
    private fun slanted(text: String, x: Float, y: Float, w: Float, h: Float, deg: Double): TextLine {
        val a = Math.toRadians(deg); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
        val px = floatArrayOf(0f, w, w, 0f); val py = floatArrayOf(0f, 0f, h, h)
        return TextLine(text, Quad(FloatArray(4) { x + px[it] * c - py[it] * s }, FloatArray(4) { y + px[it] * s + py[it] * c }), 0.99f, FloatArray(0))
    }

    @Test
    fun slantedParagraphGroupsAndKeepsItsAngle() {
        // Two lines of a page photographed at -12 degrees, one line height apart along the slant.
        val a = Math.toRadians(-12.0)
        val first = slanted("Szkoła", 200f, 600f, 300f, 50f, -12.0)
        val second = slanted("policealna", 200f - 60f * Math.sin(a).toFloat(), 600f + 60f * Math.cos(a).toFloat(), 300f, 50f, -12.0)
        val blocks = TextLayout.groupBlocks(listOf(first, second))
        assertEquals(1, blocks.size)
        val box = blocks[0].box()
        assertEquals(-12.0, Math.toDegrees(box.angle.toDouble()), 0.5)
        assertEquals(300f, box.width, 1f)
        assertEquals(110f, box.height, 1f)
    }

    @Test
    fun linesAtDifferentAnglesStayApart() {
        val upright = line("Studia", 300f, 600f, 500f, 650f)
        val tilted = slanted("magisterskie", 300f, 655f, 220f, 50f, -15.0)
        assertEquals(2, TextLayout.groupBlocks(listOf(upright, tilted)).size)
    }

    @Test
    fun uprightBoxIsTheBounds() {
        val box = TextBlock(listOf(line("a b", 10f, 20f, 110f, 60f))).box()
        assertEquals(0f, box.angle, 0f); assertEquals(60f, box.cx, 0.01f); assertEquals(40f, box.cy, 0.01f)
        assertEquals(100f, box.width, 0.01f); assertEquals(40f, box.height, 0.01f)
    }

    @Test
    fun piecesOfASlantedRowReadLeftToRight() {
        // "Szkoła policealna" rising to the right at -12 degrees, read as two pieces: the right
        // piece's top is higher, so it would come first by top edge.
        val a = Math.toRadians(-12.0)
        val left = slanted("Szkoła", 200f, 700f, 200f, 60f, -12.0)
        val right = slanted("policealna", 200f + 220f * Math.cos(a).toFloat(), 700f + 220f * Math.sin(a).toFloat(), 300f, 60f, -12.0)
        assertEquals(listOf(listOf("Szkoła", "policealna")), texts(listOf(right, left)))
    }

    @Test
    fun aValueSetFurtherRightBesideAnIconIsNotAWrap() {
        // pl_wiki.png: "Polska" follows a flag, so it starts right of "Europa" in the row above.
        val lines = listOf(line("Europa", 336f, 19f, 462f, 69f), line("Polska", 403f, 102f, 527f, 148f))
        assertEquals(listOf(listOf("Europa"), listOf("Polska")), texts(lines))
    }

    @Test
    fun centredAndRightAlignedLinesStayOneBlock() {
        assertEquals(1, texts(listOf(line("A centred heading line", 200f, 100f, 880f, 150f), line("goes on here", 340f, 160f, 740f, 210f))).size)
        assertEquals(1, texts(listOf(line("Right aligned text", 400f, 100f, 1000f, 150f), line("ends here", 700f, 160f, 1000f, 210f))).size)
    }

    @Test
    fun aListItemWrapsUnderItsTextAfterTheBullet() {
        val lines = listOf(line("• Ein langer Punkt, der umbricht", 60f, 100f, 900f, 150f), line("und hier weitergeht", 100f, 160f, 600f, 210f))
        assertEquals(1, texts(lines).size)
    }
}
