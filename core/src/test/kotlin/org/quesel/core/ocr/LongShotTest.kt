package org.quesel.core.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LongShotTest {
    /** A long page with a text-like pattern; every row differs from its neighbours. */
    private fun page(width: Int, height: Int, phase: Int = 0): ArgbImage {
        val px = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val glyph = ((x + phase) / 5 + (y + phase) / 11) % 4 == 0
                val v = if (glyph) 25 else 230 - (y + phase * 13) % 80
                px[y * width + x] = (0xff shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        return ArgbImage(width, height, px)
    }

    /** Rows [top] until [top] + [height] of [src]. */
    private fun cut(src: ArgbImage, top: Int, height: Int): ArgbImage {
        val px = IntArray(src.width * height)
        for (y in 0 until height) System.arraycopy(src.pixels, (top + y) * src.width, px, y * src.width, src.width)
        return ArgbImage(src.width, height, px)
    }

    private fun strip(height: Int, width: Int, color: Int): ArgbImage =
        ArgbImage(width, height, IntArray(width * height) { color })

    private fun band(a: ArgbImage, b: ArgbImage): ArgbImage {
        val px = IntArray(a.width * (a.height + b.height))
        System.arraycopy(a.pixels, 0, px, 0, a.pixels.size)
        System.arraycopy(b.pixels, 0, px, a.pixels.size, b.pixels.size)
        return ArgbImage(a.width, a.height + b.height, px)
    }

    private fun assertRows(a: ArgbImage, aTop: Int, b: ArgbImage, bTop: Int, rows: Int) {
        for (y in 0 until rows) {
            val got = a.pixels.copyOfRange((aTop + y) * a.width, (aTop + y + 1) * a.width)
            val want = b.pixels.copyOfRange((bTop + y) * b.width, (bTop + y + 1) * b.width)
            assertArrayEquals("row $y", want, got)
        }
    }

    @Test
    fun scrolledTextFindsOffsetAndAppendsNewRows() {
        val base = page(64, 600)
        val first = cut(base, 0, 300)
        val second = cut(base, 210, 300) // scrolled up by 70 % of the frame
        val m = LongShot.match(first, second)
        assertEquals(210, m.offset)
        assertEquals(0, m.header)
        assertEquals(0, m.footer)
        val stitched = LongShot.stitch(listOf(first, second))
        assertEquals(64, stitched.width)
        assertEquals(510, stitched.height)
        assertRows(stitched, 0, base, 0, 510)
    }

    @Test
    fun fixedHeaderAndFooterAreKeptOnce() {
        val base = page(64, 800)
        val header = strip(40, 64, 0xff102030.toInt())
        val footer = strip(40, 64, 0xff302010.toInt())
        fun screen(top: Int) = band(band(header, cut(base, top, 220)), footer)
        val first = screen(0)
        val second = screen(100)
        val m = LongShot.match(first, second)
        assertEquals(100, m.offset)
        assertEquals(40, m.header)
        assertEquals(40, m.footer)
        val stitched = LongShot.stitch(listOf(first, second))
        val expected = band(band(header, cut(base, 0, 320)), footer)
        assertEquals(expected.height, stitched.height)
        assertRows(stitched, 0, expected, 0, expected.height)
    }

    @Test
    fun framesWithoutOverlapAreAppendedWhole() {
        val first = page(64, 300, phase = 0)
        val second = page(64, 300, phase = 97)
        assertEquals(-1, LongShot.match(first, second).offset)
        val stitched = LongShot.stitch(listOf(first, second))
        assertEquals(600, stitched.height)
        assertRows(stitched, 0, first, 0, 300)
        assertRows(stitched, 300, second, 0, 300)
    }

    @Test
    fun identicalFramesAddNothing() {
        val frame = page(64, 300)
        val m = LongShot.match(frame, frame)
        assertEquals(0, m.offset)
        val stitched = LongShot.stitch(listOf(frame, frame, frame))
        assertEquals(300, stitched.height)
        assertRows(stitched, 0, frame, 0, 300)
    }

    @Test
    fun streamingStitcherMatchesTheBatchForm() {
        val base = page(64, 600)
        val frames = listOf(cut(base, 0, 300), cut(base, 210, 300))
        val stitcher = LongShot.stitch()
        frames.forEach { stitcher.add(it) }
        val streamed = stitcher.result()
        val batch = LongShot.stitch(frames)
        assertEquals(batch.height, streamed!!.height)
        assertRows(streamed, 0, batch, 0, batch.height)
    }

    @Test
    fun rawResultHasTheSameRowsWithoutTheCopy() {
        val base = page(64, 600)
        val frames = listOf(cut(base, 0, 300), cut(base, 210, 300), cut(base, 300, 300))
        val batch = LongShot.stitch(frames)
        val stitcher = LongShot.stitch()
        frames.forEach { stitcher.add(it) }
        val raw = stitcher.finishRaw()!!
        assertEquals(batch.width, raw.width)
        assertEquals(batch.height, raw.height)
        assertTrue(raw.pixels.size >= raw.width * raw.height)
        assertRows(ArgbImage(raw.width, raw.height, raw.pixels.copyOf(raw.width * raw.height)), 0, batch, 0, batch.height)
    }

    @Test
    fun rawResultOfOneFrameIsThatFrame() {
        val frame = cut(page(64, 600), 0, 300)
        val stitcher = LongShot.stitch()
        stitcher.add(frame)
        val raw = stitcher.finishRaw()!!
        assertEquals(300, raw.height)
        assertTrue(raw.pixels === frame.pixels)
    }

    @Test
    fun stitcherStopsAtThePixelCap() {
        val base = page(64, 600)
        val stitcher = LongShot.Stitcher(maxPixels = 64 * 400)
        val first = stitcher.add(cut(base, 0, 300))
        assertEquals(true, first.first)
        val second = stitcher.add(cut(base, 210, 300))
        assertEquals(true, second.done)
        assertEquals(400, stitcher.result()!!.height)
    }
}
