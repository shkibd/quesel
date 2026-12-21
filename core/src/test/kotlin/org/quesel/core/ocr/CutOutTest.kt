package org.quesel.core.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CutOutTest {
    private val white = 0xFFFFFFFF.toInt()
    /** Every pixel has its own value: its index. */
    private val img = ArgbImage(6, 5, IntArray(30) { it })

    @Test fun keepsThePixelsWhoseCentreIsInsideTheLoop() {
        val cut = cutOut(img, Region(0, 0, 6, 5), floatArrayOf(1f, 1f, 4f, 1f, 4f, 3f, 1f, 3f))
        for (y in 0 until 5) for (x in 0 until 6) {
            val inside = x in 1..3 && y in 1..2
            assertEquals("$x,$y", if (inside) y * 6 + x else white, cut.pixels[y * 6 + x])
        }
    }

    @Test fun theDirectionOfTheLoopDoesNotMatter() {
        val loop = floatArrayOf(0f, 0f, 6f, 0f, 3f, 5f)
        val back = floatArrayOf(3f, 5f, 6f, 0f, 0f, 0f)
        val all = Region(0, 0, 6, 5)
        assertArrayEquals(cutOut(img, all, loop).pixels, cutOut(img, all, back).pixels)
    }

    @Test fun aConcaveLoopLeavesItsNotchWhite() {
        // A "U": the middle of the top is outside.
        val cut = cutOut(img, Region(0, 0, 6, 5), floatArrayOf(0f, 0f, 2f, 0f, 2f, 3f, 4f, 3f, 4f, 0f, 6f, 0f, 6f, 5f, 0f, 5f))
        assertEquals(listOf(0, 1, white, white, 4, 5), cut.pixels.take(6))
        assertEquals((24..29).toList(), cut.pixels.drop(24))
    }

    @Test fun theLoopMayReachOutsideTheRegion() {
        val cut = cutOut(img, Region(2, 1, 2, 2), floatArrayOf(-9f, -9f, 3f, -9f, 3f, 99f, -9f, 99f))
        assertArrayEquals(intArrayOf(8, white, 14, white), cut.pixels)
    }

    @Test fun withoutALoopTheRegionIsOnlyCropped() {
        assertArrayEquals(intArrayOf(8, 9, 14, 15), cutOut(img, Region(2, 1, 2, 2), null).pixels)
    }

    @Test fun aRegionOutsideTheImageIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { cutOut(img, Region(4, 0, 3, 5), floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f)) }
    }
}
