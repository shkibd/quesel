package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine

class LocalOcrRowsTest {
    private fun line(x: Float, y: Float) = TextLine("word", Quad(floatArrayOf(x, x + 5, x + 5, x),
        floatArrayOf(y, y, y + 10, y + 10)), 1f, FloatArray(0))

    @Test fun tiesRemainStableAndHalfHeightStartsANewRow() {
        val a = line(12f, 0f)
        val b = line(12f, 0f)
        val c = line(6f, 4f)
        val d = line(3f, 5f)
        assertEquals(listOf(listOf(c, a, b), listOf(d)), LocalOcr.rows(listOf(d, c, a, b)))
    }
}
