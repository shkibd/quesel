package org.quesel.core.verify.ocr

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.CtcScratch
import org.quesel.core.ocr.ImageOps
import org.quesel.core.ocr.OcrNet
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine

/** The pre-3.8 `PaddleRecognizer` (commit d72b8c2), copied unchanged for comparison. */
/**
 * Text recognition: crop every detected quad with a homography (so slanted and rotated lines are
 * read along their own baseline), run the recognizer and decode its CTC output. Holds the input
 * tensor and the linear-system scratch of one call, so [copy] is needed per worker thread.
 */
class OldPaddleRecognizer(private val rec: OcrNet, private val dict: List<String>) {
    private var recTensor = FloatArray(0)
    /** Argmax of the last line, grown as needed instead of allocated per line. */
    private val ctc = CtcScratch()
    /** Homography and the 8x9 linear system are reused for every line, not allocated per box. */
    private val transform = DoubleArray(8)
    private val system = DoubleArray(72)
    private val shape = IntArray(4)

    val net: OcrNet get() = rec
    val dictForBench: List<String> get() = dict

    /** The same network with fresh working buffers, for reading lines on another thread. */
    fun copy() = OldPaddleRecognizer(rec, dict)

    fun recognize(img: ArgbImage, quads: List<Quad>): List<TextLine> {
        if (quads.isEmpty()) return emptyList()
        val lines = ArrayList<TextLine>(quads.size)
        for (quad in quads) {
            val targetWidth = shapeInto(quad, shape)
            val cropWidth = shape[0]
            val cropHeight = shape[1]
            val rotated = shape[3] != 0
            val plane = REC_HEIGHT * targetWidth
            if (recTensor.size < 3 * plane) recTensor = FloatArray(3 * plane)

            val tPrep = System.nanoTime()
            ImageOps.homography(quad, cropWidth.toDouble(), cropHeight.toDouble(), system, transform)
            ImageOps.cropToTensor(
                src = img,
                cropW = cropWidth,
                cropH = cropHeight,
                targetW = targetWidth,
                targetH = REC_HEIGHT,
                rotated = rotated,
                transform = transform,
                out = recTensor,
            )
            prepNanos.addAndGet(System.nanoTime() - tPrep)

            val tDecode = System.nanoTime()
            val steps = rec.classify(recTensor, intArrayOf(1, 3, REC_HEIGHT, targetWidth), ctc)
            val line = decodeCtc(ctc.ids, ctc.scores, steps, quad)
            decodeNanos.addAndGet(System.nanoTime() - tDecode)
            if (line != null) lines.add(line)
        }
        return lines
    }

    private fun decodeCtc(ids: IntArray, scores: FloatArray, steps: Int, quad: Quad): TextLine? {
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
                if (required > positions.size) {
                    positions = positions.copyOf(max(required, positions.size * 2))
                }
                for (i in 0 until character.length) positions[characterCount++] = position
                emittedCharacters++
                confidenceSum += runMax
            }
        }

        for (time in 0 until steps) {
            val bestClass = ids[time]
            val bestProbability = scores[time]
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

    private fun characterFor(classIndex: Int): String? {
        return when {
            classIndex <= 0 -> null
            classIndex <= dict.size -> dict[classIndex - 1]
            classIndex == dict.size + 1 -> " "
            else -> null
        }
    }

    companion object {
        /** Time spent cropping lines into tensors (debug traces). */
        val prepNanos = java.util.concurrent.atomic.AtomicLong()
        /** Time spent in the reader call, including the forward pass and the argmax (debug traces). */
        val decodeNanos = java.util.concurrent.atomic.AtomicLong()

        private const val REC_HEIGHT = 48
        private const val MIN_REC_WIDTH = 8
        private const val MAX_REC_WIDTH = 3200

        /** The input width [recognize] uses for [quad]: the longer side, scaled to REC_HEIGHT. */
        fun recWidth(quad: Quad): Int = shapeInto(quad, null)

        /**
         * Fills [out] (when not null) with cropWidth, cropHeight, targetWidth and the rotated
         * flag, and returns the target width: the one definition of the recognizer input
         * geometry. A null [out] keeps [recWidth], a sort key, allocation-free.
         */
        private fun shapeInto(quad: Quad, out: IntArray?): Int {
            val xs = quad.xs
            val ys = quad.ys
            val top = hypot((xs[1] - xs[0]).toDouble(), (ys[1] - ys[0]).toDouble())
            val bottom = hypot((xs[2] - xs[3]).toDouble(), (ys[2] - ys[3]).toDouble())
            val left = hypot((xs[3] - xs[0]).toDouble(), (ys[3] - ys[0]).toDouble())
            val right = hypot((xs[2] - xs[1]).toDouble(), (ys[2] - ys[1]).toDouble())
            val cropWidth = max(1, max(top, bottom).roundToInt())
            val cropHeight = max(1, max(left, right).roundToInt())
            val rotated = cropHeight.toDouble() >= 1.5 * cropWidth
            val aspect = if (rotated) {
                cropHeight.toDouble() / cropWidth
            } else {
                cropWidth.toDouble() / cropHeight
            }
            val targetWidth = min(MAX_REC_WIDTH, max(MIN_REC_WIDTH, ceil(REC_HEIGHT * aspect).toInt()))
            if (out != null) {
                out[0] = cropWidth
                out[1] = cropHeight
                out[2] = targetWidth
                out[3] = if (rotated) 1 else 0
            }
            return targetWidth
        }
    }
}
