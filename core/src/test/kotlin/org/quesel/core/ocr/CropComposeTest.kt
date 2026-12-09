package org.quesel.core.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CropComposeTest {
    private fun image(w: Int, h: Int, color: Int) = ArgbImage(w, h, IntArray(w * h) { color })

    @Test
    fun twoCropsGoSideBySideInOneRow() {
        val red = image(100, 50, 0xFFFF0000.toInt())
        val blue = image(100, 50, 0xFF0000FF.toInt())
        val out = composeCrops(listOf(red, blue), maxSide = 1000, gap = 10)
        assertEquals(210, out.width)
        assertEquals(50, out.height)
        assertEquals(0xFFFF0000.toInt(), out.pixels[0])
        assertEquals(0xFFFFFFFF.toInt(), out.pixels[105]) // the gap is white
        assertEquals(0xFF0000FF.toInt(), out.pixels[110])
    }

    @Test
    fun moreThanTwoCropsMakeATwoColumnGrid() {
        val parts = listOf(
            image(100, 100, 0xFFFF0000.toInt()),
            image(100, 100, 0xFF00FF00.toInt()),
            image(100, 100, 0xFF0000FF.toInt()),
        )
        val out = composeCrops(parts, maxSide = 1000, gap = 10)
        assertEquals(210, out.width)
        assertEquals(210, out.height)
        // The third crop is centred under the first row.
        assertEquals(0xFFFF0000.toInt(), out.pixels[0])
        assertEquals(0xFF00FF00.toInt(), out.pixels[110])
        assertEquals(0xFF0000FF.toInt(), out.pixels[110 * 210 + 55])
        assertEquals(0xFFFFFFFF.toInt(), out.pixels[105 * 210 + 55])
    }

    @Test
    fun aSingleCropIsShrunkToTheLimit() {
        val out = composeCrops(listOf(image(4000, 2000, 0xFF123456.toInt())), maxSide = 1000, gap = 8)
        assertEquals(1000, out.width)
        assertEquals(500, out.height)
        assertEquals(0xFF123456.toInt(), out.pixels[0])
    }

    @Test
    fun aRowStaysWithinTheUploadLimit() {
        val parts = listOf(image(1000, 500, 0xFF111111.toInt()), image(1000, 500, 0xFF222222.toInt()))
        val out = composeCrops(parts, maxSide = 500, gap = 10)
        assertTrue(out.width <= 500)
        assertTrue(out.height <= 500)
        assertEquals(122, out.height) // both crops are scaled to the row limit
        assertEquals(500, out.width)
    }

    @Test
    fun aSmallCropIsNotEnlargedToMatchALargerOne() {
        val small = image(200, 200, 0xFFFF0000.toInt())
        val big = image(800, 800, 0xFF0000FF.toInt())
        val out = composeCrops(listOf(small, big), maxSide = 1024, gap = 8)
        assertEquals(1008, out.width)
        assertEquals(800, out.height)
        // The small crop stays 200x200 and is centred vertically; the rest of its column is padding.
        assertEquals(0xFFFFFFFF.toInt(), out.pixels[10 * 1008 + 10])
        assertEquals(0xFFFF0000.toInt(), out.pixels[310 * 1008 + 10])
        assertEquals(0xFF0000FF.toInt(), out.pixels[10 * 1008 + 218])
    }

    @Test
    fun aspectRatiosAreKept() {
        val tall = image(100, 400, 0xFFAA0000.toInt())
        val wide = image(100, 100, 0xFF0000AA.toInt())
        val out = composeCrops(listOf(tall, wide), maxSide = 1000, gap = 0)
        // Nothing is scaled: the crops keep their own sizes side by side.
        assertEquals(200, out.width)
        assertEquals(400, out.height)
        assertEquals(0xFFAA0000.toInt(), out.pixels[0])
        assertEquals(0xFF0000AA.toInt(), out.pixels[200 * 200 + 100])
    }

    @Test
    fun aSingleFullImageIsReturnedWithoutACopy() {
        val src = ArgbImage(120, 80, IntArray(120 * 80) { it })
        assertSame(src, composeCrops(listOf(src), maxSide = 1000, gap = 8))
        assertSame(src, composeRegions(src, listOf(Region(0, 0, 120, 80)), maxSide = 1000, gap = 8))
        // Scaling or cropping makes an independent image.
        assertNotSame(src, composeCrops(listOf(src), maxSide = 100, gap = 8))
        assertNotSame(src, composeRegions(src, listOf(Region(10, 0, 100, 80)), maxSide = 1000, gap = 8))
    }

    @Test
    fun regionsOfOneImageComposeLikeTheirCrops() {
        val w = 300; val h = 200
        val src = ArgbImage(w, h, IntArray(w * h) { it * 2654435761.toInt() })
        val regions = listOf(Region(10, 20, 120, 80), Region(150, 0, 140, 190), Region(0, 100, 300, 100))
        fun crop(r: Region): ArgbImage {
            val px = IntArray(r.width * r.height)
            for (y in 0 until r.height) System.arraycopy(src.pixels, (r.top + y) * w + r.left, px, y * r.width, r.width)
            return ArgbImage(r.width, r.height, px)
        }
        for (max in listOf(1000, 256, 97)) {
            val a = composeCrops(regions.map(::crop), max, 4)
            val b = composeRegions(src, regions, max, 4)
            assertEquals(a.width, b.width); assertEquals(a.height, b.height)
            assertArrayEquals(a.pixels, b.pixels)
        }
        val one = composeRegions(src, listOf(Region(10, 20, 120, 80)), 1000, 4)
        assertArrayEquals(crop(Region(10, 20, 120, 80)).pixels, one.pixels)
    }
}
