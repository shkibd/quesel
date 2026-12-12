package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine

/** The per-line inks computed while cutting blocks must survive the cut and reach the overlay. */
class InkedLinesTest {
    private val red = 0xFFD93025.toInt()
    private val blue = 0xFF1A0DAB.toInt()
    private val grey = 0xFF5F6368.toInt()
    private val image = ArgbImage(1, 1, intArrayOf(0xFF000000.toInt()))
    private val otherImage = ArgbImage(1, 1, intArrayOf(0xFFFFFFFF.toInt()))

    private fun line(left: Float, top: Float, text: String) = TextLine(
        text,
        Quad(floatArrayOf(left, left + 40f, left + 40f, left), floatArrayOf(top, top, top + 10f, top + 10f)),
        1f,
        FloatArray(1) { 0.5f },
    )

    @Test
    fun `inks stay with their lines and their sub-lists`() {
        val lines = List(3) { line(it * 50f, 0f, "line $it") }
        val inked = InkedLines(image, lines, listOf(red, blue, grey))
        assertEquals(3, inked.size)
        assertEquals("line 1", inked[1].text)
        assertEquals(red, inked.inkAt(image, 0))
        assertEquals(blue, inked.inkAt(image, 1))
        assertEquals(grey, inked.inkAt(image, 2))
        assertNull("inks from another screenshot must not be reused", inked.inkAt(otherImage, 0))
        val tail = inked.subList(1, 3)
        assertTrue(tail is InkedLines)
        val styledTail = tail as InkedLines
        assertEquals(blue, styledTail.inkAt(image, 0))
        assertEquals(grey, styledTail.inkAt(image, 1))
    }

    @Test
    fun `blocks split by ink keep the per-line inks`() {
        // Two rows of two lines; the second row is a different ink, so splitByInk cuts there.
        val lines = listOf(
            line(0f, 0f, "a"), line(60f, 0f, "b"),
            line(0f, 30f, "c"), line(60f, 30f, "d"),
        )
        val inks = listOf(red, red, blue, blue)
        val inked = InkedLines(image, lines, inks)
        val blocks = TextLayout.splitByInk(TextBlock(inked), inks, TextColors::sameInk)
        assertEquals(2, blocks.size)
        for (block in blocks) {
            assertTrue(block.lines is InkedLines)
            val style = block.lines as InkedLines
            for (index in block.lines.indices) {
                val original = lines.indexOf(block.lines[index])
                assertEquals(inks[original], style.inkAt(image, index))
            }
        }
        assertEquals(listOf("a", "b"), blocks[0].lines.map { it.text })
        assertEquals(listOf("c", "d"), blocks[1].lines.map { it.text })
    }
}
