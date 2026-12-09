package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure OCR pipeline with fake networks: DB post-processing, the CTC decoder and the crop
 * geometry run in every `:core:test`, with or without the model fixtures.
 */
class OcrPipelineFakeTest {
    private val dict = listOf("A", "B", "C", "AB")
    private val image = ArgbImage(200, 200, IntArray(200 * 200) { 0xFF808080.toInt() })

    private fun detector(probW: Int, probH: Int, map: FloatArray) =
        OcrNet { _, _ -> map to intArrayOf(1, probH, probW) }

    private fun blob(probW: Int, probH: Int, left: Int, top: Int, right: Int, bottom: Int, value: Float): FloatArray {
        val map = FloatArray(probW * probH)
        for (y in top..bottom) for (x in left..right) map[y * probW + x] = value
        return map
    }

    private fun oneHot(steps: IntArray, classes: Int): FloatArray {
        val data = FloatArray(steps.size * classes) { 0.01f }
        for (time in steps.indices) data[time * classes + steps[time]] = 0.9f
        return data
    }

    private fun recognizer(steps: IntArray, classes: Int = dict.size + 2) =
        OcrNet { _, _ -> oneHot(steps, classes) to intArrayOf(steps.size, classes) }

    private fun quad(left: Float, top: Float, right: Float, bottom: Float) =
        Quad(floatArrayOf(left, right, right, left), floatArrayOf(top, top, bottom, bottom))

    @Test
    fun aBlobAboveTheThresholdBecomesOneBoxAtTheRightPlace() {
        val ocr = PaddleDetector(
            detector(10, 10, blob(10, 10, 2, 2, 6, 6, 0.9f)),
            DetPost(0.35f, 0.6, 1.5),
        )
        val quads = ocr.detect(image)
        assertEquals(1, quads.size)
        // A 5x5 probability blob is a 4x4 pixel component, unclipped by 1.5 px on each side,
        // then scaled 20x (a 10x10 probability map over a 200x200 image).
        val b = quads[0].bounds()
        assertEquals(10f, b[0], 0.01f)
        assertEquals(10f, b[1], 0.01f)
        assertEquals(150f, b[2], 0.01f)
        assertEquals(150f, b[3], 0.01f)
    }

    @Test
    fun aBlobBelowThePixelThresholdIsIgnored() {
        val ocr = PaddleDetector(
            detector(10, 10, blob(10, 10, 2, 2, 6, 6, 0.30f)),
            DetPost(0.35f, 0.6, 1.5),
        )
        assertTrue(ocr.detect(image).isEmpty())
    }

    @Test
    fun aBlobBelowTheMeanBoxScoreIsRejected() {
        // Every pixel is above the pixel threshold, but the component's mean is not confident.
        val ocr = PaddleDetector(
            detector(10, 10, blob(10, 10, 2, 2, 6, 6, 0.40f)),
            DetPost(0.35f, 0.6, 1.5),
        )
        assertTrue(ocr.detect(image).isEmpty())
    }

    @Test
    fun aOnePixelComponentIsTooSmall() {
        val ocr = PaddleDetector(
            detector(10, 10, blob(10, 10, 5, 5, 5, 5, 0.9f)),
            DetPost(0.35f, 0.6, 1.5),
        )
        assertTrue(ocr.detect(image).isEmpty())
    }

    @Test
    fun aBlobAtTheProbabilityMapEdgeIsClampedIntoTheImage() {
        // The blob starts at column 0, so unclip asks for negative source x; the quad must be
        // clamped to the image, not passed on out of bounds.
        val ocr = PaddleDetector(
            detector(10, 10, blob(10, 10, 0, 2, 5, 6, 0.9f)),
            DetPost(0.35f, 0.6, 1.5),
        )
        val quad = ocr.detect(image).single()
        val b = quad.bounds()
        assertTrue(b[0] >= 0f)
        assertTrue(b[1] >= 0f)
        assertTrue(b[2] <= 200f)
        assertTrue(b[3] <= 200f)
        assertEquals(0f, b[0], 0f)
    }

    @Test
    fun boxesAreSortedByBandThenLeft() {
        val map = blob(20, 20, 2, 2, 6, 6, 0.9f)
        val lower = blob(20, 20, 2, 12, 6, 16, 0.9f)
        for (i in map.indices) map[i] = maxOf(map[i], lower[i])
        val right = blob(20, 20, 12, 2, 16, 6, 0.9f)
        for (i in map.indices) map[i] = maxOf(map[i], right[i])
        val ocr = PaddleDetector(
            detector(20, 20, map),
            DetPost(0.35f, 0.6, 1.5),
        )
        val boxes = ocr.detect(image).map { it.bounds() }
        assertEquals(3, boxes.size)
        // Same band on the top row: left before right; the lower box comes last.
        assertEquals(2, boxes.indexOfFirst { it[1] > 50 })
        assertTrue(boxes[0][0] < boxes[1][0])
    }

    @Test
    fun ctcKeepsOneCharacterPerRunAndDropsBlanks() {
        val rec = recognizer(intArrayOf(0, 1, 1, 0, 2, 0))
        val ocr = PaddleRecognizer(rec, dict)
        val line = ocr.recognize(image, listOf(quad(0f, 0f, 100f, 50f))).single()
        assertEquals("AB", line.text)
        assertEquals(0.9f, line.confidence, 1e-6f)
        // Run centres: A was read at step 1 of 6, B at step 4 of 6 (its run ends at step 5).
        assertEquals(1f / 3f, line.charPos[0], 1e-6f)
        assertEquals(0.75f, line.charPos[1], 1e-6f)
    }

    @Test
    fun ctcRepeatsACharacterOnlyAfterADifferentRun() {
        val rec = recognizer(intArrayOf(1, 1, 2, 2, 1, 1))
        val ocr = PaddleRecognizer(rec, dict)
        assertEquals("ABA", ocr.recognize(image, listOf(quad(0f, 0f, 100f, 50f))).single().text)
    }

    @Test
    fun aMultiCharacterDictionaryEntryGetsOnePositionPerCharacter() {
        val rec = recognizer(intArrayOf(0, 4, 0))
        val ocr = PaddleRecognizer(rec, dict)
        val line = ocr.recognize(image, listOf(quad(0f, 0f, 100f, 50f))).single()
        assertEquals("AB", line.text)
        assertEquals(2, line.charPos.size)
        assertEquals(line.charPos[0], line.charPos[1], 0f)
        assertEquals(0.5f, line.charPos[0], 1e-6f)
    }

    @Test
    fun theDictionaryEndReadsAsASpace() {
        val rec = recognizer(intArrayOf(1, 5, 2))
        val ocr = PaddleRecognizer(rec, dict)
        assertEquals("A B", ocr.recognize(image, listOf(quad(0f, 0f, 100f, 50f))).single().text)
    }

    @Test
    fun twoAdjacentLinesAreBothReturned() {
        val rec = recognizer(intArrayOf(1, 2))
        val ocr = PaddleRecognizer(rec, dict)
        val lines = ocr.recognize(image, listOf(quad(0f, 0f, 100f, 40f), quad(0f, 60f, 100f, 100f)))
        assertEquals(2, lines.size)
        assertEquals(listOf("AB", "AB"), lines.map { it.text })
    }

    @Test
    fun aRotatedCropSamplesTheSourceTurned() {
        // 2 wide, 3 tall source: columns 0 and 1, rows 0..2 with distinct grey levels.
        val src = ArgbImage(2, 3, IntArray(6) { 10 + it * 10 })
        val transform = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0)
        val out = FloatArray(3 * 3 * 2)
        ImageOps.cropToTensor(src, cropW = 2, cropH = 3, targetW = 3, targetH = 2, rotated = true, transform = transform, out = out)
        // Output (tx, ty) comes from source (width - 1 - ty, tx) = (1 - ty, tx), so the first
        // output row is source column 1: pixels 20, 40, 60.
        assertEquals(20f / 127.5f - 1f, out[0], 1e-4f)
        assertEquals(40f / 127.5f - 1f, out[1], 1e-4f)
        assertEquals(60f / 127.5f - 1f, out[2], 1e-4f)
    }
}
