package org.quesel.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLine

class TextMetricsTest {
    private fun line(left: Float, top: Float, right: Float, height: Float) =
        TextLine("x", Quad(floatArrayOf(left, right, right, left), floatArrayOf(top, top, top + height, top + height)), 0.9f, FloatArray(0))

    @Test fun `the pitch is the distance between row centres`() {
        val block = TextBlock(listOf(line(0f, 100f, 500f, 50f), line(0f, 162f, 480f, 50f), line(0f, 224f, 300f, 50f)))
        assertEquals(62f, TextMetrics.pitch(block), 0.01f)
    }

    @Test fun `pieces of one row count as one row`() {
        val block = TextBlock(listOf(line(0f, 100f, 200f, 50f), line(260f, 103f, 500f, 48f), line(0f, 170f, 480f, 50f)))
        assertEquals(70f, TextMetrics.pitch(block), 2f)
    }

    @Test fun `one wide gap does not set the pitch`() {
        val tops = listOf(0f, 60f, 120f, 300f)
        assertEquals(60f, TextMetrics.pitch(TextBlock(tops.map { line(0f, it, 400f, 40f) })), 0.01f)
    }

    @Test fun `a single row has no pitch`() {
        assertEquals(0f, TextMetrics.pitch(TextBlock(listOf(line(0f, 0f, 400f, 40f)))), 0f)
    }

    @Test fun `spacing matches the pitch within limits`() {
        assertEquals(1.25f, TextMetrics.spacing(62.5f, 50f), 1e-6f)
        assertEquals(1f, TextMetrics.spacing(30f, 50f), 0f)
        assertEquals(2f, TextMetrics.spacing(300f, 50f), 0f)
        assertEquals(1f, TextMetrics.spacing(0f, 50f), 0f)
    }
}
