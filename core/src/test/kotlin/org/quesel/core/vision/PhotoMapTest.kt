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
        FloatArray(EdgeTam.GRID_W * EdgeTam.GRID_H) { i ->
            if (i % EdgeTam.GRID_W in l until rt && i / EdgeTam.GRID_W in t until b) 1f else -1f
        }, EdgeTam.GRID_W, EdgeTam.GRID_H))

    @Test
    fun tellsAPictureFromPlainInterface() {
        assertTrue(map.pictureAt(56, 125)); assertFalse(map.pictureAt(56, 20)); assertFalse(map.pictureAt(56, 220))
    }

    @Test
    fun anObjectInsideThePictureHasNoRimAndABackgroundStripHasMuch() {
        assertEquals(0f, map.rimShare(box(40, 100, 70, 140)), 0f)
        assertTrue(map.rimShare(box(0, 75, 112, 100)) > 0.5f)
    }

    @Test
    fun busyShareFollowsTheCells() {
        assertEquals(1f, map.busyShare(box(40, 100, 70, 140)), 0.02f)
        assertEquals(0f, map.busyShare(box(40, 10, 70, 40)), 0f)
    }

    @Test
    fun theWallAndTheGroundOfAPictureAreItsBackdrop() {
        assertTrue("a wall in the top corners", map.isBackdrop(box(0, 75, 112, 100), 1f))
        assertTrue("one top corner is enough", map.isBackdrop(box(80, 75, 112, 110), 1f))
        assertTrue("round an object, over half the photo tall", map.isBackdrop(box(0, 100, 112, 175), 0.6f))
        assertTrue("ground from side to side", map.isBackdrop(box(0, 150, 112, 175), 1f))
    }

    @Test
    fun objectsAndPeopleCroppedByThePictureAreNotItsBackdrop() {
        assertFalse("inside", map.isBackdrop(box(40, 100, 70, 140), 1f))
        assertFalse("cropped by one side", map.isBackdrop(box(0, 100, 30, 150), 1f))
        assertFalse("a portrait standing on the lower edge", map.isBackdrop(box(0, 100, 112, 175), 1f))
        assertFalse("not in a picture at all", map.isBackdrop(box(40, 10, 70, 40), 1f))
    }

    @Test
    fun aNarrowMarginAroundThePictureDoesNotHideItsSides() {
        // 16 px (4 cells) of margin, as in most galleries: the closed picture reaches the screen edge, the photo does not.
        val inset = PhotoMap.of(ArgbImage(448, 1024, IntArray(448 * 1024) {
            if (it / 448 in 300 until 700 && it % 448 in 16 until 432) (0xFF shl 24) or r.nextInt(0xFFFFFF) else 0xFFEEEEEE.toInt()
        }))
        assertTrue("ground from side to side", inset.isBackdrop(box(5, 150, 107, 174), 1f))
        assertFalse("inside", inset.isBackdrop(box(40, 100, 70, 140), 1f))
    }
}
