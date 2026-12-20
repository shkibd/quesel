package org.quesel.core.ocr

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Text recognition: crop every detected quad with a homography (so slanted and rotated lines are
 * read along their own baseline), run the recognizer and decode its CTC output. Holds the input
 * tensor and the linear-system scratch of one call, so [copy] is needed per worker thread.
 */
class PaddleRecognizer(private val rec: OcrNet, private val dict: List<String>) {
    private var recTensor = FloatArray(0)
    /** Argmax of the last line, grown as needed instead of allocated per line. */
    private val ctc = CtcScratch()
    /** Homography and the 8x9 linear system are reused for every line, not allocated per box. */
    private val transform = DoubleArray(8)
    private val system = DoubleArray(72)
    private val shape = IntArray(4)
    /** Crop column coordinates, one per recognizer input column, reused across lines. */
    private var columnX = DoubleArray(0)
    /** The decoded text and character centres are per-line scratch too; [copy] gives each worker its own. */
    private val textScratch = StringBuilder()
    private var positionScratch = FloatArray(0)

    val net: OcrNet get() = rec
    val dictForBench: List<String> get() = dict

    /** The same network with fresh working buffers, for reading lines on another thread. */
    fun copy() = PaddleRecognizer(rec, dict)

    fun recognize(img: ArgbImage, quads: List<Quad>): List<TextLine> {
        if (quads.isEmpty()) return emptyList()
        val lines = ArrayList<TextLine>(quads.size)
        for (quad in quads) {
            val line = recognize(img, quad)
            if (line != null) lines.add(line)
        }
        return lines
    }

    /**
     * One quad, without the one-element list and the result list of the batch form: the line pool
     * calls this for every box on its hot path.
     */
    fun recognize(img: ArgbImage, quad: Quad): TextLine? {
        val targetWidth = shapeInto(quad, shape)
        val cropWidth = shape[0]
        val cropHeight = shape[1]
        val rotated = shape[3] != 0
        val plane = REC_HEIGHT * targetWidth
        if (recTensor.size < 3 * plane) recTensor = FloatArray(3 * plane)

        val timing = OcrTiming.enabled
        val tPrep = if (timing) System.nanoTime() else 0L
        ImageOps.homography(quad, cropWidth.toDouble(), cropHeight.toDouble(), system, transform)
        if (columnX.size < targetWidth) columnX = DoubleArray(targetWidth)
        ImageOps.cropToTensor(
            src = img,
            cropW = cropWidth,
            cropH = cropHeight,
            targetW = targetWidth,
            targetH = REC_HEIGHT,
            rotated = rotated,
            transform = transform,
            out = recTensor,
            columnX = columnX,
        )
        if (timing) prepNanos.addAndGet(System.nanoTime() - tPrep)

        val tDecode = if (timing) System.nanoTime() else 0L
        val steps = rec.classify(recTensor, intArrayOf(1, 3, REC_HEIGHT, targetWidth), ctc)
        val line = decodeCtc(ctc.ids, ctc.scores, steps, quad)
        if (timing) decodeNanos.addAndGet(System.nanoTime() - tDecode)
        return line
    }

    private fun decodeCtc(ids: IntArray, scores: FloatArray, steps: Int, quad: Quad): TextLine? {
        val text = textScratch
        text.setLength(0)
        if (positionScratch.size < max(1, steps)) positionScratch = FloatArray(max(1, steps))
        var positions = positionScratch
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
                    positionScratch = positions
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

        /** Widest first, in detection order for ties. Each width needs four distance calculations. */
        fun readOrder(quads: List<Quad>): List<Int> {
            val widths = IntArray(quads.size) { recWidth(quads[it]) }
            return widths.indices.sortedByDescending { widths[it] }
        }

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
