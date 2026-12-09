package org.quesel.core.text

import org.junit.Assert.assertEquals
import org.junit.Test

class EntityTextTest {
    @Test
    fun splitLinesKeepsOffsetsIncludingTheLineBreaks() {
        assertEquals(
            listOf(TextLineSpan(0, 2, "ab"), TextLineSpan(3, 5, "cd")),
            EntityText.splitLines("ab\ncd"),
        )
    }

    @Test
    fun titleUsesTheRestOfTheDateLine() {
        val text = "Dinner at Luigi's, 12/08/2026"
        val start = text.indexOf("12/08/2026")
        assertEquals("Dinner at Luigi's", EntityText.title(EntityText.splitLines(text), start, start + 10))
    }

    @Test
    fun titleFallsBackToTheTextLineAbove() {
        val text = "Dinner\n12/08/2026"
        val start = text.indexOf("12/08/2026")
        assertEquals("Dinner", EntityText.title(EntityText.splitLines(text), start, start + 10))
    }

    @Test
    fun titleSkipsDigitOnlyLines() {
        val text = "Dinner\n12:30\n12/08/2026"
        val start = text.indexOf("12/08/2026")
        assertEquals("Dinner", EntityText.title(EntityText.splitLines(text), start, start + 10))
    }

    @Test
    fun titleFallsBackToTheTextLineBelow() {
        val text = "12/08/2026\nDinner with Ana"
        assertEquals("Dinner with Ana", EntityText.title(EntityText.splitLines(text), 0, 10))
    }

    @Test
    fun emptyTextHasNoTitle() {
        assertEquals("", EntityText.title(EntityText.splitLines(""), 0, 0))
    }
}
