package org.quesel.core.ocr

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class OcrFixturesTest {

    @Test
    fun recognizesEveryGroundTruthLine() {
        assumeFixtures()
        val manifest = Fixtures.loadManifest()
        var totalEdits = 0
        var totalCharacters = 0
        for (entry in manifest) {
            val image = Fixtures.loadImage("ocr/images/${entry.image}")
            val lines = Models.ocr.run(image)
            println("${entry.image}: detected ${lines.size} lines")
            val matched = matchGroundTruth(entry.lines, lines)
            assertEquals("every ground-truth line must be found in ${entry.image}", entry.lines.size, matched.size)
            for (i in entry.lines.indices) {
                val expected = entry.lines[i]
                val line = matched[i]
                assertNotNull("missing ground-truth line '${expected.text}'", line)
                val actual = line!!
                val lineIou = intersectionOverUnion(expected.box, actual.quad.bounds())
                val edits = editDistance(expected.text, actual.text)
                val cer = edits.toDouble() / expected.text.length
                println(
                    String.format(
                        Locale.ROOT,
                        "  iou=%.3f cer=%.3f '%s' -> '%s'",
                        lineIou,
                        cer,
                        expected.text,
                        actual.text,
                    ),
                )
                assertTrue(
                    "IoU ${expected.text} was $lineIou",
                    lineIou >= 0.5f,
                )
                assertTrue(
                    "CER ${expected.text} was $cer",
                    cer <= 0.05,
                )
                totalEdits += edits
                totalCharacters += expected.text.length
            }
        }
        val totalCer = totalEdits.toDouble() / totalCharacters
        println(String.format(Locale.ROOT, "total CER: %.4f (%d edits / %d chars)", totalCer, totalEdits, totalCharacters))
        assertTrue("total CER was $totalCer", totalCer <= 0.02)
    }

    @Test
    fun readingOrderMatchesManifestForLightUi() {
        assumeFixtures()
        val entry = Fixtures.loadManifest().first { it.image == "light_ui.png" }
        val expectedOrder = entry.lines.indices.sortedWith(
            compareBy({ entry.lines[it].box[1] }, { entry.lines[it].box[0] }),
        )
        assertEquals((0 until entry.lines.size).toList(), expectedOrder)

        val lines = Models.ocr.run(Fixtures.loadImage("ocr/images/light_ui.png"))
        for (i in 1 until lines.size) {
            val previous = lines[i - 1].quad.bounds()
            val current = lines[i].quad.bounds()
            assertTrue(
                "line $i is not in reading order: ${previous[1]},${previous[0]} then ${current[1]},${current[0]}",
                previous[1] < current[1] || (previous[1] == current[1] && previous[0] <= current[0]),
            )
        }
        val matchedIndices = lines.mapNotNull { line ->
            val index = bestGroundTruthIndex(entry.lines, line)
            if (index >= 0) index else null
        }
        assertEquals((0 until entry.lines.size).toList(), matchedIndices)
    }

    @Test
    fun groupBlocksKeepsColumnsApartAndMergesParagraphs() {
        assumeFixtures()
        val manifest = Fixtures.loadManifest()

        val lightEntry = manifest.first { it.image == "light_ui.png" }
        val lightLines = Models.ocr.run(Fixtures.loadImage("ocr/images/${lightEntry.image}"))
        val lightBlocks = PaddleOcr.groupBlocks(lightLines)
        val lightBlockIndices = lightBlocks.map { block ->
            block.lines.mapNotNull { line -> bestGroundTruthIndex(lightEntry.lines, line).takeIf { it >= 0 } }
        }
        println("light_ui blocks: $lightBlockIndices")
        for (block in lightBlockIndices) {
            if (block.contains(6)) {
                assertTrue("'Right column' must not mix with left-column lines: $block", block.none { it in 0..5 })
            }
        }
        val paragraphBlocks = lightBlockIndices.indices.filter { i -> lightBlockIndices[i].any { it in 2..6 } }
        assertTrue("lines 2..6 were not grouped", paragraphBlocks.isNotEmpty())
        assertEquals(
            "lines 2..6 must be in consecutive blocks in order",
            (paragraphBlocks.first()..paragraphBlocks.last()).toList(),
            paragraphBlocks,
        )
        val paragraphSequence = lightBlockIndices.flatMap { it }.filter { it in 2..6 }
        assertEquals(listOf(2, 3, 4, 5, 6), paragraphSequence)

        val darkEntry = manifest.first { it.image == "dark_ui.png" }
        val darkLines = Models.ocr.run(Fixtures.loadImage("ocr/images/${darkEntry.image}"))
        val darkBlocks = PaddleOcr.groupBlocks(darkLines)
        println("dark_ui blocks: ${darkBlocks.size}")
        // The bold title must not be merged into the body text below it (very different line height).
        assertTrue("dark_ui should produce 2..4 blocks, got ${darkBlocks.size}", darkBlocks.size in 2..4)
        assertEquals("title must be a block of its own", 1, darkBlocks.first().lines.size)
    }

    @Test
    fun printsDetectionAndRecognitionTimings() {
        assumeFixtures()
        val image = Fixtures.loadImage("ocr/images/light_ui.png")
        // Warm up ONNX Runtime and the JIT before measuring.
        Models.ocr.recognize(image, Models.ocr.detect(image))

        val detectStart = System.nanoTime()
        val quads = Models.ocr.detect(image)
        val detectEnd = System.nanoTime()
        val lines = Models.ocr.recognize(image, quads)
        val recognizeEnd = System.nanoTime()

        val detectMillis = (detectEnd - detectStart) / 1_000_000.0
        val recognizeMillis = (recognizeEnd - detectEnd) / 1_000_000.0
        println(
            String.format(
                Locale.ROOT,
                "light_ui timing: det=%.1f ms, rec=%.1f ms, lines=%d",
                detectMillis,
                recognizeMillis,
                lines.size,
            ),
        )
        assertTrue(lines.isNotEmpty())
    }

    private fun assumeFixtures() {
        assumeTrue("OCR fixtures are missing (run tools/fetch_test_models.sh)", Models.available)
    }

    private fun matchGroundTruth(expected: List<GroundTruthLine>, detected: List<TextLine>): List<TextLine?> {
        val used = BooleanArray(detected.size)
        return expected.map { groundTruth ->
            var bestIndex = -1
            var bestIou = 0.0f
            for (i in detected.indices) {
                if (used[i]) continue
                val score = intersectionOverUnion(groundTruth.box, detected[i].quad.bounds())
                if (score > bestIou) {
                    bestIou = score
                    bestIndex = i
                }
            }
            if (bestIndex >= 0) used[bestIndex] = true
            if (bestIndex >= 0 && bestIou >= 0.5f) detected[bestIndex] else null
        }
    }

    private fun bestGroundTruthIndex(expected: List<GroundTruthLine>, line: TextLine): Int {
        var bestIndex = -1
        var bestIou = 0.0f
        val bounds = line.quad.bounds()
        for (i in expected.indices) {
            val score = intersectionOverUnion(expected[i].box, bounds)
            if (score > bestIou) {
                bestIou = score
                bestIndex = i
            }
        }
        return if (bestIou >= 0.5f) bestIndex else -1
    }

    private fun intersectionOverUnion(expected: IntArray, actual: FloatArray): Float {
        val left = max(expected[0].toFloat(), actual[0])
        val top = max(expected[1].toFloat(), actual[1])
        val right = min(expected[2].toFloat(), actual[2])
        val bottom = min(expected[3].toFloat(), actual[3])
        val intersection = max(0.0f, right - left) * max(0.0f, bottom - top)
        val expectedArea = (expected[2] - expected[0]).toFloat() * (expected[3] - expected[1])
        val actualArea = (actual[2] - actual[0]) * (actual[3] - actual[1])
        return intersection / (expectedArea + actualArea - intersection)
    }

    private fun editDistance(left: String, right: String): Int {
        var previous = IntArray(right.length + 1) { it }
        var current = IntArray(right.length + 1)
        for (i in 1..left.length) {
            current[0] = i
            for (j in 1..right.length) {
                val substitution = if (left[i - 1] == right[j - 1]) 0 else 1
                current[j] = minOf(
                    previous[j] + 1,
                    current[j - 1] + 1,
                    previous[j - 1] + substitution,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[right.length]
    }
}
