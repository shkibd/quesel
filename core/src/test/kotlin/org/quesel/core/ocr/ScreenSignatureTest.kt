package org.quesel.core.ocr

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenSignatureTest {
    @Test
    fun oneOrTwoCellsAreNotAChange() {
        val a = intArrayOf(10, 20, 30, 40, 50, 60)
        assertFalse(ScreenSignature.meaningful(a, intArrayOf(10, 20, 30, 40, 200, 200)))
    }

    @Test
    fun aFewCellsAreAChange() {
        val a = intArrayOf(10, 20, 30, 40, 50, 60)
        assertTrue(ScreenSignature.meaningful(a, intArrayOf(200, 200, 200, 200, 50, 60)))
    }

    @Test
    fun smallNoiseDoesNotCount() {
        val a = intArrayOf(100, 100, 100, 100, 100, 100)
        // A difference of one unit per cell (compression noise) is below the threshold.
        assertFalse(ScreenSignature.meaningful(a, IntArray(6) { 101 }))
    }

    @Test
    fun differentGridsAreAChange() {
        assertTrue(ScreenSignature.meaningful(intArrayOf(1, 2), intArrayOf(1, 2, 3)))
    }

    @Test
    fun signatureAveragesRowsIntoColumns() {
        // Eight rows, four pixels wide, two grid rows of four: white on top, black below.
        val rows = Array(8) { y -> IntArray(4) { if (y < 4) -1 else 0 } }
        val out = ScreenSignature.of(4, 8, skipTop = 0, rowPx = 4, cols = 2) { y -> rows[y] }
        assertArrayEquals(intArrayOf(255, 255, 0, 0), out)
    }
}
