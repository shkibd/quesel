package org.quesel.core.verify.capture

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.ScreenSignature
import java.util.Random
import kotlin.math.abs

/**
 * Verification of the `ScreenSignature` extraction (commit d61066d): the live-translation change
 * detector moved from `LiveTranslate` to `core`. The base `signature`/`meaningful` are copied
 * here from `17d54e6:app/.../capture/LiveTranslate.kt` (with the image replaced by a row
 * provider) and compared on random frames and parameters.
 */
class ScreenSignatureBaseEquivalenceTest {
    // ---- base implementation, copied from 17d54e6 (SIG_COLS/SIG_ROW_PX are parameters here) ----

    private fun baseSignature(
        width: Int,
        height: Int,
        skipTop: Int,
        rowPx: Int,
        cols: Int,
        row: (Int) -> IntArray,
    ): IntArray {
        val top = skipTop.coerceIn(0, height - 1)
        val rows = ((height - top) / rowPx).coerceIn(1, 256)
        val out = IntArray(rows * cols)
        val count = IntArray(out.size)
        val h = height - top
        var y = top
        while (y < height) {
            val line = row(y)
            val cellRow = ((y - top).toLong() * rows / h).toInt() * cols
            var x = 0
            while (x < width) {
                val p = line[x]
                val cell = cellRow + (x.toLong() * cols / width).toInt()
                out[cell] += (((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 + (p and 0xff) * 114) / 1000
                count[cell]++
                x += 2
            }
            y += 2
        }
        for (i in out.indices) if (count[i] > 0) out[i] /= count[i]
        return out
    }

    private fun baseMeaningful(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size) return true
        var changed = 0
        for (i in a.indices) if (abs(a[i] - b[i]) >= 3) changed++
        return changed >= 4
    }

    private fun randomPixels(rnd: Random, w: Int, h: Int): Array<IntArray> =
        Array(h) { IntArray(w) { rnd.nextInt() } }

    @Test
    fun signatureMatchesTheBaseGridOnRandomFrames() {
        val rnd = Random(1234)
        repeat(400) {
            val w = 1 + rnd.nextInt(120)
            val h = 1 + rnd.nextInt(120)
            val pixels = randomPixels(rnd, w, h)
            val skipTop = rnd.nextInt(-10, h + 10)
            val rowPx = 1 + rnd.nextInt(20)
            val cols = 1 + rnd.nextInt(24)
            val expected = baseSignature(w, h, skipTop, rowPx, cols) { y -> pixels[y] }
            val actual = ScreenSignature.of(w, h, skipTop, rowPx, cols) { y -> pixels[y] }
            assertArrayEquals("signature ${w}x$h skip=$skipTop row=$rowPx cols=$cols", expected, actual)
        }
    }

    @Test
    fun signatureHandlesTheClampBoundariesLikeTheBase() {
        val rnd = Random(8)
        for ((w, h) in listOf(1 to 1, 1 to 100, 100 to 1, 400 to 400, 3 to 5000)) {
            val pixels = randomPixels(rnd, w, h)
            for (skipTop in listOf(-100, 0, h / 2, h - 1, h, h + 100)) {
                for (rowPx in listOf(1, 2, 16, 5000)) {
                    val expected = baseSignature(w, h, skipTop, rowPx, 7) { y -> pixels[y] }
                    val actual = ScreenSignature.of(w, h, skipTop, rowPx, 7) { y -> pixels[y] }
                    assertArrayEquals("${w}x$h skip=$skipTop row=$rowPx", expected, actual)
                }
            }
        }
    }

    @Test
    fun meaningfulMatchesTheBaseThresholdOnRandomArrays() {
        val rnd = Random(77)
        repeat(2000) {
            val n = rnd.nextInt(1, 200)
            val a = IntArray(n) { rnd.nextInt(0, 256) }
            val b = IntArray(n) { i -> (a[i] + rnd.nextInt(-6, 7)).coerceIn(0, 255) }
            assertEquals("meaningful of $n cells", baseMeaningful(a, b), ScreenSignature.meaningful(a, b))
        }
        assertTrue(ScreenSignature.meaningful(intArrayOf(1, 2), intArrayOf(1, 2, 3)))
    }

    @Test
    fun meaningfulCountsFourChangedCellsAndIgnoresThree() {
        val a = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0)
        assertFalse("three changed cells are not a change", ScreenSignature.meaningful(a, intArrayOf(10, 10, 10, 0, 0, 0, 0, 0)))
        assertTrue("four changed cells are a change", ScreenSignature.meaningful(a, intArrayOf(10, 10, 10, 10, 0, 0, 0, 0)))
        assertFalse("a difference below 3 is noise", ScreenSignature.meaningful(a, intArrayOf(2, 2, 2, 2, 2, 2, 2, 2)))
    }

    @Test
    fun aBlinkingCursorIsNotAChangeOfTheRealGrid() {
        // 24 columns, 16 px rows: a full-width frame of 480x800, top 24 dp skipped.
        val w = 480
        val h = 800
        val row = IntArray(w) { 0xFF202020.toInt() }
        val a = ScreenSignature.of(w, h, skipTop = 72, rowPx = 16, cols = 24) { row }
        // A 4 px wide cursor in one 16 px row band: at most one grid cell changes.
        val cursor = ScreenSignature.of(w, h, skipTop = 72, rowPx = 16, cols = 24) { y ->
            if (y < 72 + 16) IntArray(w) { i -> if (i in 100..103) 0xFFF0F0F0.toInt() else 0xFF202020.toInt() } else row
        }
        // A changed cursor lights up at most two columns of one band: not a change.
        assertFalse(ScreenSignature.meaningful(a, cursor))
    }

    @Test
    fun ofRejectsImpossibleSizes() {
        for ((w, h) in listOf(0 to 10, 10 to 0, -1 to 10)) {
            val thrown = runCatching { ScreenSignature.of(w, h, 0, 16, 24) { IntArray(0) } }.exceptionOrNull()
            assertTrue("$w x $h must be rejected", thrown is IllegalArgumentException)
        }
        val thrown = runCatching { ScreenSignature.of(10, 10, 0, 0, 24) { IntArray(10) } }.exceptionOrNull()
        assertTrue("a zero cell size must be rejected", thrown is IllegalArgumentException)
    }
}
