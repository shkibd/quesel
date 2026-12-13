package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Test

class CloudCropTest {
    @Test
    fun `a crop within the limit keeps its pixels`() {
        assertEquals(1f, CloudCrop.backScale(1080, 1600), 0f)
        assertEquals(1f, CloudCrop.backScale(200, 60), 0f)
        assertEquals(1f, CloudCrop.backScale(800, 600), 0f)
    }

    @Test
    fun `a tall screen maps its answer back up`() {
        assertEquals(1.5f, CloudCrop.backScale(1080, 2400), 0f)
    }

    @Test
    fun `a landscape frame uses its longer side`() {
        assertEquals(1.5f, CloudCrop.backScale(2400, 1080), 0f)
    }

    @Test
    fun `a long page shrinks and maps back`() {
        assertEquals(7.5f, CloudCrop.backScale(1080, 12000), 0f)
    }

    @Test
    fun `a word box in the encoded image lands on the crop pixel`() {
        // 1080x2400 becomes 720x1600; a word at (300, 600) there is (450, 900) in the crop.
        val scale = CloudCrop.backScale(1080, 2400)
        assertEquals(450f, 300f * scale, 0.01f)
        assertEquals(900f, 600f * scale, 0.01f)
    }

    @Test
    fun `a degenerate size does not divide by zero`() {
        assertEquals(1f, CloudCrop.backScale(0, 0), 0f)
        assertEquals(1f, CloudCrop.backScale(-1, 100), 0f)
        assertEquals(1f, CloudCrop.backScale(100, 100, 0), 0f)
    }
}
