package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageBlockTest {
    private val block = ImageBlock(10f, 20f, 30f, 48f, 16f, 20f)

    @Test
    fun aMovedWindowPlacesTheSameImageBlockAtTheNewOffset() {
        val before = block.place(0f, 0f, 2f, 2f)
        val after = block.place(120f, 45f, 2f, 2f)
        assertEquals(before.left + 120f, after.left, 0f)
        assertEquals(before.top + 45f, after.top, 0f)
        assertEquals(before.right + 120f, after.right, 0f)
        assertEquals(before.bottom + 45f, after.bottom, 0f)
        // A move changes no size: the text metrics stay the same.
        assertEquals(before.lineH, after.lineH, 0f)
        assertEquals(before.pitch, after.pitch, 0f)
    }

    @Test
    fun imagePixelsScaleToScreenPixelsAndThenMoveIntoPlace() {
        val placed = block.place(dx = 4f, dy = 8f, sx = 2f, sy = 3f)
        assertEquals(24f, placed.left, 0f)
        assertEquals(68f, placed.top, 0f)
        assertEquals(64f, placed.right, 0f)
        assertEquals(152f, placed.bottom, 0f)
        assertEquals(48f, placed.lineH, 0f)
        assertEquals(60f, placed.pitch, 0f)
    }

    @Test
    fun theIdentityMappingKeepsTheImageGeometry() {
        assertEquals(block, block.place(0f, 0f, 1f, 1f))
    }

    @Test
    fun fractionsOfTheImagePlacesLikeThePixelBlock() {
        // 100x200 image cached as fractions, shown on a 200x400 screen at (5, 7): scale 2.
        val fractions = ImageBlock(10f / 100, 20f / 200, 30f / 100, 48f / 200, 16f / 200, 20f / 200)
        val expected = block.place(5f, 7f, 2f, 2f)
        val placed = fractions.place(5f, 7f, 200f, 400f)
        assertEquals(expected.left, placed.left, 0.001f)
        assertEquals(expected.top, placed.top, 0.001f)
        assertEquals(expected.right, placed.right, 0.001f)
        assertEquals(expected.bottom, placed.bottom, 0.001f)
        assertEquals(expected.lineH, placed.lineH, 0.001f)
        assertEquals(expected.pitch, placed.pitch, 0.001f)
    }

    @Test
    fun cachedFractionsFollowAMovedWindow() {
        val fractions = ImageBlock(0.1f, 0.1f, 0.3f, 0.24f, 0.08f, 0.1f)
        val before = fractions.place(0f, 0f, 200f, 400f)
        val after = fractions.place(80f, 30f, 200f, 400f)
        assertEquals(before.left + 80f, after.left, 0.001f)
        assertEquals(before.top + 30f, after.top, 0.001f)
    }
}
