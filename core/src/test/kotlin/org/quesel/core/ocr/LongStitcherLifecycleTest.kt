package org.quesel.core.ocr

import org.junit.Assert.assertThrows
import org.junit.Test

/** The stitcher is one-shot: finishing ends it and later calls fail loudly instead of silently. */
class LongStitcherLifecycleTest {
    private fun frame(): ArgbImage = ArgbImage(8, 8, IntArray(64) { it })

    @Test
    fun resultIsOneShot() {
        val stitcher = LongShot.stitch()
        stitcher.add(frame())
        stitcher.result()
        assertThrows(IllegalStateException::class.java) { stitcher.result() }
    }

    @Test
    fun aFinishedStitcherRejectsMoreFrames() {
        val stitcher = LongShot.stitch()
        stitcher.add(frame())
        stitcher.result()
        assertThrows(IllegalStateException::class.java) { stitcher.add(frame()) }
    }

    @Test
    fun addAfterFinishRawThrowsInsteadOfFailingInMatching() {
        val stitcher = LongShot.stitch()
        stitcher.add(frame())
        stitcher.finishRaw()
        assertThrows(IllegalStateException::class.java) { stitcher.add(frame()) }
    }

    @Test
    fun finishingTwiceThrows() {
        val stitcher = LongShot.stitch()
        stitcher.add(frame())
        stitcher.finishBands()
        assertThrows(IllegalStateException::class.java) { stitcher.finishRaw() }
    }
}
