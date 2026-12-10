package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Box

class ChipPlacementTest {
    // A 1080 px wide host whose free band ends at 2150, where the floating search bar starts.
    private val width = 1080f
    private val top = 300f
    private val bottom = 2150f
    private val m = 24f

    private fun chip(top: Float, size: Float = 250f, w: Float = 600f, h: Float = 144f) =
        ChipPlacement.Chip(Box(415f, top, 415f + size, top + size), w, h)

    @Test fun `a chip goes under its code when there is room`() {
        val (x, y) = ChipPlacement.place(listOf(chip(800f)), width, top, bottom, m).single()
        assertEquals(1050f + m, y)
        assertEquals(540f - 300f, x)
    }

    @Test fun `a code above the search bar gets its chip above it, not under the bar`() {
        val (_, y) = ChipPlacement.place(listOf(chip(1880f)), width, top, bottom, m).single()
        assertEquals(1880f - m - 144f, y)
        assertTrue(y + 144f <= bottom)
    }

    @Test fun `two codes close together do not stack their chips`() {
        // The phone's test screen: the upper chip sits between the codes, so the lower code's
        // chip has neither its below nor its above spot and goes over the code.
        val chips = listOf(chip(1838f, w = 858f), chip(1430f, w = 615f))
        val placed = ChipPlacement.place(chips, width, top, bottom, m)
        val boxes = chips.zip(placed).map { (c, p) -> Box(p.first, p.second, p.first + c.width, p.second + c.height) }
        assertEquals(1430f + 250f + m, placed[1].second) // the upper code keeps its natural spot
        assertFalse(boxes[0].iou(boxes[1]) > 0f)
        assertTrue(boxes.all { it.top >= top && it.bottom <= bottom })
        assertEquals(1838f + 125f - 72f, placed[0].second)
    }

    @Test fun `a code partly under the search bar still gets a chip inside the band`() {
        val (_, y) = ChipPlacement.place(listOf(chip(2050f, size = 300f)), width, top, bottom, m).single()
        assertTrue(y >= top && y + 144f <= bottom)
    }

    @Test fun `codes the panel covers completely leave the visible band to the others`() {
        // Both codes under a half-open panel whose top is at 1150: their chips stay beside them,
        // under the panel, instead of piling up on one spot above it.
        val placed = ChipPlacement.place(listOf(chip(1430f), chip(1838f)), width, top, 1150f, m)
        assertEquals(1430f + 250f + m, placed[0].second)
        assertEquals(1838f + 250f + m, placed[1].second)
    }

    @Test fun `a chip wider than the code stays inside the host's sides`() {
        val c = ChipPlacement.Chip(Box(980f, 800f, 1070f, 890f), 600f, 144f)
        val (x, _) = ChipPlacement.place(listOf(c), width, top, bottom, m).single()
        assertEquals(width - 600f - m, x)
    }
}
