package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrTextWordsTest {
    private fun line(text: String, l: Float, t: Float, r: Float, b: Float, positions: FloatArray = FloatArray(0)) =
        TextLine(text, Quad(floatArrayOf(l, r, r, l), floatArrayOf(t, t, b, b)), 0.99f, positions)

    @Test
    fun wordBoxesUseTheCharacterPositions() {
        val words = OcrTextWords.words(listOf(line("ab cd", 100f, 50f, 200f, 70f, floatArrayOf(0.1f, 0.3f, 0.5f, 0.8f, 1f))))
        assertEquals(listOf("ab", "cd"), words.map { it.text })
        assertEquals(100f, words[0].left, 0.001f); assertEquals(150f, words[0].right, 0.001f)
        assertEquals(150f, words[1].left, 0.001f); assertEquals(200f, words[1].right, 0.001f)
        assertEquals(50f, words[0].top, 0.001f); assertEquals(70f, words[0].bottom, 0.001f)
    }

    @Test
    fun wordBoxesFallBackToEvenSpacingWithoutPositions() {
        val words = OcrTextWords.words(listOf(line("abc de", 0f, 0f, 60f, 20f)))
        assertEquals(listOf("abc", "de"), words.map { it.text })
        assertEquals(0f, words[0].left, 0.001f); assertEquals(30f, words[0].right, 0.001f)
        assertEquals(40f, words[1].left, 0.001f); assertEquals(60f, words[1].right, 0.001f)
    }

    @Test
    fun offsetsMoveTheBoxesIntoTheRegion() {
        val words = OcrTextWords.words(listOf(line("a b", 10f, 20f, 30f, 40f, floatArrayOf(0.25f, 0.5f, 0.75f))), dx = 100f, dy = 200f)
        assertEquals(100f + 10f, words[0].left, 0.001f); assertEquals(100f + 20f, words[0].right, 0.001f)
        assertEquals(200f + 20f, words[0].top, 0.001f); assertEquals(200f + 40f, words[0].bottom, 0.001f)
    }

    @Test
    fun repeatedSpacesDoNotProduceEmptyWords() {
        val words = OcrTextWords.words(listOf(line("a  b", 0f, 0f, 40f, 10f)))
        assertEquals(listOf("a", "b"), words.map { it.text })
    }

    @Test
    fun wordsOfASlantedLineKeepItsSlant() {
        // 30 degrees: 100 along the text is (86.6, 50) on the page.
        val c = 0.8660254f; val s = 0.5f
        val quad = Quad(floatArrayOf(10f, 10f + 200 * c, 10f + 200 * c - 20 * s, 10f - 20 * s),
            floatArrayOf(20f, 20f + 200 * s, 20f + 200 * s + 20 * c, 20f + 20 * c))
        val words = OcrTextWords.words(listOf(TextLine("ab cd", quad, 0.9f, floatArrayOf(0.1f, 0.3f, 0.5f, 0.8f, 1f))), dx = 5f)
        val boxes = words.mapNotNull { it.turned }
        assertEquals(2, boxes.size)
        for (b in boxes) { assertEquals(100f, b.width, 0.01f); assertEquals(20f, b.height, 0.01f); assertEquals(Math.PI / 6, b.angle.toDouble(), 1e-4) }
        val second = boxes[1].corners()
        assertEquals("the second word starts halfway", 15f + 100 * c, second[0], 0.01f); assertEquals(20f + 100 * s, second[1], 0.01f)
        assertEquals("its bounds are the word's, not the line's", second[1], words[1].top, 0.01f)
        assertEquals(second[2], words[1].right, 0.01f)
    }

    @Test
    fun uprightWordsHaveNoTurnedBox() {
        assertEquals(listOf(null, null), OcrTextWords.words(listOf(line("ab cd", 0f, 0f, 60f, 20f))).map { it.turned })
    }

    @Test
    fun lineIndexFollowsReadingOrder() {
        val lower = line("lower", 0f, 100f, 50f, 120f)
        val upper = line("upper", 0f, 0f, 50f, 20f)
        val words = OcrTextWords.words(listOf(lower, upper))
        assertEquals(listOf("upper", "lower"), words.map { it.text })
        assertEquals(listOf(0, 1), words.map { it.line })
    }
}
