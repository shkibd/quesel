package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review 2.4: right-to-left text must not be split into one character per line. */
class VisualLineTest {
    private val line = VisualLine()
    private val top = 10f
    private val bottom = 30f

    private fun remember(ch: Char, left: Float, right: Float) = line.remember(ch, left, right)

    private fun starts(ch: Char, left: Float, right: Float, charTop: Float = top, charBottom: Float = bottom) =
        line.startsNewLine(ch, top, bottom, left, charTop, right, charBottom)

    @Test
    fun classifiesScriptDirections() {
        assertEquals(VisualLine.Direction.LTR, VisualLine.direction('a'))
        assertEquals(VisualLine.Direction.LTR, VisualLine.direction('Z'))
        assertEquals(VisualLine.Direction.RTL, VisualLine.direction('\u05D0')) // Hebrew alef
        assertEquals(VisualLine.Direction.RTL, VisualLine.direction('\u0627')) // Arabic alef
        assertEquals(VisualLine.Direction.NEUTRAL, VisualLine.direction('1'))
        assertEquals(VisualLine.Direction.NEUTRAL, VisualLine.direction('#'))
        assertEquals(VisualLine.Direction.NEUTRAL, VisualLine.direction(' '))
    }

    @Test
    fun leftToRightCharactersContinueAndWrapsStartNewLine() {
        remember('a', 10f, 20f)
        assertFalse(starts('b', 21f, 31f))
        remember('b', 21f, 31f)
        remember('c', 190f, 210f)
        assertFalse(starts('d', 211f, 221f))
        // The next line starts at the left margin, far left of the last character.
        assertTrue(starts('e', 5f, 15f))
        // A character on another visual row is a new line even at the same horizontal position.
        assertTrue(starts('f', 211f, 221f, charTop = 40f, charBottom = 60f))
    }

    @Test
    fun rightToLeftCharactersContinueLeftwards() {
        remember('\u05D0', 200f, 220f)
        assertFalse(starts('\u05D1', 180f, 200f))
        remember('\u05D1', 180f, 200f)
        assertFalse(starts('\u05D2', 160f, 180f))
        remember('\u05D2', 160f, 180f)
        // The next line starts at the right margin, far right of the last character.
        assertTrue(starts('\u05D3', 230f, 250f))
        // Arabic behaves the same.
        line.reset()
        remember('\u0627', 200f, 220f)
        assertFalse(starts('\u0628', 180f, 200f))
    }

    @Test
    fun mixedLineIsNotSplitAtScriptBoundaries() {
        // "abc \u05e9\u05dc\u05d5\u05dd": an embedded right-to-left word in a left-to-right line.
        remember('a', 100f, 110f)
        remember('b', 111f, 121f)
        remember('c', 122f, 132f)
        remember('\u05E9', 140f, 160f)
        assertFalse("script boundary", starts('\u05DC', 120f, 140f))
        remember('\u05DC', 120f, 140f)
        assertFalse(starts('\u05D5', 100f, 120f))
        remember('\u05D5', 100f, 120f)
        remember('\u05DD', 80f, 100f)
        assertFalse("script boundary back", starts('d', 161f, 171f))
        remember('d', 161f, 171f)
        // A real wrap is still found by the vertical check across a script boundary.
        assertTrue(starts('\u05E9', 600f, 620f, charTop = 40f, charBottom = 60f))
    }

    @Test
    fun mixedRightToLeftLineWithLatinRun() {
        // "\u05d0\u05d1\u05d2 abc": a left-to-right run inside a right-to-left line.
        remember('\u05D0', 300f, 320f)
        remember('\u05D1', 280f, 300f)
        remember('\u05D2', 260f, 280f)
        assertFalse("run boundary", starts('a', 230f, 250f))
        remember('a', 230f, 250f)
        assertFalse(starts('b', 251f, 271f))
        remember('b', 251f, 271f)
        assertFalse(starts('c', 272f, 292f))
        remember('c', 272f, 292f)
        assertFalse("run boundary back", starts('\u05D3', 200f, 220f))
        remember('\u05D3', 200f, 220f)
        assertTrue(starts('\u05D4', 300f, 320f, charTop = 40f, charBottom = 60f))
    }

    @Test
    fun resetForgetsTheLine() {
        remember('\u05D0', 200f, 220f)
        line.reset()
        // The first character of a new line is never a wrap by the horizontal rule.
        assertFalse(starts('a', 400f, 410f))
    }

    @Test
    fun neutralRunKeepsTheLeftToRightWrap() {
        // A line of digits has no script direction; it must wrap like the old reader.
        remember('1', 190f, 210f)
        assertTrue(starts('2', 5f, 15f))
        assertFalse(starts('3', 211f, 221f))
    }
}
