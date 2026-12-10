package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.TurnedBox
import org.quesel.core.ocr.ArgbImage

class TextColorsTest {
    private val white = 0xFFFFFFFF.toInt()
    private val blue = 0xFF1A0DAB.toInt()
    private val red = 0xFFD93025.toInt()
    private val dark = 0xFF202124.toInt()

    /**
     * A 200 x 60 image of [page] with a [button] filling the block's box (unless null) and
     * vertical strokes of [ink], 2 px wide every 8 px, as letters would cover it, with a lighter
     * anti-aliased column beside each stroke.
     */
    private fun image(page: Int, button: Int?, ink: Int): Pair<ArgbImage, TurnedBox> {
        val w = 200; val h = 60
        val px = IntArray(w * h) { page }
        val left = 40; val top = 20; val right = 160; val bottom = 40
        for (y in top until bottom) for (x in left until right) {
            val ground = button ?: page
            px[y * w + x] = when ((x - left) % 8) { 0, 1 -> ink; 2 -> blend(ink, ground); else -> ground }
        }
        return ArgbImage(w, h, px) to TurnedBox((left + right) / 2f, (top + bottom) / 2f, (right - left).toFloat(), (bottom - top).toFloat(), 0f)
    }

    private fun blend(a: Int, b: Int): Int {
        fun ch(s: Int) = (((a shr s) and 0xff) + ((b shr s) and 0xff)) / 2
        return (0xff shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    @Test fun `a blue link on white keeps its blue`() {
        val (img, box) = image(white, null, blue)
        val c = TextColors.of(img, box)
        assertEquals(white, c.background)
        assertEquals(blue, c.ink)
    }

    @Test fun `white text on a red button is covered in red, not in the page colour around it`() {
        val (img, box) = image(white, red, white)
        val c = TextColors.of(img, box)
        assertEquals(red, c.background)
        assertEquals(white, c.ink)
    }

    @Test fun `light text on a dark page stays light`() {
        val grey = 0xFFE8EAED.toInt()
        val (img, box) = image(dark, null, grey)
        val c = TextColors.of(img, box)
        assertEquals(dark, c.background)
        assertEquals(grey, c.ink)
    }

    @Test fun `faint text gives way to readable ink`() {
        val faint = 0xFFF0F0F0.toInt()
        val (img, box) = image(white, null, faint)
        val c = TextColors.of(img, box)
        assertEquals(white, c.background)
        assertTrue(TextColors.contrast(c.ink, c.background) >= 3.0)
    }

    @Test fun `a block of one colour gets readable ink`() {
        val c = TextColors.split(List(20) { red }, List(100) { red })
        assertEquals(red, c.background)
        assertTrue(TextColors.contrast(c.ink, red) >= 3.0)
    }

    @Test fun `contrast is the WCAG ratio`() {
        assertEquals(21.0, TextColors.contrast(0xFF000000.toInt(), white), 1e-9)
        assertEquals(1.0, TextColors.contrast(red, red), 1e-9)
    }
}
