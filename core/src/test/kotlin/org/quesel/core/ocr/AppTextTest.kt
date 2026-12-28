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

    private fun at(text: String, l: Float, t: Float, r: Float) =
        TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, t + 50, t + 50)), 1f, FloatArray(0))

    @Test fun `a paragraph the app placed only in part is left to OCR`() {
        val heading = at("Schlesien", 40f, 20f, 300f)
        val other = at("Der nächste Absatz.", 40f, 400f, 500f)
        val lines = listOf(heading, at("schlesisch", 100f, 120f, 300f), at("Oder", 100f, 260f, 200f), other)
        // The words between the links: over the rows at 120 and 190, the one at 260 follows them.
        assertEquals(listOf(heading, other), AppText.solid(lines, listOf(floatArrayOf(40f, 120f, 900f, 240f))))
        assertEquals(lines, AppText.solid(lines, emptyList()))
    }

    @Test
    fun rowsScrolledAwayAreDropped() {
        // As Settings on Android 16 reported them once their list had moved on.
        val gone = listOf(line("Apps", 168f, 77f, 246f, 232f), line("Recent apps, default apps", 168f, 117f, 496f, 232f),
            line("Notifications", 168f, 231f, 366f, 232f))
        for (l in gone) assertEquals(l.text, 0, AppText.whole(listOf(l)).size)
        val there = listOf(line("Security and privacy", 168f, 1592f, 477f, 1627f), line("•", 32f, 154f, 44f, 202f), line("100%", 168f, 1184f, 237f, 1224f),
            line("ill", 0f, 0f, 24f, 46f), line("設定を開く", 0f, 0f, 200f, 46f))
        for (l in there) assertEquals(l.text, 1, AppText.whole(listOf(l)).size)
    }

    @Test
    fun aRowCutByTheEdgeOfItsListIsDroppedAndASmallOneInsideIsNot() {
        val cut = line("as unread on reader screen", 61f, 56f, 600f, 74f)
        val next = line("@spacecowboy in #1284", 61f, 74f, 447f, 122f)
        assertEquals(listOf(next), AppText.whole(listOf(cut, next)))
        val rows = listOf(line("A large heading", 0f, 0f, 400f, 60f), line("small print", 0f, 60f, 120f, 84f), line("Another heading", 0f, 84f, 400f, 144f))
        assertEquals(rows, AppText.whole(rows))
    }
}
