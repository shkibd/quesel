package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppTextTest {
    private fun line(text: String, l: Float, t: Float, r: Float, b: Float) =
        TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)), 0.9f,
            FloatArray(text.length) { (it + 0.5f) / text.length })

    @Test
    fun dedupeKeepsTheLongestCopyOfAContainer() {
        val short = line("Hello", 10f, 10f, 110f, 40f)
        val long = line("Hello world", 10f, 10f, 210f, 40f)
        val out = AppText.dedupe(listOf(short, long))
        assertEquals(listOf("Hello world"), out.map { it.text })
    }

    @Test
    fun dedupeKeepsLinesThatOnlyPartlyOverlap() {
        val a = line("left", 0f, 0f, 100f, 30f)
        val b = line("right", 60f, 0f, 160f, 30f) // 40 % of b is under a: below the 70 % rule
        assertEquals(2, AppText.dedupe(listOf(a, b)).size)
    }

    @Test
    fun coveredUsesTheMergeThreshold() {
        val app = listOf(line("Hello world", 10f, 10f, 210f, 40f))
        val inside = Quad(floatArrayOf(20f, 60f, 60f, 20f), floatArrayOf(15f, 15f, 35f, 35f))
        val outside = Quad(floatArrayOf(300f, 340f, 340f, 300f), floatArrayOf(15f, 15f, 35f, 35f))
        assertTrue(AppText.covered(app, inside))
        assertFalse(AppText.covered(app, outside))
    }

    @Test
    fun mergeKeepsOcrTextOnlyWhereTheAppTextDoesNotCoverIt() {
        val app = listOf(line("App text", 0f, 0f, 100f, 30f))
        val under = line("OCR under the app text", 0f, 0f, 100f, 30f)
        val beside = line("OCR in a picture", 200f, 0f, 320f, 30f)
        val out = AppText.merge(app, listOf(under, beside))
        assertEquals(listOf("App text", "OCR in a picture"), out.map { it.text })
    }

    @Test
    fun mergeWithoutAppTextIsJustTheOcrLines() {
        val ocr = listOf(line("only OCR", 0f, 0f, 100f, 30f))
        assertEquals(ocr, AppText.merge(emptyList(), ocr))
    }
}
