package org.quesel.core.verify.ocr

import ai.onnxruntime.OrtEnvironment
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.DetPost
import org.quesel.core.ocr.OrtNet
import org.quesel.core.ocr.PaddleDetector
import org.quesel.core.ocr.PaddleDict
import org.quesel.core.ocr.PaddleRecognizer
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine

/**
 * Runs the pre-refactor pipeline (a copy of `PaddleOcr` at 17d54e6) and the new detector +
 * recognizer on the same input and demands byte-identical output: boxes, texts, confidences,
 * character positions, reading order and paragraph grouping.
 */
class OcrEquivalenceTest {
    private val env by lazy { OrtEnvironment.getEnvironment() }
    private val dict by lazy { PaddleDict.parseYaml(VerifyFixtures.dictFile.readText()) }
    private val det by lazy { env.createSession(VerifyFixtures.detFile.absolutePath) }
    private val rec by lazy { env.createSession(VerifyFixtures.recFile.absolutePath) }

    private class Pipeline(detSession: ai.onnxruntime.OrtSession, recSession: ai.onnxruntime.OrtSession, dict: List<String>) {
        val base = BasePaddleOcr(OrtNet(detSession), OrtNet(recSession), dict, BasePaddleOcr.DetPost.V5)
        val detector = PaddleDetector(OrtNet(detSession), DetPost.V5)
        val recognizer = PaddleRecognizer(OrtNet(recSession), dict)
        val baseLines = ArrayList<TextLine>()
        val newLines = ArrayList<TextLine>()
        var totalQuads = 0
        var totalLines = 0

        fun compare(img: ArgbImage, what: String, maxSide: Int) {
            val expectedQuads = base.detect(img, maxSide)
            val actualQuads = detector.detect(img, maxSide)
            assertQuads(expectedQuads, actualQuads, "$what maxSide=$maxSide detect")
            totalQuads += expectedQuads.size
            val expectedLines = base.recognize(img, expectedQuads)
            val actualLines = recognizer.recognize(img, actualQuads)
            totalLines += expectedLines.size
            assertLines(expectedLines, actualLines, "$what maxSide=$maxSide recognize")
            baseLines += expectedLines
            newLines += actualLines
            assertLines(BaseTextLayout.readingOrder(expectedLines), TextLayout.readingOrder(actualLines),
                "$what maxSide=$maxSide reading order")
            assertBlocks(BaseTextLayout.groupBlocks(expectedLines), TextLayout.groupBlocks(actualLines),
                "$what maxSide=$maxSide blocks")
        }

        /** Re-reads every line collected so far on a deliberately larger input set, to reuse buffers. */
        fun compareDeepestReuse(img: ArgbImage) {
            if (baseLines.isEmpty()) return
            assertLines(base.recognize(img, baseLines.map { it.quad }), recognizer.recognize(img, newLines.map { it.quad }),
                "re-read of every seen quad")
        }
    }

    @Test
    fun fixtureImagesMatchTheBaseAt960And1600() {
        assumeTrue("OCR fixtures are missing", VerifyFixtures.available)
        val images = VerifyFixtures.fixtureImages()
        assumeTrue("no fixture images", images.isNotEmpty())
        val pipeline = Pipeline(det, rec, dict)
        var compared = 0
        for (file in images) {
            val img = VerifyFixtures.loadImage(file)
            for (maxSide in listOf(960, 1600)) {
                pipeline.compare(img, file.name, maxSide)
                compared++
            }
        }
        // A second pass in a different order reuses the detector and recognizer buffers.
        for (file in images.reversed()) pipeline.compareDeepestReuse(VerifyFixtures.loadImage(file))
        assertTrue("only $compared fixture runs were compared", compared >= 2)
        assertTrue("only ${pipeline.totalQuads} boxes were detected; the comparison would be weak", pipeline.totalQuads > 20)
        assertTrue("only ${pipeline.totalLines} lines were recognised; the comparison would be weak", pipeline.totalLines > 20)
    }

    @Test
    fun syntheticImagesMatchTheBase() {
        assumeTrue("OCR fixtures are missing", VerifyFixtures.available)
        val pipeline = Pipeline(det, rec, dict)
        for ((name, img) in VerifyFixtures.synthetic()) {
            for (maxSide in listOf(960, 1600)) pipeline.compare(img, name, maxSide)
        }
    }

    @Test
    fun recWidthMatchesTheBaseShape() {
        val random = Random(41)
        repeat(3000) {
            val quad = if (it % 13 == 0) {
                val x = random.nextFloat() * 50f
                val y = random.nextFloat() * 50f
                Quad(floatArrayOf(x, x, x, x), floatArrayOf(y, y, y, y))
            } else {
                Quad(FloatArray(4) { random.nextFloat() * 500f }, FloatArray(4) { random.nextFloat() * 200f })
            }
            assertEquals("quad $it", BasePaddleOcr.recWidth(quad), PaddleRecognizer.recWidth(quad))
        }
    }

    @Test
    fun aSecondPipelineOnTheSameSessionsMatchesToo() {
        // The app builds new detector/recognizer objects per run over cached networks.
        assumeTrue("OCR fixtures are missing", VerifyFixtures.available)
        val img = VerifyFixtures.fixtureImages().firstOrNull()?.let { VerifyFixtures.loadImage(it) } ?: return
        val first = PaddleDetector(OrtNet(det), DetPost.V5)
        val second = PaddleDetector(OrtNet(det), DetPost.V5)
        val firstQuads = first.detect(img, 960)
        val secondQuads = second.detect(img, 960)
        assertQuads(firstQuads, secondQuads, "two detectors")
        val recFirst = PaddleRecognizer(OrtNet(rec), dict)
        val recSecond = PaddleRecognizer(OrtNet(rec), dict)
        assertLines(recFirst.recognize(img, firstQuads), recSecond.recognize(img, secondQuads), "two recognizers")
    }

    private companion object {
        fun assertQuads(expected: List<Quad>, actual: List<Quad>, what: String) {
            assertEquals("$what: quad count", expected.size, actual.size)
            for (i in expected.indices) {
                assertArrayEquals("$what: quad $i xs", expected[i].xs, actual[i].xs, 0f)
                assertArrayEquals("$what: quad $i ys", expected[i].ys, actual[i].ys, 0f)
            }
        }

        fun assertLines(expected: List<TextLine>, actual: List<TextLine>, what: String) {
            assertEquals("$what: line count", expected.size, actual.size)
            for (i in expected.indices) {
                val a = expected[i]
                val b = actual[i]
                assertEquals("$what: text $i", a.text, b.text)
                assertEquals("$what: confidence $i", a.confidence, b.confidence, 0f)
                assertArrayEquals("$what: xs $i", a.quad.xs, b.quad.xs, 0f)
                assertArrayEquals("$what: ys $i", a.quad.ys, b.quad.ys, 0f)
                assertArrayEquals("$what: charPos $i", a.charPos, b.charPos, 0f)
            }
        }

        fun assertBlocks(expected: List<TextBlock>, actual: List<TextBlock>, what: String) {
            assertEquals("$what: block count", expected.size, actual.size)
            for (i in expected.indices) {
                assertEquals("$what: block $i text", expected[i].text, actual[i].text)
                assertLines(expected[i].lines, actual[i].lines, "$what block $i")
                val a = expected[i].box()
                val b = actual[i].box()
                assertEquals("$what: block $i angle", a.angle, b.angle, 0f)
                assertEquals("$what: block $i cx", a.cx, b.cx, 0f)
                assertEquals("$what: block $i cy", a.cy, b.cy, 0f)
                assertEquals("$what: block $i width", a.width, b.width, 0f)
                assertEquals("$what: block $i height", a.height, b.height, 0f)
            }
        }
    }
}
