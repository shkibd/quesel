package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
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
        /** The detector's boxes; the scene is sky in the photo outside the discs. */
        var boxes: List<ObjectBox> = emptyList()
        override var workers = OutlineNet.Workers(1) { jobs -> jobs.forEach { it() } }
        override fun look(img: ArgbImage) = OutlineNet.Clues(boxes, scene(img, photo, discs))
        override fun encode(img: ArgbImage): OutlineNet.Features { encodes++; return OutlineNet.Features(emptyList(), EdgeTam.tensor(img)) }
        override fun decode(features: OutlineNet.Features, coords: FloatArray, labels: FloatArray): OutlineNet.Masks {
            asked++
            // A box is two corners: its middle asks for the same thing.
            val last = if (labels[1] == 3f) 1 else 0
            val px = (coords[0] + coords[2 * last]) / 2 * w / EdgeTam.WIDTH; val py = (coords[1] + coords[2 * last + 1]) / 2 * h / EdgeTam.HEIGHT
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

    private companion object {
        fun scene(img: ArgbImage, photo: Box, discs: List<FloatArray>): SceneMap {
            val starts = ObjectBoxes.starts(img.height, img.width, img.width * 5 / 8).iterator()
            val n = SceneMap.OUTPUT
            val survey = SceneMap.Survey(img)
            survey.jobs {
                val top = starts.next()
                val map = FloatArray(SceneMap.CLASSES * n * n)
                for (row in 0 until n) for (col in 0 until n) {
                    val x = (col + 0.5f) / n * img.width; val y = top + (row + 0.5f) / n * img.width
                    val kind = if (photo.contains(x, y) && discs.none { hypot(x - it[0], y - it[1]) < it[2] }) 2 else 12
                    map[(kind * n + row) * n + col] = 12f
                }
                listOf(map to intArrayOf(SceneMap.CLASSES, n, n))
            }.forEach { it() }
            return survey.map()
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
    fun aTapWhereNothingIsKnownAsksOneMoreAfterItsDeadline() {
        val net = Scripted(w, h, photo, listOf(floatArrayOf(140f, 400f, 90f)))
        val img = screen(photo)
        val s = ScreenOutlines(w, h)
        val hit = checkNotNull(s.at(net, img, 150f, 390f) { false })
        assertEquals("the tap itself and the clue it lies in: the deadline had passed", 2, net.asked)
        assertTrue(hit.contains(140f, 400f)); assertFalse(hit.contains(300f, 400f))
    }

    @Test
    fun aTapAsksOnlyWhatHasNotBeenAsked() {
        val net = Scripted(w, h, photo, listOf(floatArrayOf(140f, 400f, 90f)))
        val img = screen(photo)
        val s = ScreenOutlines(w, h).also { finish(it, net, img) }
        val marked = s.marks(48f).single().box
        assertNotNull(s.at(net, img, 150f, 390f) { true })
        assertFalse("the points in a known object were left out, and a tap on it does not start the search again", s.step(net, img))
        val before = net.asked
        assertNotNull(s.at(net, img, 150f, 390f) { true })
        assertEquals("a second tap asks about its own point only", before + 1, net.asked)
        assertEquals("a tap leaves the mark alone", marked, s.marks(48f).single().box)
    }

    @Test
    fun aTapDoesNotWaitForAQuestionOfTheSearch() {
        val inside = CountDownLatch(1); val release = CountDownLatch(1)
        val scripted = Scripted(w, h, photo, listOf(floatArrayOf(140f, 400f, 90f)))
        val slow = object : OutlineNet by scripted {
            override fun decode(features: OutlineNet.Features, coords: FloatArray, labels: FloatArray): OutlineNet.Masks {
                inside.countDown(); release.await()
                return scripted.decode(features, coords, labels)
            }
        }
        val img = screen(photo)
        val s = ScreenOutlines(w, h).also { assertTrue(it.prepare(scripted, img)) }
        val search = thread { s.step(slow, img) }
        try {
            inside.await()
            val tap = CompletableFuture.supplyAsync { s.at(scripted, img, 150f, 390f) { false } }
            assertNotNull("answered while the search still waits for its own", tap.get(20, TimeUnit.SECONDS))
        } finally { release.countDown(); search.join() }
        finish(s, scripted, img)
        assertEquals("the search's answer is kept", 1, s.marks(48f).size)
    }

    @Test
    fun aTapWhereNothingIsKnownAsksItsTwoQuestionsSideBySide() {
        val scripted = Scripted(w, h, photo, listOf(floatArrayOf(140f, 400f, 90f)))
        val both = CountDownLatch(2)
        val net = object : OutlineNet by scripted {
            override val workers = OutlineNet.Workers(2) { jobs -> jobs.map { thread(block = it) }.forEach { it.join() } }
            override fun decode(features: OutlineNet.Features, coords: FloatArray, labels: FloatArray): OutlineNet.Masks {
                both.countDown()
                assertTrue("the second question starts before the first has ended", both.await(20, TimeUnit.SECONDS))
                return synchronized(scripted) { scripted.decode(features, coords, labels) }
            }
        }
        assertNotNull(ScreenOutlines(w, h).at(net, screen(photo), 150f, 390f) { false })
        assertEquals(2, scripted.asked)
    }

    @Test
    fun aStoppedPreparationGoesOnWhereItWas() {
        val net = Scripted(w, h, photo, listOf(floatArrayOf(140f, 400f, 90f)))
        val img = screen(photo)
        val s = ScreenOutlines(w, h)
        var checks = 0
        assertFalse("stopped after the encoder", s.prepare(net, img) { ++checks > 1 })
        assertFalse(s.cluesAsked); assertTrue(s.marks(48f).isEmpty())
        assertTrue(s.prepare(net, img)); assertTrue("nothing left to do", s.prepare(net, img) { true })
        assertEquals(1, net.encodes)
        assertEquals("no question yet", 0, net.asked)
    }

    @Test
    fun theCluesFindTheObjectsBeforeTheSearchBegins() {
        val net = Scripted(w, h, photo, listOf(floatArrayOf(140f, 300f, 90f), floatArrayOf(330f, 600f, 80f)))
        net.boxes = listOf(ObjectBox(Box(50f, 210f, 230f, 390f), 0.8f))
        val img = screen(photo)
        val s = ScreenOutlines(w, h)
        assertTrue(s.open(img)); assertFalse(s.cluesAsked)
        while (!s.cluesAsked) assertTrue(s.step(net, img))
        assertEquals("one question for the box, one for the shape without one", 2, net.asked)
        assertEquals("both objects are known", 2, s.marks(48f).size)
        finish(s, net, img)
        assertEquals(2, s.marks(48f).size)
        assertTrue("the sky is not searched: ${net.asked}", net.asked < 40)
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
