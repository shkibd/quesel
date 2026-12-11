package org.quesel.core.ocr

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.geom.Quad

/**
 * Audit 4.1e: reusing the StringBuilder and the character-position scratch across lines must
 * decode exactly like the per-line allocations of the 7b16e4b [OldPerfPaddleRecognizer].
 */
class PerfRecognizerTest {
    private val random = Random(20261211)
    private val dict = listOf("a", "bc", "d", "ef", "g")

    private fun image(w: Int, h: Int) = ArgbImage(w, h, IntArray(w * h) {
        (random.nextInt(256) shl 16) or (random.nextInt(256) shl 8) or random.nextInt(256) or (0xFF shl 24)
    })

    private fun quad(): Quad {
        if (random.nextBoolean()) {
            return Quad(
                floatArrayOf(random.nextFloat() * 300f, 20f + random.nextFloat() * 280f, 20f + random.nextFloat() * 280f, random.nextFloat() * 300f),
                floatArrayOf(random.nextFloat() * 160f, random.nextFloat() * 160f, 20f + random.nextFloat() * 140f, 20f + random.nextFloat() * 140f),
            )
        }
        // A slanted line, so some crops take the rotated branch.
        val x = random.nextFloat() * 200f
        val y = random.nextFloat() * 100f
        val length = 20f + random.nextFloat() * 120f
        val height = 6f + random.nextFloat() * 24f
        return Quad(
            floatArrayOf(x, x + length, x + length + 2f, x + 2f),
            floatArrayOf(y, y + 3f, y + 3f + height, y + height),
        )
    }

    private fun assertSameLines(label: String, expected: List<TextLine>, actual: List<TextLine>) {
        assertEquals("$label: line count", expected.size, actual.size)
        for (i in expected.indices) {
            val e = expected[i]
            val a = actual[i]
            assertEquals("$label: line $i text", e.text, a.text)
            assertEquals("$label: line $i confidence", e.confidence, a.confidence, 0.0f)
            assertArrayEquals("$label: line $i positions", e.charPos, a.charPos, 0.0f)
            for (j in 0 until 4) {
                assertEquals("$label: line $i x$j", e.quad.xs[j], a.quad.xs[j], 0.0f)
                assertEquals("$label: line $i y$j", e.quad.ys[j], a.quad.ys[j], 0.0f)
            }
        }
    }

    @Test
    fun randomCtcOutputsDecodeIdenticallyAcrossLinesAndCalls() {
        val src = image(320, 180)
        for (round in 0 until 30) {
            val steps = 1 + random.nextInt(120)
            val classes = dict.size + 3
            val data = FloatArray(steps * classes) { random.nextFloat() }
            val net = object : OcrNet {
                override fun run(input: FloatArray, shape: IntArray) = data to intArrayOf(1, steps, classes)
            }
            val old = OldPerfPaddleRecognizer(net, dict)
            val new = PaddleRecognizer(net, dict)
            val quads = List(1 + random.nextInt(12)) { quad() }
            val expected = old.recognize(src, quads)
            assertSameLines("round $round", expected, new.recognize(src, quads))
            // The reused scratch must not leak from the previous call.
            assertSameLines("round $round repeated", expected, new.recognize(src, quads))
        }
    }

    @Test
    fun realFixtureRecognitionIsIdentical() {
        assumeTrue("OCR fixtures are missing", Models.available)
        val recognizer = Models.recognizer
        val old = OldPerfPaddleRecognizer(recognizer.net, recognizer.dictForBench)
        for (entry in Fixtures.loadManifest()) {
            val src = Fixtures.loadImage("ocr/images/${entry.image}")
            val quads = Models.detector.detect(src)
            assertSameLines(entry.image, old.recognize(src, quads), recognizer.recognize(src, quads))
            assertTrue("${entry.image} must find lines", quads.isNotEmpty())
        }
    }

    @Test
    fun decodeTimingIsPrinted() {
        val src = image(320, 180)
        val steps = 200
        val classes = dict.size + 3
        val data = FloatArray(steps * classes) { random.nextFloat() }
        val net = object : OcrNet {
            override fun run(input: FloatArray, shape: IntArray) = data to intArrayOf(1, steps, classes)
        }
        val old = OldPerfPaddleRecognizer(net, dict)
        val new = PaddleRecognizer(net, dict)
        val quads = List(40) { quad() }
        old.recognize(src, quads)
        new.recognize(src, quads)
        fun run(oldRun: Boolean): Long {
            val start = System.nanoTime()
            repeat(80) { if (oldRun) old.recognize(src, quads) else new.recognize(src, quads) }
            return System.nanoTime() - start
        }
        repeat(10) {
            run(true)
            run(false)
        }
        val oldNanos = (0 until 5).minOf { run(true) / 80 }
        val newNanos = (0 until 5).minOf { run(false) / 80 }
        println("recognize 40 lines x 200 steps: old=${oldNanos / 1000}us new=${newNanos / 1000}us per batch (not asserted)")
    }
}
