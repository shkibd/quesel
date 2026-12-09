package org.quesel.core.verify.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.LongShot

/** The one-shot stitcher contract added for finding 2, checked independently of its own tests. */
class LongShotLifecycleVerifyTest {
    private fun frame(): ArgbImage = ArgbImage(8, 8, IntArray(64) { it })

    @Test
    fun finishingWithResultEndsTheStitcher() {
        val stitcher = LongShot.stitch()
        stitcher.add(frame())
        stitcher.result()
        assertThrows(IllegalStateException::class.java) { stitcher.result() }
        assertThrows(IllegalStateException::class.java) { stitcher.finishRaw() }
        assertThrows(IllegalStateException::class.java) { stitcher.finishBands() }
        assertThrows(IllegalStateException::class.java) { stitcher.add(frame()) }
    }

    @Test
    fun finishingWithRawBandsEndsTheStitcher() {
        val stitcher = LongShot.stitch()
        val first = frame()
        stitcher.add(first)
        val raw = checkNotNull(stitcher.finishRaw())
        // A single frame is the frame's own array, as documented; nothing was copied.
        assertArrayEquals(first.pixels, raw.pixels)
        assertThrows(IllegalStateException::class.java) { stitcher.add(frame()) }
    }

    @Test
    fun aFinishedEmptyStitcherStillRejectsLaterCalls() {
        val stitcher = LongShot.stitch()
        assertNull(stitcher.result())
        assertThrows(IllegalStateException::class.java) { stitcher.add(frame()) }
        assertThrows(IllegalStateException::class.java) { stitcher.result() }
    }

    @Test
    fun aTwoFrameStitchStillProducesAnImage() {
        val top = ArgbImage(8, 40, IntArray(320) { 1 })
        val second = ArgbImage(8, 40, IntArray(320) { if (it < 160) 1 else 2 })
        val stitcher = LongShot.stitch()
        stitcher.add(top)
        stitcher.add(second)
        val image = checkNotNull(stitcher.result())
        assertTrue("width ${image.width} height ${image.height}", image.width == 8 && image.height >= 40)
        assertThrows(IllegalStateException::class.java) { stitcher.result() }
    }
}
