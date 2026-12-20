package org.quesel.core.ocr

import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadOrderTest {
    private val random = Random(774)
    private fun quad() = Quad(FloatArray(4) { random.nextFloat() * 2000 }, FloatArray(4) { random.nextFloat() * 2000 })

    @Test fun orderMatchesStableWidthSort() {
        for (n in listOf(0, 1, 2, 8, 63, 512)) {
            val tied = quad()
            val quads = List(n) { if (it % 3 == 0) tied else quad() }
            val expected = quads.indices.sortedByDescending { PaddleRecognizer.recWidth(quads[it]) }
            assertEquals(expected, PaddleRecognizer.readOrder(quads))
        }
    }

    @Test fun blockBoundsIncludeAllCorners() {
        assertArrayEquals(FloatArray(4), TextBlock(emptyList()).bounds(), 0f)
        for (n in 1..64) {
            val lines = List(n) { TextLine("", quad(), 1f, FloatArray(0)) }
            val xs = lines.flatMap { it.quad.xs.asList() }
            val ys = lines.flatMap { it.quad.ys.asList() }
            val expected = floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
            assertArrayEquals(expected, TextBlock(lines).bounds(), 0f)
        }
    }
}
