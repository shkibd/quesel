package org.quesel.ui.lens

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CornerDragTest {
    private val rect = RectF(100f, 100f, 300f, 300f)
    private val corner = CornerDrag()

    @Test fun aTouchedCornerStaysWhereItIs() {
        assertTrue(corner.grab(rect, 290f, 310f, 40f))
        assertFalse(corner.drag(rect, 294f, 310f, slop = 8f, minSide = 24f))
        assertEquals(RectF(100f, 100f, 300f, 300f), rect)
        assertFalse("a touch is not a resize", corner.moved)
    }

    @Test fun theNearestCornerFollowsTheFinger() {
        assertTrue(corner.grab(rect, 290f, 110f, 40f))
        assertTrue(corner.drag(rect, 340f, 60f, slop = 8f, minSide = 24f))
        assertEquals(RectF(100f, 60f, 340f, 300f), rect)
        assertTrue("back within the slop it still follows", corner.drag(rect, 291f, 111f, slop = 8f, minSide = 24f))
        assertEquals(RectF(100f, 111f, 291f, 300f), rect)
    }

    @Test fun aSideNeverGetsShorterThanTheMinimum() {
        assertTrue(corner.grab(rect, 100f, 300f, 40f))
        corner.drag(rect, 500f, 0f, slop = 8f, minSide = 24f)
        assertEquals(RectF(276f, 100f, 300f, 124f), rect)
    }

    @Test fun aCancelledDragPutsTheRectangleBack() {
        assertTrue(corner.grab(rect, 100f, 100f, 40f))
        corner.drag(rect, 10f, 20f, slop = 8f, minSide = 24f)
        corner.restore(rect)
        assertEquals(RectF(100f, 100f, 300f, 300f), rect)
    }

    @Test fun awayFromTheCornersNothingIsHeld() {
        assertFalse(corner.grab(rect, 200f, 200f, 40f))
        assertFalse(corner.held)
    }
}
