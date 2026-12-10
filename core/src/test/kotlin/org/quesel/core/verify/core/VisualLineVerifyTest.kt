package org.quesel.core.verify.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.VisualLine
import kotlin.random.Random

/**
 * Independent verification of review 2.4: left-to-right splitting must stay byte-identical to
 * `ScreenTextReader` at 0e8c998, and a right-to-left box must give one line per visual line.
 */
class VisualLineVerifyTest {
    private class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val centerY: Float get() = (top + bottom) * 0.5f
    }

    /** The wrap test and band tracking of `ScreenTextReader.lines` at 0e8c998. */
    private class BaseLine {
        private var top = 0f
        private var bottom = 0f
        private var lastRight = 0f
        private var empty = true

        fun starts(r: Box): Boolean = r.centerY !in top..bottom || r.left < lastRight - (r.bottom - r.top)

        fun remember(r: Box) {
            if (empty) {
                top = r.top
                bottom = r.bottom
                empty = false
            } else {
                if (r.top < top) top = r.top
                if (r.bottom > bottom) bottom = r.bottom
            }
            lastRight = r.right
        }

        fun reset() {
            top = 0f
            bottom = 0f
            lastRight = 0f
            empty = true
        }
    }

    private class NewLine {
        val line = VisualLine()
        private var top = 0f
        private var bottom = 0f
        private var empty = true

        fun starts(r: Box, codePoint: Int): Boolean = line.startsNewLine(codePoint, top, bottom, r.left, r.top, r.right, r.bottom)

        fun remember(r: Box, codePoint: Int) {
            if (empty) {
                top = r.top
                bottom = r.bottom
                empty = false
            } else {
                if (r.top < top) top = r.top
                if (r.bottom > bottom) bottom = r.bottom
            }
            line.remember(codePoint, r.left, r.right)
        }

        fun reset() {
            line.reset()
            top = 0f
            bottom = 0f
            empty = true
        }
    }

    @Test
    fun leftToRightSplittingIsIdenticalToTheBaseRule() {
        val random = Random(20261216)
        repeat(200) {
            val chars = StringBuilder()
            val boxes = ArrayList<Box>()
            var x = 5f
            var y = 10f
            val rowLimit = 60f + random.nextFloat() * 300f
            repeat(200) {
                val ch = when (random.nextInt(10)) {
                    0 -> ('0' + random.nextInt(10))
                    1 -> ".,;:!?-()\"'".random(random)
                    else -> 'a' + random.nextInt(26)
                }
                val width = 4f + random.nextFloat() * 14f
                if (x + width > rowLimit) {
                    x = 5f
                    y += 24f
                }
                boxes.add(Box(x, y, x + width, y + 18f))
                chars.append(ch)
                x += width
            }
            val base = BaseLine()
            val new = NewLine()
            for (i in chars.indices) {
                val r = boxes[i]
                val baseStart = i > 0 && base.starts(r)
                val newStart = i > 0 && new.starts(r, chars[i].code)
                assertEquals("LTR line $it char $i '${chars[i]}' at ${r.left},${r.top}", baseStart, newStart)
                if (baseStart) base.reset()
                if (newStart) new.reset()
                base.remember(r)
                new.remember(r, chars[i].code)
            }
        }
    }

    @Test
    fun rightToLeftBoxesGiveOneLinePerVisualLine() {
        // Three visual lines of Hebrew, 12 characters each, right to left, 20 px per character.
        val text = StringBuilder()
        val boxes = ArrayList<Box>()
        for (row in 0 until 3) {
            var x = 260f
            repeat(12) {
                text.append('\u05D0')
                boxes.add(Box(x - 20f, 10f + row * 24f, x, 28f + row * 24f))
                x -= 20f
            }
        }
        val (baseLines, newLines) = countLines(text.toString(), boxes)
        assertTrue("base split every right-to-left character", baseLines >= 30)
        assertEquals("one line per visual line", 3, newLines)
    }

    @Test
    fun digitLedRightToLeftLineStaysOneLine() {
        // One visual line: the LTR number "2024" at the right, the Hebrew word to its left on the
        // same band. The first strong-direction character is Hebrew; the gap before it must be
        // judged as right-to-left, so the numeric prefix does not start a new line.
        val text = "2024\u05E9\u05DC\u05D5\u05DD"
        val boxes = ArrayList<Box>()
        var x = 200f
        for (digit in "2024") {
            boxes.add(Box(x, 10f, x + 10f, 30f))
            x += 10f
        }
        x = 200f
        for (hebrew in "\u05E9\u05DC\u05D5\u05DD") {
            boxes.add(Box(x - 10f, 10f, x, 30f))
            x -= 10f
        }
        val (_, newLines) = countLines(text, boxes)
        assertEquals("one visual line must stay one line", 1, newLines)
    }

    private fun countLines(text: String, boxes: List<Box>): Pair<Int, Int> {
        val base = BaseLine()
        val new = NewLine()
        var baseCount = 0
        var newCount = 0
        var started = false
        var i = 0
        while (i < text.length) {
            // ScreenTextReader handles whitespace before the wrap test: it never starts a line.
            if (text[i].isWhitespace()) {
                i++
                continue
            }
            val r = boxes[i]
            val codePoint = text.codePointAt(i)
            if (started && base.starts(r)) {
                base.reset()
                baseCount++
            }
            if (started && new.starts(r, codePoint)) {
                new.reset()
                newCount++
            }
            base.remember(r)
            new.remember(r, codePoint)
            started = true
            i += Character.charCount(codePoint)
        }
        return (baseCount + 1) to (newCount + 1)
    }

    @Test
    fun mixedLineIsNotSplitAtAScriptBoundary() {
        // "abc " then a Hebrew word displayed right-to-left after it, then " def" continuing to
        // the right: the script boundaries are not line breaks.
        val text = "abc \u05E9\u05DC\u05D5\u05DD def"
        val boxes = ArrayList<Box>()
        var x = 10f
        for (ch in "abc ") {
            boxes.add(Box(x, 10f, x + 10f, 30f))
            x += 10f
        }
        // The word occupies [50, 90] but its characters advance leftwards inside it.
        var right = 90f
        for (ch in "\u05E9\u05DC\u05D5\u05DD") {
            boxes.add(Box(right - 10f, 10f, right, 30f))
            right -= 10f
        }
        x = 90f
        for (ch in " def") {
            boxes.add(Box(x, 10f, x + 10f, 30f))
            x += 10f
        }
        val (_, lines) = countLines(text, boxes)
        assertEquals("an embedded RTL word does not start a line", 1, lines)
    }

    @Test
    fun aRealWrapAcrossAScriptBoundaryIsStillFound() {
        // An RTL word on the first row, an LTR word on the second: the vertical check must catch
        // the wrap even though the first character of the new row changes script.
        val text = "\u05E9\u05DC\u05D5\u05DD abc"
        val boxes = ArrayList<Box>()
        var right = 100f
        for (ch in "\u05E9\u05DC\u05D5\u05DD") {
            boxes.add(Box(right - 20f, 10f, right, 30f))
            right -= 20f
        }
        var x = 10f
        for (ch in " abc") {
            boxes.add(Box(x, 34f, x + 20f, 54f))
            x += 20f
        }
        val (_, lines) = countLines(text, boxes)
        assertEquals(2, lines)
    }

    @Test
    fun supplementaryRightToLeftScriptsUseCodePointDirection() {
        // Adlam U+1E900 is a right-to-left script outside the BMP. The reader classifies the
        // whole code point, so one visual line of four Adlam code points stays one line.
        assertEquals(VisualLine.Direction.RTL, VisualLine.direction(0x1E900))
        val text = "\uD83A\uDD00\uD83A\uDD01\uD83A\uDD02\uD83A\uDD03"
        val boxes = ArrayList<Box>()
        var right = 240f
        for (codePoint in 0 until 4) {
            // Both halves of the surrogate pair report the same box, as Android does.
            val box = Box(right - 20f, 10f, right, 30f)
            boxes.add(box)
            boxes.add(box)
            right -= 20f
        }
        val (_, lines) = countLines(text, boxes)
        assertEquals("one visual line must stay one line", 1, lines)
    }

    @Test
    fun neutralFirstCharacterKeepsTheOldLeftToRightRule() {
        val line = VisualLine()
        line.remember('1', 190f, 210f)
        assertFalse("a digit advances rightwards", line.startsNewLine('2', 10f, 30f, 211f, 10f, 221f, 30f))
        assertTrue("the next row is a new line", line.startsNewLine('3', 10f, 30f, 5f, 40f, 15f, 60f))
    }
}
