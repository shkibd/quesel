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

/** The marks and tap rules with scripted networks, on a screen with a photo from y 200 to 900. */
class ScreenOutlinesTest {
    private val w = 448
    private val h = 1024

    /** What the first network sees, and discs (centre and radius) the second one knows. */
    private inner class Scripted(val finds: List<OutlineNet.Find> = emptyList(), val discs: List<FloatArray> = emptyList()) : OutlineNet {
        var looks = 0
        var encodes = 0
        var asked = 0
        override val workers = OutlineNet.Workers(1) { jobs -> jobs.forEach { it() } }
        override fun look(img: ArgbImage): List<OutlineNet.Find> { looks++; return finds }
        override fun encode(img: ArgbImage): OutlineNet.Features { encodes++; return OutlineNet.Features(emptyList()) }
        override fun decode(features: OutlineNet.Features, coords: FloatArray, labels: FloatArray): OutlineNet.Masks {
            asked++
            val x = coords[0] * w / EdgeTam.WIDTH; val y = coords[1] * h / EdgeTam.HEIGHT
            val hit = discs.firstOrNull { hypot(x - it[0], y - it[1]) < it[2] }
            // Three answers, as the real one gives: a small part of the thing it rates best, the thing, and everything.
            return OutlineNet.Masks(grid(EdgeTam.GRID_W, EdgeTam.GRID_H) { px, py -> hit != null && hypot(px - x, py - y) < 12 } +
                grid(EdgeTam.GRID_W, EdgeTam.GRID_H) { px, py -> if (hit != null) hypot(px - hit[0], py - hit[1]) < hit[2] else false } +
                grid(EdgeTam.GRID_W, EdgeTam.GRID_H) { _, _ -> true }, floatArrayOf(0.95f, 0.85f, 0.99f))
        }
    }

    private fun grid(cols: Int, rows: Int, inside: (Float, Float) -> Boolean) = FloatArray(cols * rows) { i ->
        if (inside((i % cols + 0.5f) * w / cols, (i / cols + 0.5f) * h / rows)) 3f else -3f
    }

    private fun find(thing: Float = 0f, sure: Float = 0f, loose: Float = -9f, scenery: Float = -9f, inside: (Float, Float) -> Boolean) =
        OutlineNet.Find(grid(Yoloe.GRID_W, Yoloe.GRID_H, inside), sure, thing, loose, scenery)

    private fun disc(x: Float, y: Float, r: Float) = { px: Float, py: Float -> hypot(px - x, py - y) < r }
    private fun box(l: Float, t: Float, r: Float, b: Float) = { x: Float, y: Float -> x in l..r && y in t..b }

    /** Noise where the photo is, white elsewhere. */
    private fun screen(photo: Boolean = true): ArgbImage {
        val r = Random(7)
        return ArgbImage(w, h, IntArray(w * h) { if (photo && it / w in 200 until 900) (0xFF shl 24) or r.nextInt(0xFFFFFF) else -1 })
    }

    private fun marks(vararg finds: OutlineNet.Find, minSide: Float = 48f, img: ArgbImage = screen()): List<ObjectOutline> {
        val net = Scripted(finds.toList())
        return ScreenOutlines(w, h).also { it.prepare(net, img) }.marks(img, minSide, net.workers)
    }

    @Test
    fun marksWhatHasTheNameOfAThingTheSurestFirst() {
        val marks = marks(find(thing = 0f, inside = disc(140f, 400f, 70f)), find(thing = 2f, inside = disc(330f, 620f, 80f)),
            find(thing = -3f, sure = -1f, scenery = 3f, inside = box(0f, 200f, 448f, 330f)))
        assertEquals(2, marks.size)
        assertTrue(marks[0].contains(330f, 620f)); assertTrue(marks[1].contains(140f, 400f))
        assertEquals("the right side of the first disc", 210f, marks[1].box.right, 5f)
    }

    @Test
    fun aNameThatIsNoThingsCountsOnlyWhereAnObjectIsCertain() {
        val shape = disc(200f, 500f, 80f)
        assertEquals(1, marks(find(thing = -9f, loose = 3f, sure = 1f, inside = shape)).size)
        assertEquals(0, marks(find(thing = -9f, loose = 3f, sure = -1f, inside = shape)).size)
    }

    @Test
    fun oneThingFoundTwiceIsMarkedOnce() {
        val mark = marks(find(thing = 1f, inside = disc(200f, 500f, 80f)), find(thing = 2f, inside = disc(203f, 500f, 82f))).single()
        assertEquals(285f, mark.box.right, 5f)
    }

    @Test
    fun aPartGoesWithItsWholeUnlessItIsMuchSurer() {
        val whole = disc(200f, 550f, 150f)
        val part = disc(200f, 480f, 50f)
        assertEquals("a dog and its head", 350f, marks(find(thing = 1f, inside = whole), find(thing = 1.5f, inside = part)).single().box.right, 6f)
        assertEquals("a wall and the clock on it", 250f, marks(find(thing = 0.5f, inside = whole), find(thing = 4f, inside = part)).single().box.right, 6f)
    }

    @Test
    fun severalThingsAreMarkedInsteadOfWhatHoldsThem() {
        val table = find(thing = 1f, inside = disc(220f, 550f, 180f))
        val plates = listOf(130f, 310f).map { find(thing = 1f, inside = disc(it, 550f, 50f)) }
        assertEquals(2, marks(table, *plates.toTypedArray()).size)
        assertEquals("unless that is much surer", 1, marks(find(thing = 5f, sure = 3f, inside = disc(220f, 550f, 180f)), *plates.toTypedArray()).size)
    }

    @Test
    fun cardsSmallThingsAndNearlyTheWholeScreenAreNotMarked() {
        assertEquals("a card", 0, marks(find(thing = 2f, sure = -1f, inside = box(40f, 300f, 400f, 700f))).size)
        assertEquals("a box the network is certain of", 1, marks(find(thing = 2f, sure = 0f, inside = box(40f, 300f, 400f, 700f))).size)
        assertEquals("small", 0, marks(find(thing = 3f, inside = disc(200f, 500f, 20f))).size)
        assertEquals("the photo", 0, marks(find(thing = 3f, inside = box(0f, 200f, 448f, 900f))).size)
    }

    @Test
    fun aShapeOutsideThePicturesIsNotMarked() {
        assertEquals(0, marks(find(thing = 3f, inside = disc(200f, 110f, 60f))).size)
        assertFalse(ScreenOutlines(w, h).open(screen(photo = false))); assertTrue(ScreenOutlines(w, h).open(screen()))
    }

    @Test
    fun noMoreMarksThanAnyoneCanTellApart() {
        val many = (0 until 20).map { i -> find(thing = 1f + 0.1f * i, inside = disc(60f + 80 * (i % 5), 260f + 90 * (i / 5), 34f)) }
        val marks = marks(*many.toTypedArray())
        assertEquals(ScreenOutlines.MAX_MARKS, marks.size)
        assertTrue("the surest ones", marks[0].contains(380f, 530f))
    }

    @Test
    fun aTapTakesTheBestFindThereWithoutAskingAgain() {
        val net = Scripted(listOf(find(thing = 0f, inside = disc(200f, 500f, 120f)), find(thing = 2f, inside = disc(200f, 500f, 60f))))
        val img = screen()
        val s = ScreenOutlines(w, h)
        assertEquals("the inner one", 260f, checkNotNull(s.at(net, img, 210f, 490f) { true }).box.right, 5f)
        assertEquals("beside it", 320f, checkNotNull(s.at(net, img, 290f, 500f) { true }).box.right, 5f)
        assertEquals("one look for all", 1, net.looks)
        assertEquals(0, net.encodes)
    }

    @Test
    fun aTapWhereOnlySceneryWasSeenAsksTheSecondNetwork() {
        // A mountain: the first network calls it scenery, the second one knows its shape.
        val net = Scripted(listOf(find(thing = -3f, sure = -2f, scenery = 3f, inside = box(0f, 300f, 448f, 700f))), listOf(floatArrayOf(200f, 500f, 120f)))
        val img = screen()
        val s = ScreenOutlines(w, h).also { it.prepare(net, img) }
        assertTrue("not marked", s.marks(img, 48f, net.workers).isEmpty())
        s.warm(net, img)
        assertEquals("the thing, neither its part nor everything", 320f, checkNotNull(s.at(net, img, 210f, 490f) { true }).box.right, 5f)
        assertNotNull(s.at(net, img, 150f, 480f) { true })
        assertEquals("prepared once", 1, net.encodes); assertEquals(2, net.asked)
        assertNull("the tap is over", s.at(net, img, 210f, 490f) { false })
        assertEquals(2, net.asked)
    }

    @Test
    fun aCircleTakesTheObjectItWasDrawnAround() {
        val net = Scripted(listOf(find(thing = 1f, inside = disc(140f, 400f, 60f)), find(thing = 1f, inside = disc(330f, 400f, 60f))))
        val img = screen()
        val s = ScreenOutlines(w, h)
        assertEquals(200f, checkNotNull(s.inside(net, img, Box(60f, 320f, 220f, 480f)) { true }).box.right, 5f)
        assertNull("both of them", s.inside(net, img, Box(60f, 320f, 410f, 480f)) { true })
        assertEquals("nothing more to ask", 0, net.encodes)
    }

    @Test
    fun theSmallerObjectsInACircleAreFoundBesideTheOneItIsAbout() {
        val bus = disc(220f, 550f, 170f)
        val net = Scripted(listOf(find(thing = 2f, inside = bus), find(thing = -0.5f, inside = disc(150f, 600f, 30f)), find(thing = 0f, inside = disc(290f, 600f, 30f)),
            find(thing = 1f, inside = disc(60f, 260f, 40f)), find(thing = -3f, sure = -2f, inside = disc(220f, 480f, 30f))))
        val img = screen(); val s = ScreenOutlines(w, h)
        val circle = Box(30f, 360f, 410f, 740f)
        val chosen = checkNotNull(s.inside(net, img, circle) { true }).box
        assertEquals("the two wheels", listOf(150f, 290f), s.parts(net, img, circle, chosen, 24f).map { it.box.centerX }.sorted().map { Math.round(it / 5) * 5f })
        assertEquals("too small to tap", 0, s.parts(net, img, circle, chosen, 80f).size)
        assertEquals("nothing chosen: the bus is what was circled", 2, s.parts(net, img, circle, null, 24f).size)
        assertEquals("one look for all", 1, net.looks)
    }

    @Test
    fun aCircleAroundWhatWasNotFoundAsksTheSecondNetworkInPicturesOnly() {
        val net = Scripted(discs = listOf(floatArrayOf(200f, 500f, 80f)))
        val around = Box(100f, 400f, 300f, 600f)
        assertEquals(280f, checkNotNull(ScreenOutlines(w, h).inside(net, screen(), around) { true }).box.right, 5f)
        assertNull("the circle is over", ScreenOutlines(w, h).inside(net, screen(), around) { false })
        assertNull("much more than the thing", ScreenOutlines(w, h).inside(net, screen(), Box(0f, 220f, 448f, 780f)) { true })
        val asked = net.asked
        assertNull(ScreenOutlines(w, h).inside(net, screen(photo = false), around) { true })
        assertEquals("text is not a picture", asked, net.asked)
    }

    @Test
    fun aTapOnAPlainAreaTakesASeparateShapeOnly() {
        val img = screen(photo = false)
        val icon = Scripted(discs = listOf(floatArrayOf(200f, 850f, 40f)))
        assertNotNull(ScreenOutlines(w, h).at(icon, img, 200f, 850f) { true })
        assertNull("nothing there", ScreenOutlines(w, h).at(icon, img, 60f, 300f) { true })
    }

    @Test
    fun aTapOnSomethingFoundDoesNotWaitForTheSecondNetwork() {
        val inside = CountDownLatch(1); val release = CountDownLatch(1)
        val scripted = Scripted(listOf(find(thing = 1f, inside = disc(200f, 500f, 80f))))
        val slow = object : OutlineNet by scripted {
            override fun encode(img: ArgbImage): OutlineNet.Features { inside.countDown(); release.await(); return scripted.encode(img) }
        }
        val img = screen()
        val s = ScreenOutlines(w, h).also { it.prepare(scripted, img) }
        val warming = thread { s.warm(slow, img) }
        try {
            inside.await()
            assertNotNull(CompletableFuture.supplyAsync { s.at(scripted, img, 200f, 500f) { true } }.get(20, TimeUnit.SECONDS))
        } finally { release.countDown(); warming.join() }
    }

    @Test
    fun twoAtOnceLookOnlyOnce() {
        val scripted = Scripted(listOf(find(thing = 1f, inside = disc(200f, 500f, 80f))))
        val inside = CountDownLatch(1); val release = CountDownLatch(1)
        val slow = object : OutlineNet by scripted {
            override fun look(img: ArgbImage): List<OutlineNet.Find> { inside.countDown(); release.await(); return scripted.look(img) }
        }
        val img = screen()
        val s = ScreenOutlines(w, h)
        val pass = thread { s.prepare(slow, img) }
        inside.await()
        val tap = CompletableFuture.supplyAsync { s.at(slow, img, 200f, 500f) { true } }
        release.countDown(); pass.join()
        assertNotNull(tap.get(20, TimeUnit.SECONDS))
        assertEquals(1, scripted.looks)
    }

    @Test
    fun anOutlineFromACropMovesToItsPlaceOnTheScreen() {
        val o = ObjectOutline(floatArrayOf(1f, 2f, 5f, 2f, 5f, 9f), 0.7f)
        val moved = o.movedBy(100, 1000)
        assertEquals(Box(101f, 1002f, 105f, 1009f), moved.box)
        assertEquals(0.7f, moved.score)
    }

    @Test
    fun aTapLooksAtAllOfAnUprightScreen() {
        for ((w, h) in listOf(1080 to 2400, 1440 to 3200, 1080 to 1920, 1200 to 1600)) {
            val r = ScreenOutlines.window(w, h, 5f, 5f)
            assertEquals("$w x $h", listOf(0, 0, w, h), listOf(r.left, r.top, r.width, r.height))
        }
    }

    @Test
    fun aTapInALongScreenshotLooksAroundTheFinger() {
        val r = ScreenOutlines.window(1000, 10000, 500f, 6000f)
        assertEquals(listOf(0, 1000, 2600), listOf(r.left, r.width, r.height))
        assertEquals(6000f, r.top + r.height / 2f, 1f)
        assertEquals("at the end it stays inside", 10000 - 2600, ScreenOutlines.window(1000, 10000, 500f, 9990f).top)
    }

    @Test
    fun aTapInALandscapeScreenLooksAtAnUprightPart() {
        val r = ScreenOutlines.window(2400, 1080, 2300f, 500f)
        assertEquals(1080, r.height)
        assertEquals(830, r.width)
        assertEquals(2400 - 830, r.left)
    }
}
