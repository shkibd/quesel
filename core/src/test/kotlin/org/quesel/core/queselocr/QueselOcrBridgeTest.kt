package org.quesel.core.queselocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.geom.Quad
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.OcrTextWords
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
