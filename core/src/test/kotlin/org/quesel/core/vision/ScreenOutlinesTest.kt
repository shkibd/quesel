package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import kotlin.math.hypot
import kotlin.random.Random

/** The marks and tap rules with a scripted network: discs in a photo, on an otherwise plain screen. */
class ScreenOutlinesTest {
    private val w = 448
    private val h = 1024
    private val photo = Box(0f, 200f, 448f, 700f)

    /** One disc per object: frame centre and radius. Asked elsewhere, it answers with the photo's background, as the real one does. */
    private class Scripted(val w: Int, val h: Int, val photo: Box, val discs: List<FloatArray>) : OutlineNet {
        var encodes = 0
        var asked = 0
        override fun encode(img: ArgbImage): OutlineNet.Features { encodes++; return OutlineNet.Features(emptyList()) }
        override fun decode(features: OutlineNet.Features, coords: FloatArray, labels: FloatArray): OutlineNet.Masks {
            asked++
            val px = coords[0] * w / EdgeTam.WIDTH; val py = coords[1] * h / EdgeTam.HEIGHT
            val hit = discs.firstOrNull { hypot(px - it[0], py - it[1]) < it[2] }
            val logits = FloatArray(EdgeTam.GRID_W * EdgeTam.GRID_H) { i ->
                val x = (i % EdgeTam.GRID_W + 0.5f) * w / EdgeTam.GRID_W; val y = (i / EdgeTam.GRID_W + 0.5f) * h / EdgeTam.GRID_H
                val inside = if (hit != null) hypot(x - hit[0], y - hit[1]) < hit[2]
                    else photo.contains(x, y) && discs.none { hypot(x - it[0], y - it[1]) < it[2] }
                if (inside) 3f else -3f
            }
            return OutlineNet.Masks(logits, floatArrayOf(0.9f))
        }
    }

    private fun screen(photo: Box?): ArgbImage {
        val r = Random(7)
        return ArgbImage(w, h, IntArray(w * h) { i ->
            if (photo != null && photo.contains((i % w).toFloat(), (i / w).toFloat())) (0xFF shl 24) or r.nextInt(0xFFFFFF) else -1
        })
    }

    private fun finish(s: ScreenOutlines, net: OutlineNet, img: ArgbImage) { while (s.step(net, img)) Unit }

    @Test
    fun marksTheObjectsAndNotTheirBackground() {
        val net = Scripted(w, h, photo, listOf(floatArrayOf(140f, 400f, 90f), floatArrayOf(330f, 520f, 80f)))
        val img = screen(photo)
        val s = ScreenOutlines(w, h)
        assertTrue(s.open(img))
        finish(s, net, img)
        val marks = s.marks(minSide = 48f)
        assertEquals(2, marks.size)
        assertTrue(marks.any { it.contains(140f, 400f) }); assertTrue(marks.any { it.contains(330f, 520f) })
        assertEquals("one encoder run for all points", 1, net.encodes)
        assertEquals(230f, marks.first { it.contains(140f, 400f) }.box.right, 5f)
    }

    @Test
    fun whatIsLeftOfAPhotoAroundAnObjectIsNotAnObject() {
        // A photo inside a page: its background touches no screen edge, and only its hole gives it away.
        val inset = Box(60f, 200f, 390f, 700f)
        val net = Scripted(w, h, inset, listOf(floatArrayOf(225f, 450f, 130f)))
        val img = screen(inset)
        val s = ScreenOutlines(w, h).also { finish(it, net, img) }
        assertEquals(225f, s.marks(48f).single().box.centerX, 5f)
        assertNull("a tap on the background", s.at(net, img, 80f, 230f) { true })
    }

    @Test
    fun aBackdropThatIsOpenToOneSideIsNotMarkedAndNeitherIsAPieceOfIt() {
        // The object reaches the photo's right edge, so what is left of the photo has a bay instead of a hole.
        val inset = Box(60f, 200f, 390f, 700f)
        val whole = Scripted(w, h, inset, listOf(floatArrayOf(330f, 450f, 100f)))
        // Asked at its left, the backdrop answers with a round patch of itself.
        val patch = Scripted(w, h, inset, listOf(floatArrayOf(145f, 450f, 75f)))
        val net = object : OutlineNet by whole {
            override fun decode(features: OutlineNet.Features, coords: FloatArray, labels: FloatArray): OutlineNet.Masks {
                val inPatch = patch.discs[0].let { hypot(coords[0] * w / EdgeTam.WIDTH - it[0], coords[1] * h / EdgeTam.HEIGHT - it[1]) < it[2] }
                return (if (inPatch) patch else whole).decode(features, coords, labels)
            }
        }
        val img = screen(inset)
        val s = ScreenOutlines(w, h).also { finish(it, net, img) }
        assertEquals("only the object", 330f, s.marks(48f).single().box.centerX, 25f)
    }

    @Test
    fun aPlainScreenIsNeverAskedAbout() {
        val net = Scripted(w, h, photo, emptyList())
        val s = ScreenOutlines(w, h)
        val img = screen(null)
        assertFalse(s.open(img)); assertFalse(s.step(net, img))
        assertEquals(0, net.encodes); assertEquals(0, net.asked)
        assertTrue(s.marks(48f).isEmpty())
    }

    @Test
    fun smallObjectsAreNotMarked() {
        val net = Scripted(w, h, photo, listOf(floatArrayOf(140f, 400f, 90f)))
        val img = screen(photo)
        val s = ScreenOutlines(w, h).also { finish(it, net, img) }
        assertTrue(s.marks(minSide = 200f).isEmpty())
    }

    @Test
    fun aTapSelectsTheObjectBeforeAnyOtherPointWasAsked() {
        val net = Scripted(w, h, photo, listOf(floatArrayOf(140f, 400f, 90f)))
        val img = screen(photo)
        val s = ScreenOutlines(w, h)
        val hit = checkNotNull(s.at(net, img, 150f, 390f) { false })
        assertEquals("only the tap itself: the deadline had passed", 1, net.asked)
        assertTrue(hit.contains(140f, 400f)); assertFalse(hit.contains(300f, 400f))
    }

    @Test
    fun aTapAsksOnlyWhatTheOpeningPassHasNot() {
        val net = Scripted(w, h, photo, listOf(floatArrayOf(140f, 400f, 90f)))
        val img = screen(photo)
        val s = ScreenOutlines(w, h).also { finish(it, net, img) }
        val before = net.asked
        val marks = s.marks(48f)
        val scores = marks.map { it.score }
        assertNotNull(s.at(net, img, 150f, 390f) { true })
        assertEquals(before + 1, net.asked)
        assertEquals("a tap leaves the marks alone", scores, s.marks(48f).map { it.score })
    }

    @Test
    fun theFirstHalfOfThePointsCoversTheWholePicture() {
        val net = Scripted(w, h, photo, listOf(floatArrayOf(140f, 300f, 90f), floatArrayOf(330f, 600f, 80f)))
        val img = screen(photo)
        val s = ScreenOutlines(w, h)
        assertTrue(s.open(img))
        val half = s.left / 2
        while (s.left > half) s.step(net, img)
        assertEquals("both objects are known half way", 2, s.marks(48f).size)
        finish(s, net, img)
        assertEquals(0, s.left)
    }

    @Test
    fun anOutlineFromACropMovesToItsPlaceOnTheScreen() {
        val o = ObjectOutline(floatArrayOf(1f, 2f, 5f, 2f, 5f, 9f), 0.7f)
        val moved = o.movedBy(100, 1000)
        assertEquals(Box(101f, 1002f, 105f, 1009f), moved.box)
        assertEquals(0.7f, moved.score)
    }

    @Test
    fun aTapOnAPlainAreaTakesASeparateShapeOnly() {
        val icon = Scripted(w, h, Box(0f, 0f, 448f, 1024f), listOf(floatArrayOf(200f, 850f, 40f)))
        val img = screen(null)
        assertNotNull(ScreenOutlines(w, h).at(icon, img, 200f, 850f) { true })
        assertNull("the background is not an object", ScreenOutlines(w, h).at(icon, img, 60f, 300f) { true })
    }
}
