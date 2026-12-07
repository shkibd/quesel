package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LineMergeTest {
    private fun line(text: String, l: Float, t: Float, r: Float, b: Float) =
        TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)), 0.9f,
            FloatArray(text.length) { (it + 0.5f) / text.length })

    @Test
    fun joinsWordsOnOneLine() {
        val out = LineMerge.merge(listOf(line("world", 140f, 100f, 240f, 130f), line("Hello", 20f, 101f, 120f, 131f)))
        assertEquals(1, out.size)
        assertEquals("Hello world", out[0].text)
        assertEquals(11, out[0].charPos.size)
        val pos = out[0].charPos
        assertTrue("positions stay in reading order", (1 until pos.size).all { pos[it - 1] < pos[it] })
        assertEquals(20f, out[0].quad.bounds()[0], 0f); assertEquals(240f, out[0].quad.bounds()[2], 0f)
    }

    @Test
    fun chainsSeveralPieces() {
        val out = LineMerge.merge(listOf(line("a", 0f, 0f, 20f, 30f), line("b", 40f, 0f, 60f, 30f), line("c", 80f, 1f, 100f, 31f)))
        assertEquals(listOf("a b c"), out.map { it.text })
    }

    @Test
    fun keepsColumnsAndOtherLinesApart() {
        val out = LineMerge.merge(listOf(
            line("Name", 20f, 100f, 120f, 130f), line("Value", 400f, 100f, 500f, 130f), // far apart: columns
            line("Next line", 20f, 140f, 200f, 170f),                                     // below
            line("Big", 140f, 90f, 260f, 150f),                                           // twice the height
        ))
        assertEquals(4, out.size)
    }

    @Test
    fun joinsWordGapInsideParagraph() {
        val para = (0 until 5).map { i -> line("line $i of a paragraph", 20f, 100f + 40 * i, 600f, 130f + 40 * i) }
        val split = listOf(line("first", 20f, 300f, 200f, 330f), line("second", 220f, 300f, 600f, 330f))
        val out = LineMerge.merge(para + split)
        assertTrue(out.any { it.text == "first second" })
    }

    @Test
    fun keepsLabelValueColumnsApart() {
        // Gap smaller than a word gap, but nothing crosses it in the rows around: two columns.
        val rows = (0 until 5).flatMap { i -> listOf(line("Label$i", 20f, 100f + 40 * i, 120f, 130f + 40 * i),
            line("Value$i", 140f, 100f + 40 * i, 240f, 130f + 40 * i)) }
        assertEquals(10, LineMerge.merge(rows).size)
    }

    @Test
    fun dropsIconBetweenOverlappingPieces() {
        val out = LineMerge.merge(listOf(line("Wi-Fi", 20f, 100f, 120f, 130f), line("• Network", 110f, 100f, 260f, 130f)))
        assertEquals(listOf("Wi-Fi Network"), out.map { it.text })
        assertEquals(out[0].text.length, out[0].charPos.size)
    }
}
