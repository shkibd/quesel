package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage

/** Where the detector looks and how its answers become one box per thing, without a model. */
class ObjectBoxesTest {
    private fun merged(vararg found: ObjectBoxes.Proposal) = ObjectBoxes.merge(found.toList(), 1080, 2400)

    @Test
    fun theSquaresCoverTheWholeLength() {
        for (length in listOf(800, 801, 1640, 2400)) {
            val starts = ObjectBoxes.starts(length, 800, 600)
            assertEquals(0, starts.first()); assertEquals("flush with the end", length - 800, starts.last())
            assertTrue("no gap in $length", starts.zipWithNext().all { (a, b) -> b - a in 1..600 })
        }
    }

    @Test
    fun aBoxFromATileComesBackInFramePixels() {
        // Only the last tile sees something: at the cell in the middle of its input.
        val passes = 4
        var pass = 0
        val search = ObjectBoxes.Search(ArgbImage(1080, 2400, IntArray(1080 * 2400) { -1 }))
        search.jobs {
            pass++
            listOf(1600, 400, 100, 25).flatMap { n ->
                val cls = FloatArray(n * 80)
                if (pass == passes && n == 100) cls[(5 * 10 + 5) * 80] = 0.9f
                listOf(cls to intArrayOf(n, 80), FloatArray(n * 32) to intArrayOf(n, 32))
            }
        }.forEach { it() }
        assertEquals("the whole frame and three tiles", passes, pass)
        // Cell (5, 5) of stride 32 is at 176 of 320, and equal bins mean 3.5 strides to each side.
        val b = search.boxes().single().box
        assertEquals(176 * 3.375f, b.centerX, 0.5f); assertEquals(1320 + 176 * 3.375f, b.centerY, 0.5f)
        assertEquals(2 * 3.5f * 32 * 3.375f, b.width, 0.5f)
    }

    @Test
    fun theFullBoxBeatsItsCutTwin() {
        val full = Box(100f, 100f, 500f, 500f)
        val kept = merged(ObjectBoxes.Proposal(Box(100f, 100f, 420f, 500f), 0.95f, cut = true), ObjectBoxes.Proposal(full, 0.55f))
        assertEquals(listOf(full), kept.map { it.box })
    }

    @Test
    fun aSmallCutPieceInsideAFullBoxIsDroppedAndAWholeThingInsideItStays() {
        val full = Box(100f, 100f, 700f, 700f)
        val inner = Box(100f, 100f, 300f, 400f)
        assertEquals(listOf(full), merged(ObjectBoxes.Proposal(inner, 0.9f, cut = true), ObjectBoxes.Proposal(full, 0.6f)).map { it.box })
        assertEquals("a cup on a table", 2, merged(ObjectBoxes.Proposal(inner, 0.9f), ObjectBoxes.Proposal(full, 0.6f)).size)
    }

    @Test
    fun tinyAndHugeBoxesAreDroppedAndTheBestTwelveKept() {
        assertTrue(merged(ObjectBoxes.Proposal(Box(100f, 100f, 150f, 400f), 0.99f), ObjectBoxes.Proposal(Box(0f, 0f, 1080f, 2100f), 0.98f)).isEmpty())
        val many = Array(20) { i -> ObjectBoxes.Proposal(Box(20f, i * 110f, 140f, i * 110f + 105f), 0.5f + i * 0.01f) }
        val scores = merged(*many).map { it.score }
        assertEquals(12, scores.size); assertEquals(0.69f, scores.first(), 0.001f); assertEquals(scores.sortedDescending(), scores)
    }
}
