package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PicoDetTest {
    private fun cls(anchor: Int, label: Int, score: Float): FloatArray {
        val a = FloatArray(1600 * 80)
        a[anchor * 80 + label] = score
        return a
    }

    @Test
    fun decodesOneAnchor() {
        val cls = cls(410, 5, 0.9f)          // row 10, col 10, stride 8 -> centre (84, 84)
        val dis = FloatArray(1600 * 32)      // all bins equal -> mean 3.5 * stride on every side
        val det = PicoDet.decode(cls, intArrayOf(1600, 80), dis, intArrayOf(1600, 32), 8,
            0f, 0f, 1f, 1f, 320, 320, 0.3f)
        assertEquals(1, det.size)
        val b = det[0].box
        assertEquals(56f, b.left, 0.01f)
        assertEquals(56f, b.top, 0.01f)
        assertEquals(112f, b.right, 0.01f)
        assertEquals(112f, b.bottom, 0.01f)
        assertEquals(5, det[0].label)
    }

    @Test
    fun choosesSmallestBoxUnderTheTap() {
        val small = PicoDet.Detection(Box(80f, 80f, 120f, 120f), 0.6f, 1)
        val large = PicoDet.Detection(Box(20f, 20f, 200f, 200f), 0.9f, 2)
        val chosen = PicoDet.choose(listOf(large, small), 100f, 100f, 320, 320)
        assertEquals(small, chosen)
    }

    @Test
    fun ignoresBoxesThatDoNotContainTheTap() {
        val off = PicoDet.Detection(Box(200f, 200f, 260f, 260f), 0.9f, 1)
        assertNull(PicoDet.choose(listOf(off), 50f, 50f, 320, 320))
    }

    @Test
    fun nmsKeepsOneBoxPerObjectAndDifferentClasses() {
        val a = PicoDet.Detection(Box(10f, 10f, 60f, 60f), 0.9f, 3)
        val b = PicoDet.Detection(Box(12f, 12f, 58f, 58f), 0.8f, 3)
        val c = PicoDet.Detection(Box(11f, 11f, 59f, 59f), 0.7f, 4)
        val kept = PicoDet.nms(listOf(a, b, c), 0.45f)
        assertEquals(2, kept.size)
        assertTrue(kept.any { it.label == 3 && it.score == 0.9f })
        assertTrue(kept.any { it.label == 4 })
    }
}
