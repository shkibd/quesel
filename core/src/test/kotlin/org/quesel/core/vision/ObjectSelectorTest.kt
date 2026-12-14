package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage

class ObjectSelectorTest {
    private val img = ArgbImage(100, 100, IntArray(100 * 100) { 0xFFF0F0F0.toInt() })

    private fun detector(box: Box) = object : BoxDetector {
        override fun detect(img: ArgbImage, tapX: Float, tapY: Float, cropSide: Int, scoreThreshold: Float) =
            PicoDet.Detection(box, 0.9f, 0)

        override fun detectAll(img: ArgbImage, scoreThreshold: Float) =
            listOf(PicoDet.Detection(box, 0.9f, 0))
    }

    @Test
    fun refinesALargeImageRegionToTheObjectInsideIt() {
        val region = Box(0f, 0f, 100f, 100f)
        val objectBox = Box(20f, 20f, 60f, 60f)
        assertEquals(objectBox, ObjectSelector(detector(objectBox)).select(img, 40f, 40f, region))
    }

    @Test
    fun keepsASmallImageRegion() {
        val region = Box(10f, 10f, 30f, 30f)
        val objectBox = Box(12f, 12f, 18f, 18f)
        assertEquals(region, ObjectSelector(detector(objectBox)).select(img, 20f, 20f, region))
    }

    @Test
    fun fallsBackToEdgesThenNothing() {
        assertNull(ObjectSelector(null).select(img, 50f, 50f))
    }
}
