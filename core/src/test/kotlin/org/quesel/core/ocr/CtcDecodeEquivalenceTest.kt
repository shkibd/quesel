package org.quesel.core.ocr

import java.nio.FloatBuffer
import java.util.Random
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recognizer's new path (native/Kotlin argmax into [CtcScratch], then the same collapse
 * decoder) must produce exactly the text, confidence and character positions the old
 * FloatBuffer decoder produced. The old decoder is kept here as the reference.
 */
class CtcDecodeEquivalenceTest {
    private val dict = listOf("A", "B", "C", "AB", "D")
    private val image = ArgbImage(320, 120, IntArray(320 * 120) { 0xFF000000.toInt() })
    private val quad = Quad(floatArrayOf(10f, 300f, 295f, 5f), floatArrayOf(10f, 12f, 100f, 95f))

    @Test
    fun randomTensorsDecodeExactlyLikeTheFloatBufferImplementation() {
        val random = Random(71)
        repeat(60) { round ->
            val steps = 1 + random.nextInt(64)
            val classes = 2 + random.nextInt(8)
            val data = patternedTensor(random, steps, classes)
            val expected = oldDecode(FloatBuffer.wrap(data), steps, classes, quad)
            val actual = PaddleRecognizer(OcrNet { _, _ -> data to intArrayOf(steps, classes) }, dict)
                .recognize(image, listOf(quad))
            if (expected == null) {
                assertTrue("round $round: expected no line, got $actual", actual.isEmpty())
            } else {
                assertEquals("round $round: line count", 1, actual.size)
                assertEquals("round $round: text", expected.text, actual[0].text)
                assertEquals("round $round: confidence", expected.confidence, actual[0].confidence, 0f)
                assertTrue("round $round: positions", expected.charPos.contentEquals(actual[0].charPos))
            }
        }
    }

    @Test
    fun tieBreakingAndBlankOnlyInputAreUnchanged() {
        // All probabilities equal: the first class wins every step, so there is no text.
        val flat = FloatArray(20 * 6) { 0.5f }
        assertTrue(PaddleRecognizer(OcrNet { _, _ -> flat to intArrayOf(20, 6) }, dict)
            .recognize(image, listOf(quad)).isEmpty())
        // A one-step line whose best class maps to an empty dictionary entry emits no line either.
        val blank = FloatArray(5).also { it[2] = 0.9f }
        assertTrue(PaddleRecognizer(OcrNet { _, _ -> blank to intArrayOf(1, 5) }, listOf("A", "", "B"))
            .recognize(image, listOf(quad)).isEmpty())
    }

    @Test
    fun classifyGrowsTheScratchInsteadOfOverflowing() {
        val steps = 300
        val classes = 3
        val data = FloatArray(steps * classes) { if (it % classes == 1) 0.8f else 0.1f }
        val scratch = CtcScratch(4)
        val n = OcrNet { _, _ -> data to intArrayOf(steps, classes) }.classify(FloatArray(0), intArrayOf(1), scratch)
        assertEquals(steps, n)
        assertTrue(scratch.ids.size >= steps)
        for (t in 0 until steps) {
            assertEquals(1, scratch.ids[t])
            assertEquals(0.8f, scratch.scores[t], 0f)
        }
    }

    /** Mostly one-hot rows with some repeated classes, so runs and blanks both occur. */
    private fun patternedTensor(random: Random, steps: Int, classes: Int): FloatArray {
        val data = FloatArray(steps * classes)
        var chosen = 0
        for (time in 0 until steps) {
            if (random.nextInt(4) != 0) chosen = random.nextInt(classes)
            for (c in 0 until classes) data[time * classes + c] = random.nextFloat() * 0.4f
            data[time * classes + chosen] = 0.9f
        }
        // A couple of exact ties: the old decoder keeps the lower class on equal values.
        if (steps > 2) {
            val row = steps / 2
            for (c in 0 until classes) data[row * classes + c] = 0.25f
        }
        return data
    }

    /** The decoder exactly as it was before the native argmax (copied from the pre-change file). */
    private fun oldDecode(buffer: FloatBuffer, steps: Int, classes: Int, quad: Quad): TextLine? {
        val text = StringBuilder()
        var positions = FloatArray(max(1, steps))
        var characterCount = 0
        var emittedCharacters = 0
        var confidenceSum = 0.0
        var previousClass = 0
        var runStart = -1
        var runMax = 0.0f

        fun characterFor(classIndex: Int): String? = when {
            classIndex <= 0 -> null
            classIndex <= dict.size -> dict[classIndex - 1]
            classIndex == dict.size + 1 -> " "
            else -> null
        }

        fun emitRun(end: Int) {
            val character = characterFor(previousClass)
            if (character != null && character.isNotEmpty()) {
                text.append(character)
                val centre = (runStart + end - 1) * 0.5
                val position = ((centre + 0.5) / steps).toFloat()
                val required = characterCount + character.length
                if (required > positions.size) {
                    positions = positions.copyOf(max(required, positions.size * 2))
                }
                for (i in 0 until character.length) positions[characterCount++] = position
                emittedCharacters++
                confidenceSum += runMax
            }
        }

        for (time in 0 until steps) {
            val offset = time * classes
            var bestClass = 0
            var bestProbability = buffer.get(offset)
            for (classIndex in 1 until classes) {
                val probability = buffer.get(offset + classIndex)
                if (probability > bestProbability) {
                    bestProbability = probability
                    bestClass = classIndex
                }
            }
            if (bestClass != previousClass) {
                if (previousClass != 0 && runStart >= 0) emitRun(time)
                if (bestClass != 0) {
                    runStart = time
                    runMax = bestProbability
                } else {
                    runStart = -1
                }
            } else if (bestClass != 0 && bestProbability > runMax) {
                runMax = bestProbability
            }
            previousClass = bestClass
        }
        if (previousClass != 0 && runStart >= 0) emitRun(steps)
        if (characterCount == 0) return null
        return TextLine(
            text.toString(),
            quad,
            (confidenceSum / emittedCharacters).toFloat(),
            positions.copyOf(characterCount),
        )
    }
}
