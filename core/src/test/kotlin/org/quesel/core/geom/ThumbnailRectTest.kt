package org.quesel.core.geom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.quesel.core.ocr.PixelRect

class ThumbnailRectTest {
    @Test
    fun aDetectionInsideTheFrameIsUnchanged() {
        assertEquals(PixelRect(10, 20, 30, 40), thumbnailRect(10f, 20f, 30f, 40f, 100, 100))
    }

    @Test
    fun aFractionalDetectionKeepsEveryCoveredPixel() {
        assertEquals(PixelRect(10, 20, 31, 41), thumbnailRect(10.4f, 20.2f, 30.6f, 40.9f, 100, 100))
    }

    @Test
    fun aDetectionAtTheFrameCornerIsClipped() {
        assertEquals(PixelRect(0, 0, 20, 21), thumbnailRect(-5f, -6f, 20f, 21f, 100, 100))
    }

    @Test
    fun aDetectionAcrossAnEdgeIsClipped() {
        assertEquals(PixelRect(90, 10, 100, 40), thumbnailRect(90f, 10f, 130f, 40f, 100, 100))
        assertEquals(PixelRect(90, 600, 100, 620), thumbnailRect(90f, 600f, 130f, 620f, 100, 700))
    }

    @Test
    fun theWholeFrameIsKept() {
        assertEquals(PixelRect(0, 0, 100, 200), thumbnailRect(0f, 0f, 100f, 200f, 100, 200))
    }

    @Test
    fun aDetectionOutsideTheFrameHasNoThumbnail() {
        assertNull(thumbnailRect(150f, 10f, 170f, 40f, 100, 100))
        assertNull(thumbnailRect(-50f, 10f, -10f, 40f, 100, 100))
        assertNull(thumbnailRect(10f, 150f, 40f, 170f, 100, 100))
    }

    @Test
    fun anEmptyOrInvertedDetectionHasNoThumbnail() {
        assertNull(thumbnailRect(50f, 50f, 50f, 60f, 100, 100))
        assertNull(thumbnailRect(50f, 60f, 40f, 70f, 100, 100))
        assertNull(thumbnailRect(10f, 10f, 20f, 20f, 0, 100))
        assertNull(thumbnailRect(10f, 10f, 20f, 20f, 100, 0))
    }
}
