package org.quesel.core.geom

import org.junit.Assert.assertEquals
import org.junit.Test

class SamplerTest {
    @Test
    fun weightsSamplePixelCentres() {
        // 4 -> 2: destination pixels sample source positions 0.5 and 2.5.
        val weights = Weights(4, 2)
        assertEquals(listOf(0, 2), weights.low.toList())
        assertEquals(listOf(1, 3), weights.high.toList())
        assertEquals(listOf(0.5f, 0.5f), weights.weight.toList())
    }

    @Test
    fun weightsClampToTheFirstAndLastPixel() {
        // 2 -> 4: positions -0.25, 0.25, 0.75, 1.25 clamp to the ends.
        val weights = Weights(2, 4)
        assertEquals(listOf(0, 0, 0, 1), weights.low.toList())
        assertEquals(listOf(1, 1, 1, 1), weights.high.toList())
        assertEquals(listOf(0f, 0.25f, 0.75f, 0f), weights.weight.toList())
    }

    @Test
    fun bilinearBlendsACheckerboardAtHalfPixels() {
        // Top row 0, 255; bottom row 255, 0, sampled in the middle.
        val v = bilinear(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0, 0.5f, 0.5f)
        assertEquals(127.5f, v, 1e-4f)
    }

    @Test
    fun bilinearReadsEachChannel() {
        val pixel = 0x80123456.toInt()
        assertEquals(0x12, bilinear(pixel, pixel, pixel, pixel, 16, 0f, 0f).toInt())
        assertEquals(0x34, bilinear(pixel, pixel, pixel, pixel, 8, 0f, 0f).toInt())
        assertEquals(0x56, bilinear(pixel, pixel, pixel, pixel, 0, 0f, 0f).toInt())
    }
}
