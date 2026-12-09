package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class ParagraphsTest {
    private fun line(text: String) =
        TextLine(text, Quad(floatArrayOf(0f, 10f, 10f, 0f), floatArrayOf(0f, 0f, 10f, 10f)), 0.99f, FloatArray(0))

    @Test
    fun aHyphenJoinsALowerCaseContinuation() {
        assertEquals("cooperate", Paragraphs.paragraph(listOf(line("co-"), line("operate"))))
    }

    @Test
    fun aHyphenBeforeACapitalStaysAndTheLinesAreSeparated() {
        assertEquals("co- Operate", Paragraphs.paragraph(listOf(line("co-"), line("Operate"))))
    }

    @Test
    fun whitespaceAndLineEndingsAreTrimmed() {
        assertEquals("first line second", Paragraphs.paragraph(listOf(line("  first line\r\n"), line("\tsecond  "))))
    }

    @Test
    fun blankLinesSeparateNothing() {
        assertEquals("one two", Paragraphs.paragraph(listOf(line("one"), line(""), line("   "), line("two"))))
    }
}
