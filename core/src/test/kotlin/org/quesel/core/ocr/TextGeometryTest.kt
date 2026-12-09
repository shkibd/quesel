package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.quesel.core.geom.Quad
import kotlin.math.abs

class TextGeometryTest {
    private fun line(text: String, left: Float, top: Float, right: Float, bottom: Float, pos: FloatArray) =
        TextLine(text, Quad(floatArrayOf(left, right, right, left), floatArrayOf(top, top, bottom, bottom)), 1f, pos)

    @Test fun `clip keeps the characters whose centre is inside the border`() {
        val l = line("hello", 0f, 0f, 100f, 20f, floatArrayOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f))
        val cut = TextGeometry.clipChars(l, 0f, 100f, 25f, 75f)
        assertEquals("ell", cut?.text)
    }

    @Test fun `clip trims spaces at both ends and drops doubles`() {
        val l = line("a  b", 0f, 0f, 100f, 20f, floatArrayOf(0.1f, 0.2f, 0.5f, 0.8f))
        assertEquals("a b", TextGeometry.clipChars(l, 0f, 100f, 0f, 100f)?.text)
    }

    @Test fun `clip without character positions keeps the line only when wholly inside`() {
        val l = line("abc", 10f, 0f, 60f, 20f, floatArrayOf())
        assertNull(TextGeometry.clipChars(l, 10f, 50f, 20f, 50f))
        assertSame(l, TextGeometry.clipChars(l, 10f, 50f, 0f, 100f))
    }

    @Test fun `inside needs sixty percent vertical overlap`() {
        // 100 px tall line: 59 px of overlap is out, 60 is in.
        val l = line("x", 0f, 0f, 30f, 100f, floatArrayOf(0.5f))
        val area = PixelRect(0, 0, 200, 200)
        val fiftyNine = PixelRect(0, 0, 200, 59)
        val sixty = PixelRect(0, 0, 200, 61)
        assertEquals(0, TextGeometry.inside(listOf(l), area, fiftyNine).size)
        assertEquals(1, TextGeometry.inside(listOf(l), area, sixty).size)
    }

    @Test fun `a selection whose top cuts through a line excludes it`() {
        // The phone check's case: the box top runs through the middle of one 40 px line.
        val l = line("Search Settings", 0f, 0f, 200f, 40f, FloatArray(15) { (it + 0.5f) / 15f })
        val area = PixelRect(0, 0, 400, 400)
        val throughMiddle = PixelRect(0, 20, 400, 400)
        assertEquals(0, TextGeometry.inside(listOf(l), area, throughMiddle).size)
    }

    @Test fun `inside maps a line from the crop back to the frame before clipping`() {
        val l = line("abcd", 0f, 0f, 100f, 20f, floatArrayOf(0.1f, 0.3f, 0.5f, 0.7f))
        val cut = TextGeometry.inside(listOf(l), PixelRect(100, 0, 200, 20), PixelRect(130, 0, 180, 20))
        assertEquals("bcd", cut.single().text)
    }

    @Test fun `translatable skips the status bar, digit-only and low-confidence lines`() {
        val status = line("Status", 0f, 0f, 50f, 10f, floatArrayOf())
        val digits = line("1234", 0f, 30f, 50f, 40f, floatArrayOf())
        val weak = line("word", 0f, 60f, 50f, 70f, floatArrayOf()).let { TextLine(it.text, it.quad, 0.3f, it.charPos) }
        val good = line("word", 0f, 90f, 50f, 100f, floatArrayOf())
        val kept = TextGeometry.translatable(listOf(status, digits, weak, good), 20)
        assertEquals(listOf(good), kept)
    }

    @Test fun `half averages a two by two block`() {
        val img = ArgbImage(4, 2, intArrayOf(
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(),
            0xFF000000.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt(),
        ))
        val half = TextGeometry.half(img)
        assertEquals(2, half.width); assertEquals(1, half.height)
        assertEquals(0xFF3F3F3F.toInt(), half.pixels[0])
        assertEquals(0xFF000000.toInt(), half.pixels[1])
    }

    @Test fun `half drops an odd trailing row and column`() {
        val img = ArgbImage(3, 3, IntArray(9) { 0xFF102030.toInt() })
        val half = TextGeometry.half(img)
        assertEquals(1, half.width); assertEquals(1, half.height)
        assert(abs((half.pixels[0] shr 16 and 255) - 0x10) <= 1)
    }
}
