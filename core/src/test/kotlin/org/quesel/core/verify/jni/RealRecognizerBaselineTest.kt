package org.quesel.core.verify.jni

import ai.onnxruntime.OrtEnvironment
import java.nio.FloatBuffer
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.Fixtures
import org.quesel.core.ocr.OcrNet
import org.quesel.core.ocr.OrtNet
import org.quesel.core.ocr.PaddleDict
import org.quesel.core.ocr.PaddleRecognizer
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import org.quesel.core.verify.ocr.VerifyFixtures

/**
 * The real fixture recogniser (rec_latin.onnx) over the real fixture screenshots: for every
 * ground-truth box, the new classify path must return exactly the text, confidence and
 * character positions of the base decoder run over the same output tensor. No ncnn recogniser
 * fixture exists on the desktop, so this is the end-to-end decoder check; the ncnn-side argmax
 * is covered by [CtcDecoderBaselineTest.nativeArgmaxMatchesTheBaseArgmaxOnARealTensor].
 */
class RealRecognizerBaselineTest {
    @Test
    fun everyFixtureLineDecodesLikeTheBaseDecoder() {
        assumeTrue("OCR fixtures are not available", VerifyFixtures.available)
        val env = OrtEnvironment.getEnvironment()
        val session = env.createSession(VerifyFixtures.recFile.absolutePath)
        try {
            val dict = PaddleDict.parseYaml(VerifyFixtures.dictFile.readText())
            var lines = 0
            var longSteps = 0
            for (entry in Fixtures.loadManifest()) {
                val image = Fixtures.loadImage("ocr/images/${entry.image}")
                for (box in entry.lines) {
                    val quad = Quad(
                        floatArrayOf(box.box[0].toFloat(), box.box[2].toFloat(), box.box[2].toFloat(), box.box[0].toFloat()),
                        floatArrayOf(box.box[1].toFloat(), box.box[1].toFloat(), box.box[3].toFloat(), box.box[3].toFloat()),
                    )
                    val recording = RecordingNet(OrtNet(session))
                    val actual = PaddleRecognizer(recording, dict).recognize(image, listOf(quad))
                    val data = checkNotNull(recording.data) { "the recogniser did not run" }
                    val shape = checkNotNull(recording.shape) { "no output shape" }
                    assertTrue("rank", shape.size >= 2)
                    val steps = shape[shape.size - 2]
                    val classes = shape[shape.size - 1]
                    if (steps > 256) longSteps++
                    val expected = baseDecode(FloatBuffer.wrap(data), steps, classes, dict, quad)
                    if (expected == null) {
                        assertTrue("${entry.image} ${box.box.toList()}: expected no line, got $actual", actual.isEmpty())
                    } else {
                        assertEquals("${entry.image} ${box.box.toList()}: one line", 1, actual.size)
                        val got = actual[0]
                        assertEquals("${entry.image}: text", expected.text, got.text)
                        assertEquals("${entry.image}: confidence", expected.confidence, got.confidence, 0f)
                        assertTrue("${entry.image}: positions", expected.charPos.contentEquals(got.charPos))
                    }
                    lines++
                }
            }
            assertTrue("no fixture line was read", lines > 0)
            println("real recogniser: $lines lines compared, $longSteps with more than 256 steps")
        } finally {
            session.close()
        }
    }

    private class RecordingNet(private val inner: OcrNet) : OcrNet {
        var data: FloatArray? = null
        var shape: IntArray? = null

        override fun run(input: FloatArray, shape: IntArray): Pair<FloatArray, IntArray> {
            val out = inner.run(input, shape)
            data = out.first
            this.shape = out.second
            return out
        }
    }

    /** Exactly the base decoder from 0e8c998's PaddleRecognizer. */
    private fun baseDecode(
        buffer: FloatBuffer,
        steps: Int,
        classes: Int,
        dict: List<String>,
        quad: Quad,
    ): TextLine? {
        fun characterFor(classIndex: Int): String? = when {
            classIndex <= 0 -> null
            classIndex <= dict.size -> dict[classIndex - 1]
            classIndex == dict.size + 1 -> " "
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
