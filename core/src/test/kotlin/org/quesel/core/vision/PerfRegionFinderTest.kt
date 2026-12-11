package org.quesel.core.vision

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Fixtures

/**
 * Audit 4.3g/4.3h: the sliding luminance windows and the rolling `smooth()` must return exactly
 * the boxes of the 7b16e4b [OldPerfRegionFinder].
 */
class PerfRegionFinderTest {

    @Test
    fun randomImagesAndTapsMatch() {
        val random = Random(20261211)
        var found = 0
        var checked = 0
        repeat(90) { round ->
            val (image, taps) = randomImage(random, round)
            for ((x, y) in taps) {
                val expected = OldPerfRegionFinder.find(image, x, y)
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
    fun ocrFixtureScreensMatch() {
        assumeTrue("OCR fixture images are missing", Fixtures.file("ocr/images/manifest.json").isFile)
        var checked = 0
        for (entry in Fixtures.loadManifest()) {
            val image = Fixtures.loadImage("ocr/images/${entry.image}")
            val taps = ArrayList<Pair<Float, Float>>()
            for (box in entry.lines) {
                taps.add(((box.box[0] + box.box[2]) / 2f) to ((box.box[1] + box.box[3]) / 2f))
            }
            for (i in 0..5) for (j in 0..5) taps.add((i * image.width / 5f) to (j * image.height / 5f))
            for ((x, y) in taps) {
                assertEquals("${entry.image} tap $x,$y", OldPerfRegionFinder.find(image, x, y), RegionFinder.find(image, x, y))
                checked++
            }
        }
        println("RegionFinder OCR fixtures: $checked taps identical")
        assertTrue("no fixture taps", checked > 0)
    }

    @Test
    fun visionFixtureScreenshotsMatch() {
        val manifest = Fixtures.file("vision/manifest.txt")
        assumeTrue("vision fixture images are missing", manifest.isFile)
        var checked = 0
        for (line in manifest.readLines()) {
            if (line.isBlank()) continue
            val fields = line.split("|")
            val image = Fixtures.loadImage("vision/${fields[0]}")
            val tapX = fields[1].toFloat()
            val tapY = fields[2].toFloat()
            val taps = ArrayList<Pair<Float, Float>>()
            taps.add(tapX to tapY)
            for (i in 0..4) for (j in 0..4) taps.add((i * image.width / 4f) to (j * image.height / 4f))
            for ((x, y) in taps) {
                assertEquals("${fields[0]} tap $x,$y", OldPerfRegionFinder.find(image, x, y), RegionFinder.find(image, x, y))
                checked++
            }
        }
        println("RegionFinder vision fixtures: $checked taps identical")
        assertTrue("no vision fixture taps", checked > 0)
    }

    @Test
    fun findTimingIsPrinted() {
        val image = if (Fixtures.file("ocr/images/light_ui.png").isFile) {
            Fixtures.loadImage("ocr/images/light_ui.png")
        } else if (Fixtures.file("vision/pizza.jpg").isFile) {
            Fixtures.loadImage("vision/pizza.jpg")
        } else {
            ArgbImage(1080, 2400, IntArray(1080 * 2400) { i -> if ((i / 1080 / 120) % 2 == 0) 0xFF202020.toInt() else 0xFFF0F0F0.toInt() })
        }
        val tapX = image.width / 2f
        val tapY = image.height / 2f
        fun run(old: Boolean): Long {
            val start = System.nanoTime()
            repeat(30) { if (old) OldPerfRegionFinder.find(image, tapX, tapY) else RegionFinder.find(image, tapX, tapY) }
            return System.nanoTime() - start
        }
        repeat(10) {
            run(true)
            run(false)
        }
        val oldNanos = (0 until 5).minOf { run(true) / 30 }
        val newNanos = (0 until 5).minOf { run(false) / 30 }
        println("RegionFinder ${image.width}x${image.height}: old=${oldNanos / 1000}us new=${newNanos / 1000}us per find (not asserted)")
        assertEquals(OldPerfRegionFinder.find(image, tapX, tapY), RegionFinder.find(image, tapX, tapY))
    }

    /** A card-like image (nested rectangles) or banded noise, with seeded taps. */
    private fun randomImage(random: Random, round: Int): Pair<ArgbImage, List<Pair<Float, Float>>> {
        val w = 200 + random.nextInt(600)
        val h = 200 + random.nextInt(600)
        val image = ArgbImage(w, h, IntArray(w * h) { randomColor(random) })
        if (round % 3 != 2) {
            val left = 20 + random.nextInt(w / 4)
            val top = 20 + random.nextInt(h / 4)
            val right = w - 20 - random.nextInt(w / 4)
            val bottom = h - 20 - random.nextInt(h / 4)
            fill(image, left, top, right, bottom, randomColor(random))
            val inset = 10 + random.nextInt(30)
            fill(image, left + inset, top + inset, right - inset, bottom - inset, randomColor(random))
        } else {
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
