package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObjectMaskTest {
    private fun mask(w: Int, h: Int, inside: (Int, Int) -> Boolean) =
        ObjectMask.of(FloatArray(w * h) { if (inside(it % w, it / w)) 1f else -1f }, w, h)

    @Test
    fun keepsTheLargestPartOnly() {
        val m = checkNotNull(mask(30, 20) { x, y -> (x in 1..3 && y in 1..3) || (x in 10..19 && y in 5..14) })
        assertEquals(100, m.area)
        assertEquals(listOf(10, 5, 20, 15), listOf(m.left, m.top, m.right, m.bottom))
        assertTrue(m[10, 5]); assertFalse(m[2, 2]); assertFalse(m[-1, 0]); assertFalse(m[30, 0])
    }

    @Test
    fun comparesMasks() {
        val a = checkNotNull(mask(30, 20) { x, y -> x in 0..9 && y in 0..9 })
        val b = checkNotNull(mask(30, 20) { x, y -> x in 5..14 && y in 0..9 })
        assertEquals(50, a.shared(b))
        assertEquals(50f / 150f, a.iou(b), 1e-6f)
        assertEquals(1f, a.iou(a), 0f)
    }

    @Test
    fun edgeCellsAreThoseWithAnOutsideNeighbour() {
        var n = 0
        checkNotNull(mask(10, 10) { x, y -> x in 2..6 && y in 2..6 }).forEachEdge { _, _ -> n++ }
        assertEquals(16, n)
    }

    @Test
    fun emptyIsNull() = assertNull(mask(10, 10) { _, _ -> false })
}
