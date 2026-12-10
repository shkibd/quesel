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

    /** A line [top] px down, from x = 0 to [right], 20 px tall. */
    private fun at(text: String, top: Float, right: Float) =
        TextLine(text, Quad(floatArrayOf(0f, right, right, 0f), floatArrayOf(top, top, top + 20f, top + 20f)), 0.99f, FloatArray(0))

    @Test
    fun aListOfShortItemsKeepsOneItemPerLine() {
        val items = listOf("Silesian" to 80f, "Małopolska" to 100f, "Lublin" to 60f, "Opole region capital" to 200f)
        val lines = items.mapIndexed { i, (t, r) -> at(t, 30f * i, r) }
        assertEquals("Silesian\nMałopolska\nLublin\nOpole region capital", Paragraphs.paragraph(lines))
    }

    @Test
    fun aWrappedParagraphJoinsWithSpaces() {
        val lines = listOf(
            at("The weather at the weekend will be", 0f, 340f),
            at("Sunny with a light breeze from the", 30f, 336f),
            at("west.", 60f, 50f),
        )
        assertEquals("The weather at the weekend will be Sunny with a light breeze from the west.", Paragraphs.paragraph(lines))
    }

    @Test
    fun aSentenceThatEndsShortOfTheEdgeKeepsItsBreak() {
        val lines = listOf(
            at("The shop opens at nine every day of the", 0f, 390f),
            at("week.", 30f, 50f),
            at("Closed on public holidays and in the", 60f, 360f),
        )
        assertEquals("The shop opens at nine every day of the week.\nClosed on public holidays and in the", Paragraphs.paragraph(lines))
    }

    @Test
    fun aCapitalisedWordTooLongForTheGapWasWrapped() {
        val lines = listOf(
            at("Last year the trains to the city of", 0f, 350f),
            at("Constantinople ran late every day", 30f, 330f),
        )
        assertEquals("Last year the trains to the city of Constantinople ran late every day", Paragraphs.paragraph(lines))
    }
}
