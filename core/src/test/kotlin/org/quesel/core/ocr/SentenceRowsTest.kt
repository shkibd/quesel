package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ui.TextColors

/** Which rows of a page are one text: sentences with links and footnotes, menus, search results. */
class SentenceRowsTest {
    /** A row ten pixels a letter wide. */
    private fun row(text: String, top: Float, height: Float = 26f, left: Float = 24f): TextLine {
        val r = left + 10 * text.length
        return TextLine(text, Quad(floatArrayOf(left, r, r, left), floatArrayOf(top, top, top + height, top + height)), 0.99f, FloatArray(0))
    }

    private fun spaced(vararg rows: TextLine) = TextLayout.groupBlocks(rows.toList()).map { it.lines.size }

    private val black = 0xFF202122.toInt()
    private val blue = 0xFF3366CC.toInt()

    private fun inked(vararg rows: Pair<String, List<Int>>): List<Int> {
        val lines = rows.mapIndexed { i, r -> row(r.first, 100f + 40 * i) }
        return TextLayout.splitByInk(TextBlock(lines), rows.map { it.second.first() }, TextColors::sameInk,
            shared = { i, j -> rows[i].second.any { it in rows[j].second } }, marked = { a, b -> a == black && b == blue }).map { it.lines.size }
    }

    @Test fun aRowThatIsOnlyLinksDoesNotEndTheSentence() {
        assertEquals(listOf(4), inked(
            "Kontinents. Berlins Musik, Architektur," to listOf(black, blue),
            "Festivals, Spitzengastronomie, Nachtleben" to listOf(blue),
            "Museen, Bibliotheken und viele Bühnen" to listOf(blue),
            "und urbane Lebensqualität sind weltweit" to listOf(black)))
    }

    @Test fun anOpenSentenceGoesOnInALink() {
        assertEquals(listOf(2), inked("Zu weiteren Bedeutungen dieses Wortes siehe" to listOf(black), "Berlin (Begriffsklärung)." to listOf(blue)))
    }

    @Test fun aClosedSentenceDoesNot() {
        assertEquals(listOf(1, 1), inked("Mehr ist über diese Stadt nicht bekannt." to listOf(black), "Alle Artikel über Berlin" to listOf(blue)))
    }

    @Test fun theAddressOfASearchResultIsNotPartOfItsTitle() {
        assertEquals(listOf(1, 1), inked("https://www.stadtschnellbahn-berlin.de" to listOf(black), "Geschichte und Geschichten rund um die" to listOf(blue)))
    }

    @Test fun aFootnoteMakesARowHigherButIsNoHeading() {
        assertEquals(listOf(3), spaced(row("der meistbesuchten Destinationen des", 683f, 22f), row("Kontinents.[19] Berlins Musik, Architektur,", 717f, 36f),
            row("Festivals, Spitzengastronomie, Nachtleben", 765f, 24f)))
        assertEquals("a heading", listOf(1, 1), spaced(row("Kontinents Berlin", 600f, 36f), row("Festivals, Spitzengastronomie, Nachtleben", 645f, 22f)))
    }

    @Test fun rowsSetWideApartAreOneTextWhenTheSentenceGoesOn() {
        // The rows are 40 apart, and as high as their letters.
        assertEquals(listOf(4), spaced(row("Berlin wurde im 13. Jahrhundert erstmals urkundlich", 100f, 22f), row("erwähnt. Die Stadt war Hauptstadt der Mark", 140f, 22f),
            row("Brandenburg, Preußens und des Deutschen Reichs.", 180f, 22f), row("Im Laufe des 19. Jahrhunderts", 220f, 22f)))
    }

    @Test fun aMenuSetAsWideApartIsNot() {
        assertEquals(listOf(1, 1, 1), spaced(row("Webtechnologien", 100f, 22f), row("Webentwicklung lernen", 140f, 22f), row("Tutorials", 180f, 22f)))
    }

    @Test fun theFieldsOfAFormAreNot() {
        assertEquals(listOf(1, 1, 1), spaced(row("Zażółć gęślą jaźń 2026", 100f, 36f), row("Price: 1,234.56 EUR (incl. VAT)", 175f, 36f), row("Contact: hello@example.org", 250f, 36f)))
    }

    @Test fun figuresWithFootnotesInATableAreNot() {
        assertEquals(listOf(1, 1), spaced(row("456—457[1] м", 207f, 54f), row("636[2] × 79,5[2] км", 300f, 36f)))
    }
}
