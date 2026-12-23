package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import kotlin.random.Random

class PhotoMapTest {
    private val r = Random(3)
    /** Plain grey with a noisy picture in rows 300 to 699. */
    private val map = PhotoMap.of(ArgbImage(448, 1024, IntArray(448 * 1024) {
        if (it / 448 in 300 until 700) (0xFF shl 24) or r.nextInt(0xFFFFFF) else 0xFFEEEEEE.toInt()
    }))

    private fun box(l: Int, t: Int, rt: Int, b: Int) = checkNotNull(ObjectMask.of(
        FloatArray(Yoloe.GRID_W * Yoloe.GRID_H) { i ->
            if (i % Yoloe.GRID_W in l until rt && i / Yoloe.GRID_W in t until b) 1f else -1f
        }, Yoloe.GRID_W, Yoloe.GRID_H))

    @Test
    fun tellsAPictureFromPlainInterface() {
        assertTrue(map.any)
        assertTrue(map.pictureAt(0.5f, 0.5f)); assertFalse(map.pictureAt(0.5f, 0.1f)); assertFalse(map.pictureAt(0.5f, 0.85f))
        assertFalse(PhotoMap.of(ArgbImage(448, 1024, IntArray(448 * 1024) { -1 })).any)
    }

    @Test
    fun busyShareFollowsTheCells() {
        assertEquals(1f, map.busyShare(box(25, 60, 45, 90)), 0.02f)
        assertEquals(0f, map.busyShare(box(25, 5, 45, 25)), 0f)
    }
}
