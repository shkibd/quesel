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
        assertEquals(batch.height, checkNotNull(streamed).height)
        assertRows(streamed, 0, batch, 0, batch.height)
    }

    @Test
    fun rawResultHasTheSameRowsWithoutTheCopy() {
        val base = page(64, 600)
        val frames = listOf(cut(base, 0, 300), cut(base, 210, 300), cut(base, 300, 300))
        val batch = LongShot.stitch(frames)
        val stitcher = LongShot.stitch()
        frames.forEach { stitcher.add(it) }
        val raw = checkNotNull(stitcher.finishRaw())
        assertEquals(batch.width, raw.width)
        assertEquals(batch.height, raw.height)
        assertTrue(raw.pixels.size >= raw.width * raw.height)
        assertRows(ArgbImage(raw.width, raw.height, raw.pixels.copyOf(raw.width * raw.height)), 0, batch, 0, batch.height)
    }

    @Test
    fun finishedBandsHoldTheSameRowsInSeveralBands() {
        val base = page(64, 600)
        val frames = listOf(cut(base, 0, 300), cut(base, 210, 300), cut(base, 300, 300))
        val batch = LongShot.stitch(frames)
        val stitcher = LongShot.stitch(); frames.forEach { stitcher.add(it) }
        val bands = checkNotNull(stitcher.finishBands())
        assertEquals(batch.width, bands.width); assertEquals(batch.height, bands.height)
        assertTrue("300+ rows must span more than one band", bands.bands.size > 1)
        val joined = IntArray(bands.width * bands.height); var offset = 0
        for (i in bands.bands.indices) {
            val band = checkNotNull(bands.bands[i])
            val rows = minOf(bands.bandRows, bands.height - offset / bands.width, band.size / bands.width)
            System.arraycopy(band, 0, joined, offset, rows * bands.width)
            offset += rows * bands.width
        }
        assertEquals(bands.width * bands.height, offset)
        assertArrayEquals(batch.pixels, joined)
    }

    @Test
    fun rawResultOfOneFrameIsThatFrame() {
        val frame = cut(page(64, 600), 0, 300)
        val stitcher = LongShot.stitch()
        stitcher.add(frame)
        val raw = checkNotNull(stitcher.finishRaw())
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
        assertEquals(400, checkNotNull(stitcher.result()).height)
    }
    @Test
    fun upwardFramesAreStitchedTopToBottom() {
        val base = page(64, 600)
        // Captured from the bottom of the page towards the top: the content moves down.
        val frames = listOf(cut(base, 300, 300), cut(base, 90, 300), cut(base, 0, 300))
        val stitcher = LongShot.stitch(upward = true)
        val steps = frames.map { stitcher.add(it) }
        assertEquals(listOf(0, 210, 90), steps.map { it.offset })
        val stitched = checkNotNull(stitcher.result())
        assertEquals(600, stitched.height)
        assertRows(stitched, 0, base, 0, 600)
    }

    @Test
    fun upwardStitchKeepsTheTopBarOfTheLastFrameAndTheBottomBarOfTheFirst() {
        val base = page(64, 800)
        val header = strip(40, 64, 0xff102030.toInt())
        val footer = strip(40, 64, 0xff302010.toInt())
        fun screen(top: Int) = band(band(header, cut(base, top, 220)), footer)
        val frames = listOf(screen(300), screen(150), screen(0))
        val up = checkNotNull(LongShot.stitch(upward = true).also { s -> frames.forEach { s.add(it) } }.result())
        val expected = band(band(header, cut(base, 0, 520)), footer)
        assertEquals(expected.height, up.height)
        assertRows(up, 0, expected, 0, expected.height)
        // The same screens captured downward give the same picture.
        val down = LongShot.stitch(frames.reversed())
        assertArrayEquals(down.pixels, up.pixels)
    }

    @Test
    fun upwardRawResultIsInScreenOrder() {
        val base = page(64, 500)
        val s = LongShot.stitch(upward = true)
        s.add(cut(base, 200, 300)); s.add(cut(base, 0, 300))
        val raw = checkNotNull(s.finishRaw())
        assertEquals(500, raw.height)
        assertRows(ArgbImage(raw.width, raw.height, raw.pixels.copyOf(raw.width * raw.height)), 0, base, 0, 500)
    }

    @Test
    fun withoutJumpsAFrameWithNoOverlapIsLeftOut() {
        val first = page(64, 300, phase = 0)
        val other = page(64, 300, phase = 37)
        for (upward in listOf(false, true)) {
            val s = LongShot.stitch(upward = upward, jumps = false)
            s.add(first)
            val step = s.add(other)
            assertEquals(-1, step.offset)
            assertEquals(0, step.added)
            assertEquals(1, s.frameCount)
            assertArrayEquals(first.pixels, checkNotNull(s.result()).pixels)
        }
    }
    /** A status bar whose clock changed between the frames: [tick] alters a few of its pixels. */
    private fun statusBar(width: Int, tick: Int): ArgbImage {
        val bar = strip(24, width, 0xff101010.toInt())
        for (y in 8 until 16) for (x in 40 until 48) bar.pixels[y * width + x] = 0xff000000.toInt() or (tick * 40)
        return bar
    }

    @Test
    fun systemBarsAreFixedEvenWhenTheirClockChanges() {
        val base = page(64, 800)
        val toolbar = strip(30, 64, 0xff203040.toInt())
        val nav = strip(16, 64, 0xff050505.toInt())
        fun screen(tick: Int, top: Int) = band(band(band(statusBar(64, tick), toolbar), cut(base, top, 250)), nav)
        val first = screen(tick = 1, top = 0)
        val second = screen(tick = 2, top = 120)
        // Without the bars the changed clock row ends the fixed header at once.
        val m = LongShot.match(first, second, top = 24, bottom = 16)
        assertEquals(120, m.offset)
        assertEquals(54, m.header)
        assertEquals(16, m.footer)
        val s = LongShot.stitch(top = 24, bottom = 16)
        s.add(first); s.add(second)
        val out = checkNotNull(s.result())
        val expected = band(band(band(statusBar(64, 1), toolbar), cut(base, 0, 370)), nav)
        assertEquals(expected.height, out.height)
        assertRows(out, 0, expected, 0, expected.height)
    }

    @Test
    fun framesThatDifferOnlyInTheSystemBarsAreIdentical() {
        val base = page(64, 400)
        val nav = strip(16, 64, 0xff050505.toInt())
        val a = band(band(statusBar(64, 1), cut(base, 0, 200)), nav)
        val b = band(band(statusBar(64, 2), cut(base, 0, 200)), nav)
        assertEquals(0, LongShot.match(a, b, top = 24, bottom = 16).offset)
        val up = LongShot.stitch(upward = true, top = 24, bottom = 16)
        up.add(a)
        assertEquals(0, up.add(b).offset)
    }

    @Test
    fun upwardStitchUsesTheBarsTheRightWayRound() {
        val base = page(64, 800)
        val nav = strip(16, 64, 0xff050505.toInt())
        fun screen(tick: Int, top: Int) = band(band(statusBar(64, tick), cut(base, top, 260)), nav)
        val frames = listOf(screen(1, 300), screen(2, 150), screen(3, 0))
        val s = LongShot.stitch(upward = true, top = 24, bottom = 16)
        frames.forEach { s.add(it) }
        val out = checkNotNull(s.result())
        // The top bar comes from the last (topmost) frame, the bottom bar from the first.
        val expected = band(band(statusBar(64, 3), cut(base, 0, 560)), nav)
        assertEquals(expected.height, out.height)
        assertRows(out, 0, expected, 0, expected.height)
    }
}
