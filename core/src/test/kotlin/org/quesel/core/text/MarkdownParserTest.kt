package org.quesel.core.text

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownParserTest {
    @Test
    fun headingsKeepTheirLevelAndText() {
        assertEquals(listOf(MarkdownBlock.Heading(2, "Title")), MarkdownParser.parse("## Title"))
    }

    @Test
    fun bulletsDropTheirMarker() {
        assertEquals(listOf(MarkdownBlock.Bullet("one")), MarkdownParser.parse("- one"))
        assertEquals(listOf(MarkdownBlock.Bullet("two")), MarkdownParser.parse("* two"))
    }

    @Test
    fun numberedLinesAreKeptAsWritten() {
        assertEquals(listOf(MarkdownBlock.Numbered("1. first")), MarkdownParser.parse("1. first"))
    }

    @Test
    fun tableCellsAreStrippedAndSeparatorRowsSkipped() {
        val blocks = MarkdownParser.parse("| **a** | `b` |\n|---|---|\n| c | d |")
        assertEquals(listOf(MarkdownBlock.Table(listOf(listOf("a", "b"), listOf("c", "d")))), blocks)
    }

    @Test
    fun blankLinesAreParagraphs() {
        assertEquals(listOf(MarkdownBlock.Paragraph("one"), MarkdownBlock.Paragraph(""), MarkdownBlock.Paragraph("two")),
            MarkdownParser.parse("one\n\ntwo"))
    }

    @Test
    fun crlfIsNormalised() {
        assertEquals(listOf(MarkdownBlock.Paragraph("one"), MarkdownBlock.Bullet("two")), MarkdownParser.parse("one\r\n- two"))
    }

    @Test
    fun inlineMarkersStayInTheText() {
        assertEquals(listOf(MarkdownBlock.Paragraph("a **b** and `c`")), MarkdownParser.parse("a **b** and `c`"))
    }

    @Test
    fun tableCellsWrapAtSpacesWithoutLosingText() {
        val cell = "alpha beta gamma delta epsilon"
        val lines = MarkdownTable.wrap(cell)
        assertEquals(cell, lines.joinToString(" "))
        assertEquals(true, lines.all { it.length <= MarkdownTable.CELL })
        assertEquals(listOf("short"), MarkdownTable.wrap("short"))
    }
}
