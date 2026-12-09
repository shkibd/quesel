package org.quesel.core.verify.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.AppText
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import java.util.Random

/**
 * Verification of the `AppText` extraction (commit d61066d): the pure box/merge rules now in
 * `core` must give exactly the results of the base `ScreenText` private functions they replaced.
 * The base functions are copied here from `17d54e6:app/.../capture/ScreenText.kt`.
 */
class AppTextBaseEquivalenceTest {
    // ---- base implementation, copied from 17d54e6 ----

    private fun baseCovers(p: FloatArray, q: FloatArray, frac: Float): Boolean {
        val w = minOf(p[2], q[2]) - maxOf(p[0], q[0])
        val h = minOf(p[3], q[3]) - maxOf(p[1], q[1])
        if (w <= 0 || h <= 0) return false
        return w * h >= frac * (q[2] - q[0]) * (q[3] - q[1])
    }

    private fun baseCovers(a: TextLine, b: TextLine, frac: Float) = baseCovers(a.quad.bounds(), b.quad.bounds(), frac)

    private fun baseDedupe(lines: List<TextLine>): List<TextLine> {
        val kept = ArrayList<TextLine>()
        for (l in lines.sortedByDescending { it.text.length }) if (kept.none { baseCovers(it, l, 0.7f) }) kept += l
        return kept.sortedWith(compareBy({ it.quad.bounds()[1] }, { it.quad.bounds()[0] }))
    }

    private fun baseMerge(app: List<TextLine>, ocr: List<TextLine>): List<TextLine> =
        if (app.isEmpty()) ocr else app + ocr.filter { o -> app.none { baseCovers(it, o, 0.4f) } }

    // ---- fixtures ----

    private fun line(text: String, l: Float, t: Float, r: Float, b: Float) = TextLine(
        text,
        Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)),
        0.9f,
        FloatArray(text.length) { (it + 0.5f) / text.length },
    )

    private fun randomLine(rnd: Random, alphabet: String): TextLine {
        val text = buildString { repeat(1 + rnd.nextInt(24)) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
        val l = rnd.nextInt(-50, 400).toFloat()
        val t = rnd.nextInt(-50, 400).toFloat()
        val w = rnd.nextInt(1, 300).toFloat()
        val h = rnd.nextInt(1, 120).toFloat()
        return line(text, l, t, l + w, t + h)
    }

    @Test
    fun coversMatchesTheBaseFormulaForRandomBoxes() {
        val rnd = Random(41)
        repeat(2000) {
            val p = floatArrayOf(
                rnd.nextInt(-100, 500).toFloat(), rnd.nextInt(-100, 500).toFloat(),
                rnd.nextInt(-100, 500).toFloat(), rnd.nextInt(-100, 500).toFloat(),
            )
            val q = floatArrayOf(
                rnd.nextInt(-100, 500).toFloat(), rnd.nextInt(-100, 500).toFloat(),
                rnd.nextInt(-100, 500).toFloat(), rnd.nextInt(-100, 500).toFloat(),
            )
            // Normalise to left-top-right-bottom so the boxes are real rectangles.
            val pn = floatArrayOf(minOf(p[0], p[2]), minOf(p[1], p[3]), maxOf(p[0], p[2]), maxOf(p[1], p[3]))
            val qn = floatArrayOf(minOf(q[0], q[2]), minOf(q[1], q[3]), maxOf(q[0], q[2]), maxOf(q[1], q[3]))
            for (frac in listOf(0.4f, 0.7f, 0.25f)) {
                assertEquals("$pn covers $qn at $frac", baseCovers(pn, qn, frac), AppText.covers(pn, qn, frac))
            }
        }
    }

    @Test
    fun dedupeMatchesTheBaseOrderingAndOverlapRule() {
        val rnd = Random(7)
        val alphabet = "abcdefghij ABCDEFG"
        repeat(300) {
            val lines = List(rnd.nextInt(0, 40)) { randomLine(rnd, alphabet) }
            val expected = baseDedupe(lines).map { it.text }
            val actual = AppText.dedupe(lines).map { it.text }
            assertEquals("dedupe of ${lines.size} lines", expected, actual)
        }
    }

    @Test
    fun mergeMatchesTheBaseCoverageRule() {
        val rnd = Random(99)
        val alphabet = "hello WORLD 123"
        repeat(300) {
            val app = List(rnd.nextInt(0, 15)) { randomLine(rnd, alphabet) }
            val ocr = List(rnd.nextInt(0, 20)) { randomLine(rnd, alphabet) }
            assertEquals(
                "merge of ${app.size} app and ${ocr.size} ocr lines",
                baseMerge(app, ocr).map { it.text },
                AppText.merge(app, ocr).map { it.text },
            )
        }
    }

    @Test
    fun coveredMatchesTheBaseThreshold() {
        val rnd = Random(5)
        repeat(500) {
            val app = List(rnd.nextInt(0, 8)) { randomLine(rnd, "abc") }
            val l = rnd.nextInt(-50, 400).toFloat()
            val t = rnd.nextInt(-50, 400).toFloat()
            val box = Quad(
                floatArrayOf(l, l + rnd.nextInt(1, 200), l + rnd.nextInt(1, 200), l),
                floatArrayOf(t, t, t + rnd.nextInt(1, 100), t + rnd.nextInt(1, 100)),
            )
            val q = box.bounds()
            val expected = app.any { baseCovers(it.quad.bounds(), q, 0.4f) }
            assertEquals("covered($box)", expected, AppText.covered(app, box))
        }
    }

    @Test
    fun mergeWithoutAppTextReturnsTheOcrListUnchanged() {
        val ocr = listOf(line("only OCR", 0f, 0f, 100f, 30f))
        assertEquals(ocr, AppText.merge(emptyList(), ocr))
    }

    @Test
    fun dedupeKeepsTheLongestOfTwoContainersRegardlessOfInputOrder() {
        val short = line("Hello", 10f, 10f, 110f, 40f)
        val long = line("Hello world", 10f, 10f, 210f, 40f)
        assertEquals(listOf("Hello world"), AppText.dedupe(listOf(short, long)).map { it.text })
        assertEquals(listOf("Hello world"), AppText.dedupe(listOf(long, short)).map { it.text })
    }

    @Test
    fun coversIsNotReflexiveForAnEmptyBox() {
        val empty = floatArrayOf(10f, 10f, 10f, 30f)
        assertFalse(AppText.covers(empty, floatArrayOf(0f, 0f, 10f, 10f), 0.4f))
        assertTrue(AppText.covers(floatArrayOf(0f, 0f, 100f, 100f), floatArrayOf(10f, 10f, 20f, 20f), 0.4f))
    }
}
