package org.quesel.core.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Box
import kotlin.math.abs
import kotlin.random.Random

/** Pages of made-up letters, scrolled, zoomed and changed. */
class LiveScreenTest {
    private val width = 280; private val height = 600

    /** A line of [seed]'s letters at [y] of a page, 14 pixels high; each line has its own. */
    private class Page(val width: Int, val height: Int) {
        val px = ByteArray(width * height) { 240.toByte() }
        fun line(seed: Int, y: Int, x0: Int = 16, x1: Int = width - 24): Page {
            val r = Random(seed)
            var x = x0
            while (x < x1 - 9) {
                if (r.nextInt(6) == 0) { x += 7; continue }
                for (part in 0 until 3) {
                    val px0 = x + r.nextInt(6); val py0 = y + r.nextInt(10); val w = 2 + r.nextInt(3) * r.nextInt(2); val h = 2 + r.nextInt(8)
                    for (yy in py0 until minOf(py0 + h, y + 14, height)) for (xx in px0 until minOf(px0 + w, width)) if (yy >= 0) px[yy * width + xx] = 20
                }
                x += 9
            }
            return this
        }
        fun sight() = Sight(Luma(width, height, px))
    }

    /** [n] paragraphs of two lines, 60 pixels apart, seen from [from] down, below a bar that stays. */
    private fun page(from: Int, seeds: (Int) -> Int = { it }, n: Int = 40): Page {
        val p = Page(width, height)
        for (i in 0 until n) for (k in 0..1) {
            val y = 40 + i * 60 + k * 18 - from
            if (y >= 40 && y < height) p.line(100 * seeds(i) + k, y)
        }
        return p.line(9999, 10)
    }

    private fun paragraph(i: Int, from: Int) = LiveScreen.Block(Box(16f, 40f + i * 60 - from, 256f, 72f + i * 60 - from), 14f, "p$i")

    /** A screen on which all of [page] at 0 was read. */
    private fun known(): LiveScreen<String> {
        val s = LiveScreen<String>()
        s.changed(ScreenChange.first(page(0).sight()))
        assertNotNull(s.next(0))
        s.add((0 until 9).map { paragraph(it, 0) } + LiveScreen.Block(Box(16f, 8f, 256f, 26f), 14f, "bar"))
        s.done()
        return s
    }

    private fun <V : Any> V?.sure(): V = requireNotNull(this)

    private fun LiveScreen<String>.at(name: String) = blocks.firstOrNull { it.value == name }?.box

    @Test fun nothingToReadOnAStillScreen() {
        val s = known()
        s.changed(ScreenChange.between(page(0).sight(), page(0).sight()))
        assertNull(s.next(5000))
        assertEquals(10, s.blocks.size)
    }

    @Test fun scrollMovesTheTextsAndReadsOnlyWhatCameIn() {
        val s = known()
        val c = ScreenChange.between(page(0).sight(), page(120).sight())
        s.changed(c)
        assertEquals(paragraph(4, 120).box.top, s.at("p4").sure().top, 1f)
        assertEquals("the bar stays", 8f, s.at("bar").sure().top, 0f)
        assertNull("scrolled away", s.at("p0"))
        val job = s.next(5000).sure()
        assertTrue("only the bottom: ${job.areas}", job.areas.all { it.top > height - 200 })
        assertTrue(c.share < 0.3f)
    }

    @Test fun whatWasReadIsPlacedWhereItIsByNow() {
        val s = LiveScreen<String>()
        s.changed(ScreenChange.first(page(0).sight()))
        assertNotNull(s.next(0))
        s.changed(ScreenChange.between(page(0).sight(), page(66).sight()))
        assertNull("one reading at a time", s.next(400))
        s.add(listOf(paragraph(0, 0), paragraph(3, 0))); s.done()
        assertNull("it went away meanwhile", s.at("p0"))
        assertEquals(paragraph(3, 66).box.top, s.at("p3").sure().top, 1f)
        assertNotNull("the bottom came in meanwhile", s.next(800))
    }

    @Test fun whatWasCoveredWhileItWasReadIsNotShown() {
        val s = LiveScreen<String>()
        s.changed(ScreenChange.first(page(0).sight()))
        assertNotNull(s.next(0))
        // A banner slides in over the last paragraph.
        val y = 40 + 8 * 60
        val covered = page(0).also { p -> p.px.fill(90, (y - 10) * width, height * width); p.line(777, y + 3); p.line(778, y + 30) }
        s.changed(ScreenChange.between(page(0).sight(), covered.sight()))
        s.add(listOf(paragraph(3, 0), paragraph(8, 0))); s.done()
        assertNotNull(s.at("p3"))
        assertNull("the banner is there", s.at("p8"))
        assertTrue("the banner is read", s.next(800).sure().areas.any { it.bottom > y })
    }

    /** The page as [z] shows it. */
    private fun zoomed(z: Motion): Page {
        val b = Page(width, height)
        val from = Luma(width, height, page(0).px)
        for (y in 0 until height) for (x in 0 until width) {
            val v = from.at((x - z.dx) / z.scale, (y - z.dy) / z.scale)
            b.px[y * width + x] = (if (v < 0) 240 else v.toInt()).toByte()
        }
        return b
    }

    @Test fun zoomKeepsTheTextsOnTheirPlaces() {
        val s = known()
        val z = Motion(1.5f, -20f, -90f)
        val c = ScreenChange.between(page(0).sight(), zoomed(z).sight())
        assertTrue("found ${c.motions}", c.motions.any { abs(it.scale - 1.5f) < 0.02f })
        s.changed(c)
        val p = s.blocks.first { it.value == "p3" }
        assertEquals(1.5f, p.motion.scale, 0.02f)
        assertEquals(z.of(paragraph(3, 0).box).top, p.box.top, 2f)
        assertTrue("its right end left the screen", p.shown.sure().right <= width)
    }

    @Test fun halfLinesAreNotReadAgainAndAreWholeAfterZoomingOut() {
        val s = known()
        val near = zoomed(Motion(1.5f, -20f, -90f)); val aside = zoomed(Motion(1.5f, -60f, -90f))
        s.changed(ScreenChange.between(page(0).sight(), near.sight()))
        val p = s.blocks.first { it.value == "p3" }
        assertEquals(LiveScreen.State.KNOWN, p.state)
        assertTrue(p.readable)
        s.changed(ScreenChange.between(near.sight(), aside.sight()))
        assertEquals(LiveScreen.State.KNOWN, s.blocks.first { it.value == "p3" }.state)
        s.changed(ScreenChange.between(aside.sight(), page(0).sight()))
        val back = s.blocks.first { it.value == "p3" }
        assertEquals(LiveScreen.State.KNOWN, back.state)
        assertNull(back.shown)
        assertEquals(paragraph(3, 0).box.left, back.box.left, 1.5f)
    }

    @Test fun whatGoesUnderTheBarIsCutThere() {
        val s = known()
        s.changed(ScreenChange.between(page(0).sight(), page(14).sight()))
        val p = s.blocks.first { it.value == "p0" }
        assertEquals(26f, p.box.top, 1f)
        assertTrue("${p.shown}", p.shown.sure().top >= 32f)
    }

    @Test fun anotherPageDropsEverythingThatIsGone() {
        val s = known()
        val c = ScreenChange.between(page(0).sight(), page(0, { it + 500 }).sight())
        s.changed(c)
        assertEquals(listOf("bar"), s.blocks.map { it.value })
        assertTrue(c.share > 0.35f)
    }

    /** A list of short words, few on a screen, seen from [from] down. */
    private fun words(from: Int): Page {
        val p = Page(width, height)
        for (i in 0 until 60) { val y = 40 + i * 60 - from; if (y >= 40 && y < height) p.line(100 * i, y, 60, 90 + i % 4 * 15) }
        return p.line(9999, 10)
    }

    @Test fun wordsOfAShortListDoNotStayWhenItIsFlungAway() {
        for (far in listOf(360, 420, 540, 900, 1230)) {
            val s = LiveScreen<String>()
            s.changed(ScreenChange.first(words(0).sight()))
            assertNotNull(s.next(0))
            s.add((0 until 9).map { LiveScreen.Block(Box(60f, 38f + it * 60, 140f, 56f + it * 60), 14f, "w$it") }); s.done()
            s.changed(ScreenChange.between(words(0).sight(), words(far).sight()))
            for (b in s.blocks) assertEquals("${b.value} after $far", 38f + b.value.drop(1).toInt() * 60 - far, b.box.top, 1f)
            assertEquals("after $far", (0 until 9).filter { it * 60 - far >= 0 }.map { "w$it" }, s.blocks.map { it.value })
        }
    }

    @Test fun aChangedParagraphStaysUntilItWasReadAgain() {
        val s = known()
        s.changed(ScreenChange.between(page(0).sight(), page(0, { if (it == 4) 77 else it }).sight()))
        assertNotNull(s.at("p4"))
        val job = s.next(5000).sure()
        assertEquals(1, job.areas.size)
        assertTrue(job.areas[0].contains(100f, paragraph(4, 0).box.centerY))
        s.add(listOf(LiveScreen.Block(paragraph(4, 0).box, 14f, "new"))); s.done()
        assertNull(s.at("p4")); assertNotNull(s.at("new"))
        assertEquals(10, s.blocks.size)
    }

    @Test fun aReadingThatFailedIsTriedAgain() {
        val s = LiveScreen<String>()
        s.changed(ScreenChange.first(page(0).sight()))
        val job = s.next(0).sure()
        s.failed(retry = true)
        assertEquals(job.areas, s.next(100).sure().areas)
        s.failed(retry = false)
        assertNull(s.next(200))
    }

    @Test fun whatWaitsBelowABarIsNotLostWhenItMovesOn() {
        val s = known()
        s.changed(ScreenChange.between(page(0).sight(), page(300).sight()))
        s.changed(ScreenChange.between(page(300).sight(), page(200).sight()))
        s.changed(ScreenChange.between(page(200).sight(), page(0).sight()))
        val areas = s.next(5000).sure().areas
        for (i in 0..4) assertTrue("paragraph $i in $areas", areas.any { it.contains(100f, paragraph(i, 0).box.centerY) })
    }

    @Test fun aReadingOfWhatScrolledAwayIsOutdated() {
        val s = LiveScreen<String>()
        s.changed(ScreenChange.first(page(0).sight()))
        assertNotNull(s.next(0))
        assertTrue(!s.outdated(ScreenChange.between(page(0).sight(), page(60).sight())))
        assertTrue(s.outdated(ScreenChange.between(page(0).sight(), page(420).sight())))
    }

    @Test fun aPlaceThatNeverRestsIsReadNowAndThen() {
        val s = known()
        var last = page(0); var reads = 0
        for (k in 1..20) {
            val now = page(0, { if (it == 4) 1000 + k else it })
            s.changed(ScreenChange.between(last.sight(), now.sight())); last = now
            if (s.next(5000L + k * 350) != null) { reads++; s.done() }
        }
        assertTrue("$reads readings in 7 s", reads in 4..9)
    }

    @Test fun iconsBesideKnownTextAreNotReadButOtherTextIs() {
        val p = Page(width, height).line(1, 100, 60).line(2, 300).line(3, 104, 16, 34)
        val c = ScreenChange.first(p.sight())
        val left = c.inkIn(c.news, listOf(Box(60f, 98f, 256f, 116f)), plain = true)
        assertTrue("$left", left.isNotEmpty() && left.all { it.top > 280 })
    }

    @Test fun placesNearEachOtherAreReadTogether() {
        val rows = (0 until 5).map { Box(20f, 100f + it * 30, 250f, 120f + it * 30) }
        assertEquals(1, Areas.packed(rows).size)
        assertEquals(2, Areas.packed(listOf(rows[0], Box(20f, 500f, 250f, 520f))).size)
    }

    /** [p] with something else drawn over each of [boxes], as a translation is. */
    private fun covered(p: Page, boxes: List<Box>): Luma {
        val px = p.px.copyOf()
        for (b in boxes) for (y in b.top.toInt() until b.bottom.toInt()) for (x in b.left.toInt() until b.right.toInt()) if (y in 0 until height) px[y * width + x] = (if ((x / 3 + y / 5) % 3 == 0) 60 else 200).toByte()
        return Luma(width, height, px)
    }

    @Test fun whatIsUnderTheTranslationsIsKnown() {
        val s = known()
        val under = page(0).sight().luma
        val move = Motion(1f, 0f, -120f)
        // The translations went along with a scroll the app told about.
        val places = (2 until 9).map { move.of(paragraph(it, 0).box) }
        val luma = covered(page(120), places)
        val veils = places.map { Veil(it, under, move) }
        luma.unveil(veils)
        val c = ScreenChange.between(page(0).sight(), Sight(luma))
        assertTrue("${c.shareBeside(veils, move)}", c.shareBeside(veils, move) < 0.35f)
        s.changed(c)
        assertEquals(LiveScreen.State.KNOWN, s.blocks.first { it.value == "p4" }.state)
        assertTrue("only the bottom", s.next(5000).sure().areas.all { it.top > height - 200 })
    }

    @Test fun anotherPageUnderTheTranslationsIsNoticed() {
        val places = (0 until 9).filter { it % 2 == 0 }.map { paragraph(it, 0).box }
        val luma = covered(page(0, { it + 500 }), places)
        val veils = places.map { Veil(it, page(0).sight().luma, Motion.STILL) }
        luma.unveil(veils)
        assertTrue(ScreenChange.between(page(0).sight(), Sight(luma)).shareBeside(veils, Motion.STILL) > 0.35f)
    }

    @Test fun aScrollNobodyToldAboutIsNoOtherPage() {
        val bar = Veil(Box(16f, 8f, 256f, 26f), page(0).sight().luma, Motion.STILL)
        for (far in listOf(120, 270, 330)) {
            val c = ScreenChange.between(page(0).sight(), page(far).sight())
            assertTrue("$far: ${c.shareBeside(listOf(bar), Motion.STILL)}", c.shareBeside(listOf(bar), Motion.STILL) < 0.1f)
        }
    }

    @Test fun ownControlsAreNoContent() {
        val pill = Veil(Box(60f, 500f, 220f, 541f), null, Motion.STILL)
        val luma = covered(page(0), listOf(pill.box))
        luma.unveil(listOf(pill))
        val c = ScreenChange.first(Sight(luma))
        assertTrue("${c.news}", c.inkIn(listOf(Box(64f, 504f, 216f, 536f)), emptyList(), plain = false).isEmpty())
    }

    @Test fun aScreenIsReadInPartsBetweenItsParagraphs() {
        val c = ScreenChange.first(page(0).sight())
        val all = Box(0f, 30f, width.toFloat(), 600f)
        val bands = c.bands(all, 200f)
        assertTrue("${bands.size}", bands.size in 2..4)
        assertEquals(all.top, bands.first().top); assertEquals(all.bottom, bands.last().bottom)
        for ((a, b) in bands.zipWithNext()) {
            assertEquals(a.bottom, b.top)
            // Paragraphs are 32 high and 60 apart, from 40 down.
            assertTrue("cut at ${a.bottom}", (a.bottom - 40) % 60 > 32)
        }
        // Lines without a gap, and what is low, stay whole.
        val long = Page(width, height).apply { for (y in 40 until 580 step 18) line(y, y) }
        assertEquals(1, ScreenChange.first(long.sight()).bands(all, 200f).size)
        // One empty row between lines is enough when there is no wider space.
        val set = Page(width, height).apply { for (y in 40 until 580 step 24) line(y, y) }
        assertTrue(ScreenChange.first(set.sight()).bands(all, 200f).size in 2..4)
        assertEquals(1, c.bands(Box(0f, 30f, width.toFloat(), 300f), 200f).size)
    }

    @Test fun aBarReadInOneWithThePageIsReadAgainWhenThePageScrolls() {
        val s = LiveScreen<String>()
        s.changed(ScreenChange.first(page(0).sight()))
        assertNotNull(s.next(0))
        s.add((2 until 9).map { paragraph(it, 0) } + LiveScreen.Block(Box(16f, 8f, 256f, 132f), 14f, "bar and page")); s.done()
        s.changed(ScreenChange.between(page(0).sight(), page(66).sight()))
        val areas = s.next(5000).sure().areas
        assertTrue("$areas", areas.any { it.contains(100f, 17f) })
        s.add(listOf(LiveScreen.Block(Box(16f, 8f, 256f, 26f), 14f, "bar"), paragraph(9, 66), paragraph(1, 66))); s.done()
        assertNull("once is enough", s.next(9000))
    }

    @Test fun whatWasNotThereWhenATextWasReadAgainIsReadLater() {
        val s = known()
        // Only the first line of a paragraph is found again in the new reading's place.
        s.changed(ScreenChange.between(page(0).sight(), page(14).sight()))
        val job = s.next(5000).sure()
        assertTrue("${job.areas}", job.areas.any { it.contains(100f, 48f) })
        s.add(listOf(LiveScreen.Block(Box(16f, 44f, 256f, 60f), 14f, "second line"))); s.done()
        // Back at the top all of the paragraph is there again.
        s.changed(ScreenChange.between(page(14).sight(), page(0).sight()))
        assertTrue(s.next(9000).sure().areas.any { it.contains(100f, 48f) })
    }
}
