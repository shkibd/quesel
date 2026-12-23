package org.quesel.core.vision

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage

class YoloeTest {
    private val shapes = 32

    @Test
    fun thePictureIsTheScreenSquashedWithColoursFromZeroToOne() {
        val t = Yoloe.tensor(ArgbImage(1080, 2400, IntArray(1080 * 2400) { if (it / 1080 < 1200) 0xFFFF0000.toInt() else 0xFF000033.toInt() }))
        val plane = Yoloe.WIDTH * Yoloe.HEIGHT
        assertEquals(3 * plane, t.size)
        assertEquals(1f, t[0], 1e-6f); assertEquals(0f, t[plane - 1], 1e-6f)
        assertEquals(0f, t[2 * plane], 1e-6f); assertEquals(0.2f, t[3 * plane - 1], 1e-6f)
    }

    @Test
    fun aPlaceSaysHowFarItsSidesAre() {
        // Level 1 has 18 x 40 places of 16 input pixels, which are 4 grid cells.
        val n = 18 * 40
        val at = 10 * 18 + 5
        val sure = FloatArray(n) { if (it == at) 2f else -9f }
        val boxes = FloatArray(4 * n) { floatArrayOf(1f, 2f, 3f, 4f)[it / n] }
        val found = Yoloe.places(1, boxes, sure, FloatArray(shapes * n) { (it / n).toFloat() }, FloatArray(Yoloe.NAME * n) { (it / n).toFloat() }).single()
        assertEquals(Box((5.5f - 1) * 4, (10.5f - 2) * 4, (5.5f + 3) * 4, (10.5f + 4) * 4), found.box)
        assertEquals(2f, found.sure)
        assertArrayEquals(FloatArray(shapes) { it.toFloat() }, found.shape, 0f)
        assertArrayEquals(FloatArray(Yoloe.NAME) { it.toFloat() }, found.name, 0f)
    }

    private fun named(box: Box, thing: Float, scenery: Float = -9f) =
        Yoloe.Named(Yoloe.Place(box, 1f, FloatArray(shapes) { if (it == 0) 1f else 0f }, FloatArray(0)), thing, -9f, scenery)

    @Test
    fun oneThingSeenTwiceIsOneFindAndANamelessOneIsNone() {
        val finds = Yoloe.distinct(listOf(
            named(Box(10f, 10f, 30f, 30f), 1f), named(Box(10f, 10f, 30.5f, 30f), 3f),
            named(Box(40f, 40f, 60f, 60f), -9f, scenery = 0f), named(Box(5f, 5f, 9f, 9f), -4f)))
        assertEquals("the surer of the two alike, then the scenery", listOf(3f, 0f), finds.map { it.best })
    }

    @Test
    fun aMaskEndsAtItsBox() {
        val plane = Yoloe.GRID_W * Yoloe.GRID_H
        val everywhere = FloatArray(shapes * plane) { if (it < plane) 5f else 100f }
        val box = Box(10.25f, 20f, 30f, 50.5f)
        val mask = Yoloe.mask(named(box, 1f).place, everywhere)
        val line = MaskOutline.toFrame(checkNotNull(MaskOutline.trace(mask, Yoloe.GRID_W, Yoloe.GRID_H)), Yoloe.GRID_W, Yoloe.GRID_H, Yoloe.GRID_W, Yoloe.GRID_H)
        val b = ObjectOutline(line, 0f).box
        for ((want, got) in listOf(box.left to b.left, box.top to b.top, box.right to b.right, box.bottom to b.bottom)) assertEquals(want, got, 0.15f)
    }

    @Test
    fun aBoxBeyondTheScreenIsCutThere() {
        val mask = Yoloe.mask(named(Box(-20f, -5f, 200f, 400f), 1f).place, FloatArray(shapes * Yoloe.GRID_W * Yoloe.GRID_H) { 1f })
        assertTrue(mask.all { it > 0f })
    }
}
