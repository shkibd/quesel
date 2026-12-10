package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The detector's BFS packs (x, y) in one Int; widths above 16 bits must still decode. */
class DetPostWideMapTest {
    @Test
    fun aProbabilityMapWiderThan16BitsIsStillRead() {
        val probW = 70_000
        val probH = 10
        val map = FloatArray(probW * probH)
        // A 12x4 block far past the 16-bit boundary.
        for (y in 2..5) for (x in 65_500..65_511) map[y * probW + x] = 0.9f
        val detector = PaddleDetector(OcrNet { _, _ -> map to intArrayOf(1, probH, probW) }, DetPost(0.35f, 0.6, 1.5))
        val image = ArgbImage(200, 200, IntArray(200 * 200) { 0xFF808080.toInt() })
        val quads = detector.detect(image)
        assertEquals(1, quads.size)
        val b = quads[0].bounds()
        // x 65 500 of 70 000 over a 200 px image: near the right edge, not wrapped to the left.
        assertTrue("left ${b[0]}", b[0] > 180f)
        assertTrue("right ${b[2]}", b[2] <= 200f)
    }
}
