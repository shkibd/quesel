package org.quesel.core.vision

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage

class RegionFinderTest {
    private fun image(w: Int, h: Int, color: Int) = ArgbImage(w, h, IntArray(w * h) { color })

    private fun fill(img: ArgbImage, l: Int, t: Int, r: Int, b: Int, color: Int) {
        for (y in t until b) for (x in l until r) img.pixels[y * img.width + x] = color
    }

    @Test
    fun findsTheCardAroundTheTap() {
        val img = image(800, 800, 0xFF303030.toInt())
        fill(img, 100, 100, 700, 700, 0xFFFFFFFF.toInt())
        fill(img, 200, 200, 600, 600, 0xFF2255AA.toInt())
        val box = RegionFinder.find(img, 400f, 400f)
        assertNotNull(box)
        // The photo inside the card is the nearest strong rectangle.
        assertTrue(checkNotNull(box).contains(400f, 400f))
        assertTrue(box.iou(Box(200f, 200f, 600f, 600f)) > 0.8f || box.iou(Box(100f, 100f, 700f, 700f)) > 0.8f)
    }

    @Test
    fun findsNothingOnAFlatScreen() {
        val img = image(800, 800, 0xFFF4F4F6.toInt())
        assertNull(RegionFinder.find(img, 400f, 400f))
    }

    @Test
    fun ignoresShortTextLikeEdges() {
        val img = image(800, 800, 0xFFF4F4F6.toInt())
        for (y in 100 until 700 step 40) fill(img, 120, y, 680, y + 12, 0xFF202020.toInt())
        // Horizontal bars are real edges, but there is no long vertical border on both sides.
        assertNull(RegionFinder.find(img, 400f, 400f))
    }
}
