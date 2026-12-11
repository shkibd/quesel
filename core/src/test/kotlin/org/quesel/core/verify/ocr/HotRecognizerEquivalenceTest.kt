package org.quesel.core.verify.ocr

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.CtcScratch
import org.quesel.core.ocr.OcrNet
import org.quesel.core.ocr.PaddleRecognizer
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine

/**
 * Review 3.8: the single-quad `recognize` must return exactly what the batch form did, without
 * the one-element list and the result list. [OldPaddleRecognizer] is the old class, copied
 * unchanged; [PaddleRecognizer] is the new one, with the old batch call still available.
 */
class HotRecognizerEquivalenceTest {
    private val dict = listOf("A", "B", "C", "AB")
    private val image = ArgbImage(400, 300, IntArray(400 * 300) {
        (it * 2654435761L).toInt() or 0xFF000000.toInt()
    })

    @Test
    fun singleQuadRecognitionMatchesTheOldBatchForm() {
        val random = Random(20261211)
        val old = OldPaddleRecognizer(fakeNet(), dict)
        val new = PaddleRecognizer(fakeNet(), dict)
        var lines = 0
        repeat(300) { round ->
            val quad = randomQuad(random, round)
            val expected = old.recognize(image, listOf(quad)).firstOrNull()
            val single = new.recognize(image, quad)
            val batched = new.recognize(image, listOf(quad)).firstOrNull()
            assertSameLine("quad $round single", expected, single)
            assertSameLine("quad $round batch", expected, batched)
            if (expected != null) lines++
        }
        println("recognizer: 300 quads matched, $lines produced a line")
        assertTrue("the fake net must produce lines, not only nulls", lines > 100)
    }

    @Test
    fun batchFormKeepsEveryLineInOrder() {
        val random = Random(99)
        val old = OldPaddleRecognizer(fakeNet(), dict)
        val new = PaddleRecognizer(fakeNet(), dict)
        repeat(40) {
            val quads = List(1 + random.nextInt(8)) { randomQuad(random, it) }
            val expected = old.recognize(image, quads)
            val actual = new.recognize(image, quads)
            assertEquals("line count", expected.size, actual.size)
            for (i in expected.indices) assertSameLine("line $i", expected[i], actual[i])
        }
    }

    @Test
    fun theSingleQuadPathDoesNotBuildThePerBoxLists() {
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val recognizer = PaddleRecognizer(BlankNet, dict)
        val quad = Quad(floatArrayOf(0f, 100f, 100f, 0f), floatArrayOf(0f, 0f, 40f, 40f))
        repeat(20_000) { recognizer.recognize(image, quad) }
        repeat(20_000) { recognizer.recognize(image, listOf(quad)) }
        val before = bean.currentThreadAllocatedBytes
        repeat(20_000) { recognizer.recognize(image, quad) }
        val single = (bean.currentThreadAllocatedBytes - before) / 20_000.0
        val beforeBatch = bean.currentThreadAllocatedBytes
        repeat(20_000) { recognizer.recognize(image, listOf(quad)) }
        val batch = (bean.currentThreadAllocatedBytes - beforeBatch) / 20_000.0
        println("recognize allocations: single=${single}B batch=${batch}B per call")
        assertTrue("the single-quad path allocated $single B, the batch form $batch B", single < batch)
    }

    private fun assertSameLine(label: String, expected: TextLine?, actual: TextLine?) {
        if (expected == null || actual == null) {
            assertNull("$label: one side is null", expected)
            assertNull("$label: one side is null", actual)
            return
        }
        assertEquals("$label text", expected.text, actual.text)
        assertEquals("$label confidence", expected.confidence, actual.confidence, 0f)
        assertArrayEquals("$label positions", expected.charPos, actual.charPos, 0f)
        assertTrue("$label keeps its quad", expected.quad === actual.quad)
    }

    /** Deterministic per target width, so the two implementations see identical network output. */
    private fun fakeNet(): OcrNet = OcrNet { _, shape ->
        val classes = dict.size + 2
        val steps = 3 + shape[3] % 9
        val data = FloatArray(steps * classes) { ((it * 37 + shape[3] * 11) % 1000) / 1000f }
        data to intArrayOf(1, steps, classes)
    }

    private fun randomQuad(random: Random, round: Int): Quad {
        val left = random.nextFloat() * 300f
        val top = random.nextFloat() * 200f
        val w = 1f + random.nextFloat() * 90f
        val h = 1f + random.nextFloat() * 60f
        if (round % 5 == 0) {
            // A slanted line: the crop then uses the rotated path.
            return Quad(
                floatArrayOf(left, left + w, left + w + 3f, left + 3f),
                floatArrayOf(top, top, top + h, top + h),
            )
        }
        return Quad(
            floatArrayOf(left, left + w, left + w, left),
            floatArrayOf(top, top, top + h, top + h),
        )
    }

    /** Writes one blank step without allocating, so the measurement sees only the list overhead. */
    private object BlankNet : OcrNet {
        override fun run(input: FloatArray, shape: IntArray): Pair<FloatArray, IntArray> =
            error("classify is overridden")

        override fun classify(input: FloatArray, shape: IntArray, out: CtcScratch): Int {
            out.ensure(1)
            out.ids[0] = 0
            out.scores[0] = 0f
            return 1
        }
    }
}
