package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveRemapTest {
    private val cached = ImageBlock(0.1f, 0.2f, 0.4f, 0.5f, 0.05f, 0.06f)
    private val before = ScreenMapping(dx = 0f, dy = 0f, sx = 200f, sy = 400f)

    private fun placed(m: ScreenMapping) = cached.place(m.dx, m.dy, m.sx, m.sy)

    @Test
    fun anUnchangedSignatureOnTheSameBoundsKeepsTheBoxes() {
        assertNull(LiveRemap.of(before, blank = false, now = before))
    }

    @Test
    fun aMovedWindowShiftsTheCachedBoxes() {
        val moved = ScreenMapping(dx = 80f, dy = 30f, sx = 200f, sy = 400f)
        val now = requireNotNull(LiveRemap.of(before, blank = false, now = moved))
        val old = placed(before)
        val shifted = placed(now)
        assertEquals(old.left + 80f, shifted.left, 0f)
        assertEquals(old.top + 30f, shifted.top, 0f)
        assertEquals(old.right + 80f, shifted.right, 0f)
        assertEquals(old.bottom + 30f, shifted.bottom, 0f)
        // A move changes no size: the text metrics stay the same.
        assertEquals(old.lineH, shifted.lineH, 0f)
        assertEquals(old.pitch, shifted.pitch, 0f)
    }

    @Test
    fun aResizedWindowScalesTheCachedBoxes() {
        val resized = ScreenMapping(dx = 0f, dy = 0f, sx = 400f, sy = 800f)
        val now = requireNotNull(LiveRemap.of(before, blank = false, now = resized))
        val old = placed(before)
        val scaled = placed(now)
        assertEquals(old.left * 2f, scaled.left, 0f)
        assertEquals(old.top * 2f, scaled.top, 0f)
        assertEquals(old.right * 2f, scaled.right, 0f)
        assertEquals(old.bottom * 2f, scaled.bottom, 0f)
        assertEquals(old.lineH * 2f, scaled.lineH, 0f)
        assertEquals(old.pitch * 2f, scaled.pitch, 0f)
    }

    @Test
    fun aScrollThatClearedTheBoxesGetsThemBackAtTheSameGeometry() {
        requireNotNull(LiveRemap.of(before, blank = true, now = before))
    }

    @Test
    fun theFirstFrameHasNoPreviousGeometry() {
        requireNotNull(LiveRemap.of(null, blank = false, now = before))
    }
}
