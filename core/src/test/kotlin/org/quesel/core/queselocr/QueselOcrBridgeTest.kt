package org.quesel.core.queselocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.OcrTextWords
import org.quesel.core.ocr.TextLine
import org.quesel.core.ocr.TextRows
import org.quesel.core.settings.OcrSpeed

class QueselOcrBridgeTest {
    private fun stages() = QueselOcrStageTimes(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0)

    private fun quad(l: Float, t: Float, r: Float, b: Float) =
        Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b))

    @Test
    fun speedMapsToItsProfileFile() {
        assertEquals("fast", QueselOcrBridge.profileFor(OcrSpeed.FAST))
        assertEquals("best", QueselOcrBridge.profileFor(OcrSpeed.BALANCED))
        assertEquals("accurate", QueselOcrBridge.profileFor(OcrSpeed.ACCURATE))
        assertEquals("profiles/fast.txt", QueselOcrBridge.profilePath(OcrSpeed.FAST))
        assertEquals("profiles/best.txt", QueselOcrBridge.profilePath(OcrSpeed.BALANCED))
        assertEquals("profiles/accurate.txt", QueselOcrBridge.profilePath(OcrSpeed.ACCURATE))
    }

    @Test
    fun aPartOfAScreenIsPaddedUntilItIsNoPhoto() {
        // Long enough as it is, wide or tall.
        assertEquals(586 to 300, QueselOcrBridge.asScreen(586, 300, OcrSpeed.BALANCED))
        assertEquals(500 to 1200, QueselOcrBridge.asScreen(500, 1200, OcrSpeed.BALANCED))
        for ((speed, limit) in listOf(OcrSpeed.FAST to 1.6, OcrSpeed.BALANCED to 1.8, OcrSpeed.ACCURATE to 1.8)) {
            for ((w, h) in listOf(586 to 404, 400 to 586, 80 to 60, 300 to 300, 500 to 294)) {
                val (pw, ph) = QueselOcrBridge.asScreen(w, h, speed)
                assertTrue("$w x $h: $pw x $ph", pw >= w && ph >= h && (pw == w || ph == h))
                assertTrue("$w x $h: $pw x $ph", maxOf(pw, ph) >= limit * minOf(pw, ph) && maxOf(pw, ph) <= 960)
            }
            // The engine would make this one smaller.
            assertEquals(800 to 700, QueselOcrBridge.asScreen(800, 700, speed))
        }
        assertEquals(500 to 294, QueselOcrBridge.asScreen(500, 294, OcrSpeed.FAST))
    }

    @Test
    fun maxSideScalesTheImageAndQuadsMapBack() {
        val same = QueselOcrBridge.scaled(800, 600, 1600)
        assertEquals(800, same.width)
        assertEquals(600, same.height)
        assertEquals(1f, same.toSourceX)
        assertEquals(1f, same.toSourceY)

        val scaled = QueselOcrBridge.scaled(2000, 1000, 1000)
        assertEquals(1000, scaled.width)
        assertEquals(500, scaled.height)
        assertEquals(2f, scaled.toSourceX)
        assertEquals(2f, scaled.toSourceY)
        val q = QueselOcrBridge.scaleQuad(quad(10f, 20f, 30f, 40f), scaled.toSourceX, scaled.toSourceY)
        assertTrue(q.xs.contentEquals(floatArrayOf(20f, 60f, 60f, 20f)))
        assertTrue(q.ys.contentEquals(floatArrayOf(40f, 40f, 80f, 80f)))

        // A tall image is bounded by its longest side.
        val tall = QueselOcrBridge.scaled(1000, 4000, 1600)
        assertEquals(400, tall.width)
        assertEquals(1600, tall.height)
        assertEquals(2.5f, tall.toSourceX)
        assertEquals(2.5f, tall.toSourceY)
    }

    @Test
    fun scaleImageResizesAndLeavesFittingImagesAlone() {
        val pixels = intArrayOf(
            0xFFFF0000.toInt(), 0xFF00FF00.toInt(),
            0xFF0000FF.toInt(), 0xFFFFFFFF.toInt(),
        )
        val img = ArgbImage(2, 2, pixels)
        val same = QueselOcrBridge.scaled(2, 2, 10)
        assertTrue(img === QueselOcrBridge.scaleImage(img, same))
        val half = QueselOcrBridge.scaleImage(img, QueselOcrBridge.scaled(2, 2, 1))
        // 2x2 -> 1x1: the target pixel blends between the four source pixels.
        assertEquals(1, half.width)
        assertEquals(1, half.height)
        assertEquals(1, half.pixels.size)
        // Green and blue are blended; not checking a channel at rounding boundaries.
        assertEquals(0x7F.toDouble(), ((half.pixels[0] ushr 8) and 0xFF).toDouble(), 2.0)
    }

    @Test
    fun convertScalesLinesAppliesSkipAndFillsCharPositions() {
        val lineQuad = quad(10f, 20f, 110f, 40f)
        val words = listOf(
            QueselOcrWord("Hi", quad(10f, 20f, 30f, 40f), 0.9f),
            QueselOcrWord("there", quad(60f, 20f, 110f, 40f), 0.8f),
        )
        val result = QueselOcrResult(
            200, 100, listOf(
                QueselOcrLine("Hi there", lineQuad, 0.85f, words),
                QueselOcrLine("skip me", quad(0f, 60f, 50f, 80f), 0.99f, emptyList()),
            ), emptyList(), stages(),
        )
        val scale = QueselOcrBridge.scaled(200, 100, 100)
        val skipped = ArrayList<String>()
        val lines = QueselOcrBridge.convert(result, scale) { q ->
            if (scale.toSourceX != 1f && q.bounds()[1] > 50f) { skipped.add("bottom"); true } else false
        }
        assertEquals(1, lines.size)
        assertEquals("Hi there", lines[0].text)
        assertEquals(0.85f, lines[0].confidence)
        // The input was 200x100 scaled to 100x50, so source boxes are twice the engine's.
        assertEquals(20f, lines[0].quad.bounds()[0])
        assertEquals(220f, lines[0].quad.bounds()[2])
        assertEquals(listOf("bottom"), skipped)

        val pos = lines[0].charPos
        assertEquals("Hi there".length, pos.size)
        assertEquals(0f, pos[0], 0.25f)
        assertEquals(1f, pos[pos.size - 1], 0.25f)
        for (i in 0 until pos.size - 1) assertTrue(pos[i] <= pos[i + 1] + 1e-4f)

        // The word boxes derived from charPos keep both words separate at their real edges.
        val derived = OcrTextWords.words(lines)
        assertEquals(listOf("Hi", "there"), derived.map { it.text })
        assertTrue(derived[0].right <= derived[1].left + 1e-4f)
    }

    @Test
    fun characterPositionsFollowASlantedLine() {
        // A 200 x 40 line at 45 degrees with words over its first and last 40 %: on the page their
        // x ranges come close, along the text they are 40 px apart.
        val c = 0.70710677f
        fun piece(from: Float, to: Float) = Quad(
            floatArrayOf(from * c, to * c, to * c - 40 * c, from * c - 40 * c), floatArrayOf(from * c, to * c, to * c + 40 * c, from * c + 40 * c))
        val line = QueselOcrLine("ab cd", piece(0f, 200f), 0.9f,
            listOf(QueselOcrWord("ab", piece(0f, 80f), 0.9f), QueselOcrWord("cd", piece(120f, 200f), 0.9f)))
        val pos = QueselOcrBridge.charPositions(line, line.quad)
        val want = floatArrayOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f)
        for (i in want.indices) assertEquals("character $i", want[i], pos[i], 0.001f)
    }

    /** The words of [text], each found where the engine saw it: [seen] from left to right, as shares of a 1000 px line. */
    private fun rightToLeft(text: String, vararg seen: Triple<String, Float, Float>) {
        fun piece(a: Float, b: Float) = quad(a * 1000, 0f, b * 1000, 40f)
        val line = QueselOcrLine(text, piece(0f, 1f), 0.9f, seen.map { (w, a, b) -> QueselOcrWord(w, piece(a, b), 0.9f) })
        val read = TextLine(text, line.quad, 0.9f, QueselOcrBridge.charPositions(line, line.quad))
        for (words in listOf(OcrTextWords.words(listOf(read)).map { Triple(it.text, it.left, it.right) },
            TextRows.words(read).map { w -> w.quad.bounds().let { Triple(w.text, it[0], it[2]) } })) {
            assertEquals(text.split(' '), words.map { it.first })
            for ((word, left, right) in words) {
                val (_, a, b) = seen.first { it.first == word }
                assertEquals("$word starts", a * 1000, left, 50f); assertEquals("$word ends", b * 1000, right, 50f)
            }
        }
    }

    @Test
    fun wordsOfHebrewAndArabicLinesAreWhereTheyWereSeen() {
        rightToLeft("הגדרות ופרטיות", Triple("ופרטיות", 0f, 0.5f), Triple("הגדרות", 0.55f, 1f))
        rightToLeft("تنظیمات و حریم خصوصی", Triple("خصوصی", 0f, 0.28f), Triple("حریم", 0.31f, 0.52f), Triple("و", 0.56f, 0.6f), Triple("تنظیمات", 0.64f, 1f))
        // The foreign name keeps its own order inside the line.
        rightToLeft("פתח את Google Maps עכשיו", Triple("עכשיו", 0f, 0.2f), Triple("Google", 0.24f, 0.5f), Triple("Maps", 0.53f, 0.7f), Triple("את", 0.74f, 0.82f), Triple("פתח", 0.86f, 1f))
    }

    /** A 200 x 40 line with two words, read at [deg] degrees, in a box whose corners start at the page's top left. */
    private fun turnedLine(deg: Double): QueselOcrLine {
        val c = Math.round(Math.cos(Math.toRadians(deg))).toFloat(); val s = Math.round(Math.sin(Math.toRadians(deg))).toFloat()
        fun piece(from: Float, to: Float): Quad {
            val px = floatArrayOf(from, to, to, from); val py = floatArrayOf(-20f, -20f, 20f, 20f)
            return Quad(FloatArray(4) { 500 + px[it] * c - py[it] * s }, FloatArray(4) { 500 + px[it] * s + py[it] * c })
        }
        val b = piece(0f, 200f).bounds()
        return QueselOcrLine("ab cd", quad(b[0], b[1], b[2], b[3]), 0.9f,
            listOf(QueselOcrWord("ab", piece(0f, 80f), 0.9f), QueselOcrWord("cd", piece(120f, 200f), 0.9f)))
    }

    @Test
    fun linesThatRunDownUpOrUpsideDownKeepTheirDirection() {
        for (deg in listOf(0.0, 90.0, 180.0, 270.0)) {
            val line = turnedLine(deg)
            val out = QueselOcrBridge.convert(QueselOcrResult(1000, 1000, listOf(line), emptyList(), stages()), QueselOcrBridge.scaled(1000, 1000, 1000)).single()
            assertTrue("the same box at $deg", line.quad.bounds().contentEquals(out.quad.bounds()))
            assertEquals("$deg", Math.cos(Math.toRadians(deg)), Math.cos(out.quad.angle().toDouble()), 1e-5)
            assertEquals("$deg", Math.sin(Math.toRadians(deg)), Math.sin(out.quad.angle().toDouble()), 1e-5)
            assertEquals(40f, out.quad.height(), 0.01f)
            val want = floatArrayOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f)
            for (i in want.indices) assertEquals("character $i at $deg", want[i], out.charPos[i], 0.001f)
            val (first, second) = OcrTextWords.words(listOf(out))
            assertEquals("ab", first.text)
            val a = Math.toRadians(deg)
            val ahead = ((second.left + second.right) - (first.left + first.right)) / 2 * Math.cos(a) + ((second.top + second.bottom) - (first.top + first.bottom)) / 2 * Math.sin(a)
            assertEquals("the second word comes after the first at $deg", 100.0, ahead, 0.01)
        }
    }

    @Test
    fun convertWithNoScalingDoesNotMarkSkippedLines() {
        val result = QueselOcrResult(
            100, 50, listOf(QueselOcrLine("one", quad(1f, 2f, 50f, 20f), 0.9f, emptyList())),
            emptyList(), stages(),
        )
        val lines = QueselOcrBridge.convert(result, QueselOcrBridge.scaled(100, 50, 100))
        assertEquals(1, lines.size)
        assertFalse(lines[0].text.isEmpty())
        assertEquals(1f, lines[0].quad.xs[0])
    }
}
