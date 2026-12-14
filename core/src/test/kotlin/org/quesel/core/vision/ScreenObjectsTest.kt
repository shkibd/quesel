package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.quesel.core.geom.Box

class ScreenObjectsTest {
    @Test
    fun tilesCoverAPhoneFrame() = covers(1080, 2400)

    @Test
    fun tilesCoverASmallFrame() = covers(720, 1640)

    @Test
    fun tilesCoverALandscapeFrame() = covers(2400, 1080)

    private fun covers(w: Int, h: Int) {
        val passes = ScreenObjects.tiles(w, h)
        assertTrue("no detection pass", passes.isNotEmpty())
        assertEquals("the first pass is the whole frame", Box(0f, 0f, w.toFloat(), h.toFloat()), passes[0])
        for (b in passes) {
            assertTrue("tile outside the frame: $b", b.left >= 0f && b.top >= 0f && b.right <= w && b.bottom <= h)
            assertTrue("empty tile: $b", b.width > 0f && b.height > 0f)
        }
        for (b in passes.drop(1)) {
            assertEquals("not square: $b", b.width, b.height, 0.001f)
            assertTrue("tile larger than the frame: $b", b.width <= w && b.height <= h)
        }
        // Every pixel is in at least one square tile (the grid must not leave seams; the whole
        // frame pass above trivially covers everything and is not counted here).
        val grid = passes.drop(1)
        for (y in 0 until h) for (x in 0 until w) {
            if (grid.none { it.contains(x + 0.5f, y + 0.5f) }) fail("($x, $y) is not covered in ${w}x$h")
        }
        assertEquals("the last column is flush", w.toFloat(), passes.drop(1).maxOf { it.right }, 0.001f)
        assertEquals("the last row is flush", h.toFloat(), passes.drop(1).maxOf { it.bottom }, 0.001f)
    }

    @Test
    fun duplicatesAcrossTilesBecomeOneMarker() {
        val merged = ScreenObjects.merge(listOf(
            ScreenObjects.Proposal(Box(100f, 100f, 300f, 300f), 0.7f),
            ScreenObjects.Proposal(Box(101f, 99f, 299f, 301f), 0.9f),
        ), 1080, 2400, minSide = 48f)
        assertEquals(1, merged.size)
        assertEquals(0.9f, merged[0].score, 0.001f)
    }

    @Test
    fun theFullBoxBeatsItsCutTwin() {
        val full = Box(100f, 100f, 500f, 500f)
        val cut = Box(100f, 100f, 420f, 500f) // a tile edge clipped the right side
        val merged = ScreenObjects.merge(listOf(
            ScreenObjects.Proposal(cut, 0.95f, cut = true),
            ScreenObjects.Proposal(full, 0.55f, cut = false),
        ), 1080, 2400, minSide = 48f)
        assertEquals(1, merged.size)
        assertEquals(full, merged[0].box)
    }

    @Test
    fun aSmallCutPieceInsideAFullBoxIsDropped() {
        val full = Box(100f, 100f, 700f, 700f)
        val piece = Box(100f, 100f, 300f, 400f) // IoU about 0.17, but wholly inside the full box
        val merged = ScreenObjects.merge(listOf(
            ScreenObjects.Proposal(piece, 0.9f, cut = true),
            ScreenObjects.Proposal(full, 0.6f, cut = false),
        ), 1080, 2400, minSide = 48f)
        assertEquals(listOf(full), merged.map { it.box })
    }

    @Test
    fun anUncutSmallObjectInsideABigOneIsKept() {
        val big = Box(100f, 100f, 700f, 700f)
        val small = Box(150f, 150f, 300f, 300f) // a cup on a table: both are objects
        val merged = ScreenObjects.merge(listOf(
            ScreenObjects.Proposal(small, 0.9f, cut = false),
            ScreenObjects.Proposal(big, 0.6f, cut = false),
        ), 1080, 2400, minSide = 48f)
        assertEquals(2, merged.size)
    }

    @Test
    fun tinyAndHugeBoxesAreDropped() {
        val tiny = Box(100f, 100f, 120f, 160f) // 20 px wide, under the 48 px minimum
        val huge = Box(0f, 0f, 1000f, 2000f) // 77 % of the frame, a container rather than an object
        val found = Box(100f, 100f, 400f, 400f)
        val merged = ScreenObjects.merge(listOf(
            ScreenObjects.Proposal(tiny, 0.99f),
            ScreenObjects.Proposal(found, 0.8f),
            ScreenObjects.Proposal(huge, 0.98f),
        ), 1080, 2400, minSide = 48f)
        assertEquals(listOf(found), merged.map { it.box })
    }

    @Test
    fun keepsTheTwelveHighestScores() {
        val many = (0 until 20).map { i ->
            ScreenObjects.Proposal(Box(20f + i * 40f, 200f, 50f + i * 40f, 300f), 0.9f - i * 0.01f)
        }
        val merged = ScreenObjects.merge(many, 1080, 2400, minSide = 24f)
        assertEquals(ScreenObjects.MAX_MARKERS, merged.size)
        val scores = merged.map { it.score }
        assertEquals(scores.sortedDescending(), scores)
        assertEquals(0.9f, scores.first(), 0.001f)
    }

    @Test
    fun theSmallestMarkerContainingThePointWins() {
        val small = ScreenObjects.Marker(Box(100f, 100f, 200f, 200f), 0.7f)
        val large = ScreenObjects.Marker(Box(0f, 0f, 500f, 500f), 0.9f)
        assertEquals(small, ScreenObjects.hit(listOf(large, small), 150f, 150f))
        assertEquals(large, ScreenObjects.hit(listOf(large, small), 50f, 50f))
        assertNull(ScreenObjects.hit(listOf(small), 600f, 600f))
    }
}
