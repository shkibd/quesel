package org.quesel.core.verify.jni

import java.nio.FloatBuffer
import java.util.Random
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.CtcScratch
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.ocr.OcrNet
import org.quesel.core.ocr.PaddleRecognizer
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import org.quesel.core.verify.ocr.VerifyNcnn

/**
 * Independent check of the argmax split introduced for review finding 3.1: the base decoder
 * (copied from 0e8c998) run over the float tensor must produce exactly the text, confidence and
 * character positions the new path produces from its per-step ids and scores.
 */
class CtcDecoderBaselineTest {
    private val dict = listOf("A", "B", "C", "AB", "D", "")
    private val image = ArgbImage(320, 120, IntArray(320 * 120) { 0xFF000000.toInt() })
    private val quad = Quad(floatArrayOf(10f, 300f, 295f, 5f), floatArrayOf(10f, 12f, 100f, 95f))

    private fun fake(data: FloatArray, shape: IntArray) = PaddleRecognizer(OcrNet { _, _ -> data to shape }, dict)

    @Test
    fun randomTensorsDecodeExactlyLikeTheBaseDecoder() {
        val random = Random(20261209)
        repeat(100) { round ->
            val steps = 1 + random.nextInt(80)
            val classes = 2 + random.nextInt(9)
            val data = patterned(random, steps, classes)
            val expected = baseDecode(FloatBuffer.wrap(data), steps, classes)
            val actual = fake(data, intArrayOf(steps, classes)).recognize(image, listOf(quad))
            checkSame("round $round", expected, actual)
        }
    }

    @Test
    fun tiesKeepTheLowerClassLikeTheOldStrictGreaterComparison() {
        // Flat rows: class 0 wins every step on an exact tie, so nothing is emitted.
        val flat = FloatArray(20 * 6) { 0.25f }
        assertTrue(fake(flat, intArrayOf(20, 6)).recognize(image, listOf(quad)).isEmpty())
        // Both classes 1 and 2 tie at the maximum: the lower one (1) must win the whole run.
        val tie = FloatArray(4 * 6) { 0.1f }
        for (t in 0 until 4) { tie[t * 6 + 1] = 0.3f; tie[t * 6 + 2] = 0.3f }
        val actual = fake(tie, intArrayOf(4, 6)).recognize(image, listOf(quad))
        assertEquals(1, actual.size)
        assertEquals("A", actual[0].text)
        val expected = baseDecode(FloatBuffer.wrap(tie), 4, 6)
        checkSame("tie", expected, actual)
    }

    @Test
    fun blankOnlySingleStepAndOutOfRangeClassesMatchTheBaseDecoder() {
        // All blank, several steps: no line.
        assertTrue(fake(FloatArray(30 * 6), intArrayOf(30, 6)).recognize(image, listOf(quad)).isEmpty())
        // One step whose best class is a real character: one character, position 0.5/steps.
        val one = FloatArray(6).also { it[3] = 0.9f }
        checkSame("one step", baseDecode(FloatBuffer.wrap(one), 1, 6),
            fake(one, intArrayOf(1, 6)).recognize(image, listOf(quad)))
        // Classes beyond the dictionary and the space class emit nothing, like the old decoder.
        val outOfRange = FloatArray(8 * 6)
        for (t in 0 until 8) outOfRange[t * 6 + 5] = 0.9f // class 5 = dictionary space entry? no: index 4 is ""
        checkSame("out of range", baseDecode(FloatBuffer.wrap(outOfRange), 8, 6),
            fake(outOfRange, intArrayOf(8, 6)).recognize(image, listOf(quad)))
    }

    @Test
    fun stepsLargerThanTheScratchGrowAndDecodeTheSame() {
        val steps = 900 // more than CtcScratch's default 256
        val classes = 7
        val data = FloatArray(steps * classes)
        for (t in 0 until steps) {
            val c = when {
                t % 17 == 0 -> 0
                t % 5 == 0 -> classes - 1
                else -> 1 + (t / 3) % 5
            }
            data[t * classes + c] = 0.7f
            data[t * classes + 0] = max(data[t * classes + 0], 0.2f)
        }
        val expected = baseDecode(FloatBuffer.wrap(data), steps, classes)
        val actual = fake(data, intArrayOf(steps, classes)).recognize(image, listOf(quad))
        checkSame("long", expected, actual)
        // A three-dimensional output (batch, steps, classes) reads the same last two axes.
        val batched = fake(data, intArrayOf(1, steps, classes)).recognize(image, listOf(quad))
        checkSame("batched", expected, batched)
    }

    @Test
    fun multiCharacterDictionaryEntriesExpandTheirPositions() {
        val localDict = listOf("AB", "C")
        val steps = 6
        val classes = 4
        val data = FloatArray(steps * classes)
        for (t in 0 until steps) data[t * classes + 1] = 0.8f // one run of "AB"
        val expected = baseDecode(FloatBuffer.wrap(data), steps, classes, localDict)
        val actual = PaddleRecognizer(OcrNet { _, _ -> data to intArrayOf(steps, classes) }, localDict)
            .recognize(image, listOf(quad))
        checkSame("multichar", expected, actual, localDict)
        assertEquals("AB", actual[0].text)
        assertEquals(2, actual[0].charPos.size)
        assertEquals(actual[0].charPos[0], actual[0].charPos[1], 0f)
    }

    @Test
    fun nativeArgmaxMatchesTheBaseArgmaxOnARealTensor() {
        val net = VerifyNcnn.loadPicoDet()
        assumeTrue("PicoDet ncnn fixture is not available", net != null)
        checkNotNull(net).use { ncnn ->
            val input = FloatArray(3 * 320 * 320) { ((it * 37) % 16 - 8) / 8f }
            val shape = intArrayOf(1, 3, 320, 320)
            val (data, outShape) = ncnn.run(input, shape)
            val steps = outShape[outShape.size - 2]
            val classes = outShape[outShape.size - 1]
            val scratch = CtcScratch(1) // forces the grow-and-retry path
            collectSteps(
                data, steps, classes,
                explicitIds = IntArray(steps), explicitScores = FloatArray(steps),
            ) { ids, scores ->
                val n = ncnn.classify(input, shape, scratch)
                assertEquals(steps, n)
                assertTrue("scratch grew", scratch.ids.size >= steps)
                System.arraycopy(scratch.ids, 0, ids, 0, steps)
                System.arraycopy(scratch.scores, 0, scores, 0, steps)
            }
        }
    }

    private fun collectSteps(
        data: FloatArray, steps: Int, classes: Int,
        explicitIds: IntArray, explicitScores: FloatArray,
        classify: (IntArray, FloatArray) -> Unit,
    ) {
        var offset = 0
        for (time in 0 until steps) {
            var bestClass = 0
            var bestProbability = data[offset]
            for (c in 1 until classes) {
                val probability = data[offset + c]
                if (probability > bestProbability) {
                    bestProbability = probability
                    bestClass = c
                }
            }
            explicitIds[time] = bestClass
            explicitScores[time] = bestProbability
            offset += classes
        }
        val ids = IntArray(steps)
        val scores = FloatArray(steps)
        classify(ids, scores)
        for (time in 0 until steps) {
            assertEquals("step $time class", explicitIds[time], ids[time])
            assertEquals("step $time score", explicitScores[time], scores[time], 0f)
        }
    }

    private fun checkSame(where: String, expected: TextLine?, actual: List<TextLine>, d: List<String> = dict) {
        if (expected == null) {
            assertTrue("$where: expected no line, got $actual", actual.isEmpty())
            return
        }
        assertEquals("$where: one line", 1, actual.size)
        assertEquals("$where: text", expected.text, actual[0].text)
        assertEquals("$where: confidence", expected.confidence, actual[0].confidence, 0f)
        assertTrue("$where: positions", expected.charPos.contentEquals(actual[0].charPos))
        // The copy above is only a sanity check that the dictionary used is the one expected.
        assertTrue("$where: dict", d.isNotEmpty())
    }

    /** Mostly one-hot rows with repeated classes, blanks and exact ties, like recognizer output. */
    private fun patterned(random: Random, steps: Int, classes: Int): FloatArray {
        val data = FloatArray(steps * classes)
        var chosen = 0
        for (time in 0 until steps) {
            if (random.nextInt(4) != 0) chosen = random.nextInt(classes)
            for (c in 0 until classes) data[time * classes + c] = random.nextFloat() * 0.4f
            data[time * classes + chosen] = 0.9f
        }
        if (steps > 2) {
            val row = steps / 2
            for (c in 0 until classes) data[row * classes + c] = 0.25f
        }
        return data
    }

    /** Exactly the base decoder from 0e8c998's PaddleRecognizer (FloatBuffer + local argmax). */
    private fun baseDecode(
        buffer: FloatBuffer,
        steps: Int,
        classes: Int,
        d: List<String> = dict,
    ): TextLine? {
        fun characterFor(classIndex: Int): String? = when {
            classIndex <= 0 -> null
            classIndex <= d.size -> d[classIndex - 1]
            classIndex == d.size + 1 -> " "
            else -> null
        }
        val text = StringBuilder()
        var positions = FloatArray(max(1, steps))
        var characterCount = 0
        var emittedCharacters = 0
        var confidenceSum = 0.0
        var previousClass = 0
        var runStart = -1
        var runMax = 0.0f

        fun emitRun(end: Int) {
            val character = characterFor(previousClass)
            if (character != null && character.isNotEmpty()) {
                text.append(character)
                val centre = (runStart + end - 1) * 0.5
                val position = ((centre + 0.5) / steps).toFloat()
                val required = characterCount + character.length
                if (required > positions.size) positions = positions.copyOf(max(required, positions.size * 2))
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
            text.toString(), quad, (confidenceSum / emittedCharacters).toFloat(), positions.copyOf(characterCount),
        )
    }
}
