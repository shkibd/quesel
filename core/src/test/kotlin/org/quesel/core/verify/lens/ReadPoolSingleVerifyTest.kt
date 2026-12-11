package org.quesel.core.verify.lens

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.OcrNet
import org.quesel.core.ocr.PaddleRecognizer
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine

/**
 * `ReadPool.readTimed`'s single-worker branch used to call `PaddleRecognizer.recognize` once
 * with every quad; the fix calls it once per quad so cancellation can be checked between lines.
 * This compares both forms with a fake recognizer: when not cancelled the split form must return
 * exactly the same lines, in the same order, as the old single batch call. It also pins the new
 * cancelled contract: a cancelled read stops before the next line and returns no prefix.
 */
class ReadPoolSingleVerifyTest {
    private val dict = listOf("A", "B", "C", "AB")
    private val image = ArgbImage(400, 200, IntArray(400 * 200) { 0xFF808080.toInt() })

    /** The old single-worker branch: one recognition pass for the whole batch. */
    private fun readBatch(r: PaddleRecognizer, quads: List<Quad>): List<TextLine> = r.recognize(image, quads)

    /** The new single-worker branch (copied from app/src/main/kotlin/org/quesel/ml/ReadPool.kt). */
    private fun readPerLine(r: PaddleRecognizer, quads: List<Quad>, cancelled: () -> Boolean): List<TextLine> {
        val lines = ArrayList<TextLine>(quads.size)
        for (q in quads) {
            if (cancelled()) return emptyList()
            lines.add(r.recognize(image, q) ?: continue)
        }
        return lines
    }

    @Test
    fun perLineReadsMatchTheOldSingleBatchInOrder() {
        val batches = listOf(
            listOf(quad(0f, 0f, 100f, 40f), quad(0f, 60f, 200f, 100f), quad(0f, 120f, 320f, 170f)),
            listOf(quad(10f, 10f, 60f, 30f)),
            emptyList(),
        )
        for (quads in batches) {
            val old = readBatch(PaddleRecognizer(fakeNet(), dict), quads)
            val split = readPerLine(PaddleRecognizer(fakeNet(), dict), quads) { false }
            assertEquals("line count for ${quads.size} quads", old.size, split.size)
            for (i in old.indices) assertSameLine(old[i], split[i])
        }
    }

    @Test
    fun aCancelledSingleReaderStopsBeforeTheNextLineAndReturnsNoPrefix() {
        val quads = listOf(quad(0f, 0f, 100f, 40f), quad(0f, 60f, 200f, 100f))
        val calls = intArrayOf(0)
        val out = readPerLine(PaddleRecognizer(countingNet(calls), dict), quads) { calls[0] >= 1 }
        assertTrue("a cancelled read must not publish a prefix: $out calls=${calls[0]}", out.isEmpty())
        assertEquals("cancellation is checked between lines", 1, calls[0])
    }

    @Test
    fun anAlreadyCancelledSingleReaderRunsNoRecognition() {
        val calls = intArrayOf(0)
        val out = readPerLine(PaddleRecognizer(countingNet(calls), dict), listOf(quad(0f, 0f, 100f, 40f))) { true }
        assertTrue(out.isEmpty())
        assertEquals(0, calls[0])
    }

    /** A recognizer whose emitted class depends on the crop's target width, so quads differ. */
    private fun fakeNet(): OcrNet = OcrNet { _, shape ->
        val classes = dict.size + 2
        val steps = 6
        val data = FloatArray(steps * classes)
        val chosen = 1 + (shape[3] % 3) // 1..3: A, B or C from the quad's geometry
        for (t in 0 until steps) data[t * classes + chosen] = 0.9f
        data to intArrayOf(steps, classes)
    }

    private fun countingNet(calls: IntArray): OcrNet = OcrNet { input, shape ->
        calls[0]++
        fakeNet().run(input, shape)
    }

    private fun assertSameLine(expected: TextLine, actual: TextLine) {
        assertEquals(expected.text, actual.text)
        assertEquals(expected.confidence, actual.confidence, 0f)
        assertArrayEquals(expected.charPos, actual.charPos, 0f)
        assertTrue("the line keeps its own quad", expected.quad === actual.quad)
    }

    private fun quad(left: Float, top: Float, right: Float, bottom: Float) =
        Quad(floatArrayOf(left, right, right, left), floatArrayOf(top, top, bottom, bottom))
}
