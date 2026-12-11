package org.quesel.core.verify.vision

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Fixtures
import org.quesel.core.vision.RegionFinder

/**
 * Review 3.4: the row-major vertical profile pass must sample the same rows and return the same
 * box as the old column-major pass. [OldRegionFinder] is the old object, copied unchanged.
 */
class RegionFinderEquivalenceTest {

    @Test
    fun seededImagesAndTapsMatchTheOldFinder() {
        val random = Random(20261211)
        var found = 0
        var checked = 0
        repeat(80) { round ->
            val (image, taps) = randomImage(random, round)
            for ((x, y) in taps) {
                val expected = OldRegionFinder.find(image, x, y)
                val actual = RegionFinder.find(image, x, y)
                assertEquals("image $round tap $x,$y", expected, actual)
                if (expected != null) found++
                checked++
            }
        }
        println("RegionFinder random: $checked taps, $found found a box, all identical")
        assertTrue("the random cases must exercise real boxes", found > 10)
        assertTrue("no random taps", checked > 100)
    }

    @Test
    fun fixtureScreenshotsMatchTheOldFinder() {
        assumeTrue("fixture images are missing", Fixtures.file("ocr/images/manifest.json").isFile)
        var checked = 0
        var found = 0
        var oldNanos = 0L
        var newNanos = 0L
        for (entry in Fixtures.loadManifest()) {
            val image = Fixtures.loadImage("ocr/images/${entry.image}")
            val taps = ArrayList<Pair<Float, Float>>()
            for (box in entry.lines) {
                taps.add(((box.box[0] + box.box[2]) / 2f) to ((box.box[1] + box.box[3]) / 2f))
            }
            for (i in 0..6) {
                for (j in 0..6) {
                    taps.add((i * image.width / 6f) to (j * image.height / 6f))
                }
            }
            for ((x, y) in taps) {
                val t0 = System.nanoTime()
                val expected = OldRegionFinder.find(image, x, y)
                oldNanos += System.nanoTime() - t0
                val t1 = System.nanoTime()
                val actual = RegionFinder.find(image, x, y)
                newNanos += System.nanoTime() - t1
                assertEquals("${entry.image} tap $x,$y", expected, actual)
                if (expected != null) found++
                checked++
            }
        }
        println("RegionFinder fixtures: $checked taps, $found found a box, old=${oldNanos / 1000}us new=${newNanos / 1000}us")
        assertTrue("no fixture taps", checked > 0)
    }

    @Test
    fun boxesOnAFlatScreenStillDoNotExist() {
        val image = ArgbImage(800, 800, IntArray(800 * 800) { 0xFFF4F4F6.toInt() })
        assertNull(RegionFinder.find(image, 400f, 400f))
        assertNull(OldRegionFinder.find(image, 400f, 400f))
    }

    /** A card-like image (two nested rectangles) or a random pattern, with seeded tap points. */
    private fun randomImage(random: Random, round: Int): Pair<ArgbImage, List<Pair<Float, Float>>> {
        val w = 200 + random.nextInt(600)
        val h = 200 + random.nextInt(600)
        val pixels = IntArray(w * h) { randomColor(random) }
        val image = ArgbImage(w, h, pixels)
        if (round % 3 != 2) {
            val left = 20 + random.nextInt(w / 4)
            val top = 20 + random.nextInt(h / 4)
            val right = w - 20 - random.nextInt(w / 4)
            val bottom = h - 20 - random.nextInt(h / 4)
            fill(image, left, top, right, bottom, randomColor(random))
            val inset = 10 + random.nextInt(30)
            fill(image, left + inset, top + inset, right - inset, bottom - inset, randomColor(random))
        } else {
            // Horizontal and vertical bands: mixed edges without an enclosing rectangle.
            for (y in 0 until h step 40) fill(image, 0, y, w, minOf(h, y + 12), randomColor(random))
            for (x in 0 until w step 50) fill(image, x, 0, minOf(w, x + 8), h, randomColor(random))
        }
        val taps = List(6) { (random.nextFloat() * w) to (random.nextFloat() * h) }
        return image to taps
    }

    private fun fill(img: ArgbImage, l: Int, t: Int, r: Int, b: Int, color: Int) {
        for (y in t until b) for (x in l until r) img.pixels[y * img.width + x] = color
    }

    private fun randomColor(random: Random): Int =
        (0xFF shl 24) or (random.nextInt(256) shl 16) or (random.nextInt(256) shl 8) or random.nextInt(256)
}
