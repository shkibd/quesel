package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.image.BufferedImage

class TextFitTest {
    private val frc = FontRenderContext(null, true, true)
    private val other = Font(Font.SERIF, Font.PLAIN, 100) // not the font the page is drawn in
    private val measure = { s: String -> other.getStringBounds(s, frc).width.toFloat() / 100 }

    private class Screen(val width: Int = 700, val height: Int = 500) {
        val picture = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g: Graphics2D = picture.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            color = Color(0x1B, 0x1D, 0x20); fillRect(0, 0, width, height); color = Color(0xDD, 0xDD, 0xDD)
        }

        /** Draws [text] and returns its right end. */
        fun write(text: String, x: Int, baseline: Int, size: Int = 28, style: Int = Font.PLAIN): Int {
            g.font = Font(Font.SANS_SERIF, style, size); g.drawString(text, x, baseline)
            return x + g.fontMetrics.stringWidth(text)
        }

        fun image() = ArgbImage(width, height, picture.getRGB(0, 0, width, height, null, 0, width))
    }

    private fun loose(text: String, l: Int, t: Int, r: Int, b: Int, window: Int = 0) =
        LooseText(text, floatArrayOf(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat()), window)

    private fun Screen.place(text: String, l: Int, t: Int, r: Int, b: Int) =
        TextFit.place(text, l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat(), image(), measure)

    @Test fun aHeadingGetsItsOwnWidthNotThatOfThePage() {
        val s = Screen()
        val end = s.write("Welcome to Joplin!", 32, 80, 34, Font.BOLD)
        val line = checkNotNull(s.place("Welcome to Joplin!", 32, 40, 680, 100)).single()
        val b = line.quad.bounds()
        assertEquals("Welcome to Joplin!", line.text)
        assertEquals(32f, b[0], 4f); assertEquals(end.toFloat(), b[2], 6f)
        val words = TextRows.words(line)
        assertEquals(listOf("Welcome", "to", "Joplin!"), words.map { it.text })
        assertEquals((32 + s.g.fontMetrics.stringWidth("Welcome to ")).toFloat(), words[2].quad.bounds()[0], 8f)
    }

    private val rows = listOf("Joplin is a free, open source note taking", "and to-do application, which helps you", "write and organise your notes.")

    @Test fun aParagraphIsBrokenWhereThePictureBreaksIt() {
        val s = Screen()
        rows.forEachIndexed { i, r -> s.write(r, 32, 70 + i * 44) }
        val lines = checkNotNull(s.place(rows.joinToString(" "), 32, 36, 690, 168))
        assertEquals(rows, lines.map { it.text })
        assertEquals("the rows share the box", 44f, lines[1].quad.bounds()[1] - lines[0].quad.bounds()[1], 1f)
    }

    @Test fun whatIsLeftOfAParagraphScrolledAwayDoesNotHoldAllOfIt() {
        val s = Screen()
        s.write(rows[2], 32, 70)
        assertNull("its last row", s.place(rows.joinToString(" "), 32, 36, 690, 80))
        assertNotNull(s.place(rows[2], 32, 36, 690, 80))
        assertNull("a row cut by the edge", s.place(rows[2], 32, 60, 690, 80))
        assertNull("nothing is there", s.place(rows[2], 32, 200, 690, 260))
        assertNull("something else is there", s.place("Settings", 32, 36, 690, 80))
    }

    @Test fun linksAndBoldWordsArePartOfTheirSentence() {
        val s = Screen()
        s.write("•", 10, 70)
        val a = s.write("Note Editor", 40, 70, style = Font.BOLD); s.write(" is where you write your notes. For", 40 + (a - 40), 70)
        val b = s.write("more read ", 40, 114); val c = s.write("the external guide", b, 114); val d = s.write(" and go on.", c, 114)
        s.g.fillRect(b, 119, c - b, 2) // underlined
        s.g.fillRect(0, 160, 700, 2) // a line between this and what follows
        val placed = TextFit.placeAll(listOf(loose("• ", 10, 40, 30, 84), loose("Note Editor", 40, 40, a, 80),
            loose(" is where you write your notes. For more read ", 40, 40, 690, 124), loose("the external guide", b, 84, c, 124), loose(" and go on.", c, 84, d, 124)), s.image(), measure)
        assertEquals(listOf("•", "Note Editor is where you write your notes. For", "more read the external guide and go on."), placed.lines.map { it.text })
        assertTrue(placed.left.isEmpty())
    }

    @Test fun footnoteMarksAndSpacesBetweenLinksDoNotBreakASentence() {
        val s = Screen()
        val a = s.write("and tourism.", 40, 70); val b = s.write("[13]", a, 60, 20); s.write(" Lisbon is amongst the", b, 70)
        val c = s.write("cities of", 40, 114); val d = s.write("Celtic", c + 9, 114); s.write(", and older.", d, 114)
        val placed = TextFit.placeAll(listOf(loose("and tourism.", 40, 42, a, 78), loose("[13]", a, 40, b, 66),
            loose(" Lisbon is amongst the", b, 42, 600, 78), loose("cities of", 40, 86, c, 122), loose("Celtic", c + 9, 86, d, 122), loose(", and older.", d, 86, 600, 122)), s.image(), measure)
        assertEquals(listOf("and tourism.[13] Lisbon is amongst the", "cities of Celtic, and older."), placed.lines.map { it.text })
    }

    @Test fun aTextThatSharesItsRowsIsNotPlacedWithoutTheOthers() {
        val s = Screen()
        val a = s.write("other region", 32, 70)
        s.write(" in Portugal, and the capital", a, 70); s.write("is the richest city of them", 32, 114)
        val rest = loose(" in Portugal, and the capital is the richest city of them", 32, 40, 690, 124)
        val placed = TextFit.placeAll(listOf(loose("قهوه", 32, 40, a, 80), rest), s.image(), measure)
        assertTrue(placed.lines.isEmpty())
        assertEquals(2, placed.left.size)
    }

    @Test fun twoButtonsInARowStayTwo() {
        val s = Screen()
        val a = s.write("Save article", 40, 70); s.write("Mark as unread", 380, 70)
        val placed = TextFit.placeAll(listOf(loose("Save article", 40, 40, a, 80, 1), loose("Mark as unread", 380, 40, 620, 80, 2)), s.image(), measure)
        assertEquals(listOf("Save article", "Mark as unread"), placed.lines.map { it.text })
        assertEquals(listOf(1, 2), placed.windows)
    }

    @Test fun textOnAPhotoIsLeftToBeRead() {
        val s = Screen()
        for (x in 0 until 700) for (y in 0 until 100) s.picture.setRGB(x, y, Color.HSBtoRGB(x / 90f + y / 40f, 1f, 1f))
        s.write("Welcome", 32, 70)
        val at = loose("Welcome", 32, 36, 690, 80)
        assertEquals(listOf(at.box), TextFit.placeAll(listOf(at), s.image(), measure).left)
    }

    private fun line(text: String, l: Float, t: Float, r: Float, b: Float) = TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)), 1f,
        FloatArray(text.length) { measure(text.substring(0, it)).plus(measure(text.substring(0, it + 1))) / 2 / measure(text) })

    @Test fun aLineTheAppPlacedHasToBeThere() {
        val s = Screen()
        val end = s.write("Joplin has three main columns", 32, 70).toFloat()
        val img = s.image()
        assertTrue(TextFit.shows(line("Joplin has three main columns", 32f, 40f, end, 80f), img))
        assertFalse("under a bar of one colour", TextFit.shows(line("Joplin has three main columns", 32f, 240f, end, 280f), img))
        assertFalse("mostly beside the text", TextFit.shows(line("Joplin has three main columns", end - 40, 40f, end + 180, 80f), img))
    }

    @Test fun aLineUnderABannerIsNotThere() {
        val s = Screen()
        s.write("Free on the app store, get it now", 60, 262)
        s.g.color = Color.BLACK; s.g.fillRect(0, 292, 700, 208) // the bar below the banner
        assertFalse(TextFit.shows(line("CURRENT VIDEOS", 60f, 256f, 340f, 301f), s.image()))
    }

    @Test fun anUnderlinedLinkIsThere() {
        val s = Screen()
        val end = s.write("privacy policy", 32, 70); s.g.fillRect(32, 75, end - 32, 2)
        assertTrue(TextFit.shows(line("privacy policy", 32f, 40f, end.toFloat(), 80f), s.image()))
    }
}
