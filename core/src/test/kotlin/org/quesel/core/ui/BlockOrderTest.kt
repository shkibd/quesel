package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class BlockOrderTest {
    private fun box(l: Float, t: Float, r: Float, b: Float) = floatArrayOf(l, t, r, b)

    @Test fun rowsTopToBottom() {
        val boxes = listOf(box(0f, 200f, 100f, 240f), box(0f, 0f, 100f, 40f), box(0f, 100f, 100f, 140f))
        assertEquals(listOf(1, 2, 0), BlockOrder.order(boxes))
    }

    @Test fun sameRowLeftToRight() {
        // A translated block and an untranslated label beside it on one row.
        val boxes = listOf(box(300f, 10f, 500f, 50f), box(0f, 0f, 250f, 60f))
        assertEquals(listOf(1, 0), BlockOrder.order(boxes))
    }

    @Test fun smallOverlapStartsANewRow() {
        val boxes = listOf(box(0f, 0f, 100f, 40f), box(200f, 35f, 300f, 75f))
        assertEquals(listOf(0, 1), BlockOrder.order(boxes))
    }

    @Test fun tallBlockAndLineInsideItsHeight() {
        // A three-line paragraph block, and a one-line label level with its middle line.
        val boxes = listOf(box(500f, 50f, 700f, 90f), box(0f, 0f, 400f, 150f))
        assertEquals(listOf(1, 0), BlockOrder.order(boxes))
    }

    @Test fun empty() { assertEquals(emptyList<Int>(), BlockOrder.order(emptyList())) }
}
