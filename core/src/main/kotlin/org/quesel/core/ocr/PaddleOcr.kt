package org.quesel.core.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * One forward pass of a network: an NCHW float input (batch 1, [shape] = n, c, h, w; [input] may
 * be longer than needed) in, its first output and that output's shape out. Lets the same
 * pipeline run on ONNX Runtime (desktop tests) and ncnn (the app).
 */
fun interface OcrNet {
    fun run(input: FloatArray, shape: IntArray): Pair<FloatArray, IntArray>
}

/** [OcrNet] over an ONNX Runtime session. */
class OrtNet(private val session: OrtSession) : OcrNet {
    private val env = OrtEnvironment.getEnvironment()
    private val inputName = session.inputNames.first()

    override fun run(input: FloatArray, shape: IntArray): Pair<FloatArray, IntArray> {
        val n = shape.fold(1) { a, b -> a * b }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input, 0, n), LongArray(shape.size) { shape[it].toLong() }).use { t ->
            session.run(mapOf(inputName to t)).use { r ->
                val out = r.get(0) as OnnxTensor
                val outShape = out.info.shape.map { it.toInt() }.toIntArray()
                val data = FloatArray(outShape.fold(1) { a, b -> a * b })
                out.floatBuffer.get(data)
                return data to outShape
            }
        }
    }
}

/**
 * PP-OCRv5 detection + recognition pipeline. The networks are supplied by the caller ([OcrNet]:
 * ncnn in the app, ONNX Runtime in the desktop tests).
 */
class PaddleOcr(
    private val det: OcrNet,
    private val rec: OcrNet,
    private val dict: List<String>,
    private val post: DetPost = DetPost.V5,
) {
    constructor(det: OrtSession, rec: OrtSession, dict: List<String>) : this(OrtNet(det), OrtNet(rec), dict)

    /**
     * DB post-processing of a detector: pixel threshold, mean box score and unclip ratio. Each
     * detector generation is trained for its own values (its `inference.yml`); they are not
     * interchangeable.
     */
    class DetPost(val threshold: Float, val boxThreshold: Double, val unclipRatio: Double) {
        companion object {
            /** PP-OCRv5 mobile: 0.3 / 0.6 / 1.5 upstream; 0.35 cuts faint bridges between lines (parameter sweep). */
            val V5 = DetPost(0.35f, 0.6, 1.5)
            /** PP-OCRv6 tiny/small/medium, as their `inference.yml` ships. */
            val V6 = DetPost(0.2f, 0.45, 1.4)
        }
    }

    val detNet: OcrNet get() = det
    val recNet: OcrNet get() = rec
    val dictForBench: List<String> get() = dict

    /** The same networks with fresh working buffers, for reading lines on another thread. */
    fun copy() = PaddleOcr(det, rec, dict, post)

    private var detTensor = FloatArray(0)
    private var detProbabilities = FloatArray(0)
    private var detVisited = BooleanArray(0)
    private var detQueue = IntArray(0)
    private var componentXs = IntArray(0)
    private var componentYs = IntArray(0)
    private var recTensor = FloatArray(0)

    fun detect(img: ArgbImage, maxSide: Int = 960): List<Quad> {
        require(maxSide > 0) { "maxSide must be positive" }
        val srcW = img.width
        val srcH = img.height
        val scale = min(1.0, maxSide.toDouble() / max(srcW, srcH))
        val dstW = max(32, (round(srcW * scale / 32.0).toInt()) * 32)
        val dstH = max(32, (round(srcH * scale / 32.0).toInt()) * 32)
        val tensorSize = 3 * dstW * dstH
        if (detTensor.size != tensorSize) detTensor = FloatArray(tensorSize)
        ImageOps.resizeToBgrTensor(img, dstW, dstH, detTensor)

        val (out, shape) = det.run(detTensor, intArrayOf(1, 3, dstH, dstW))
        val probH = shape[shape.size - 2]
        val probW = shape[shape.size - 1]
        detProbabilities = out
        return postProcess(probW, probH, srcW, srcH)
    }

    fun recognize(img: ArgbImage, quads: List<Quad>): List<TextLine> {
        if (quads.isEmpty()) return emptyList()
        val count = quads.size
        val plans = Array(count) { index -> buildPlan(index, quads[index]) }
        val order = IntArray(count) { it }
        for (i in 1 until count) {
            val value = order[i]
            var j = i - 1
            while (j >= 0 && plans[order[j]].targetWidth > plans[value].targetWidth) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = value
        }

        val lines = arrayOfNulls<TextLine>(count)
        var start = 0
        while (start < count) {
            val end = min(count, start + BATCH_SIZE)
            var maxWidth = 0
            for (i in start until end) {
                maxWidth = max(maxWidth, plans[order[i]].targetWidth)
            }
            val batchSize = end - start
            val batchFloats = batchSize * 3 * REC_HEIGHT * maxWidth
            // Grow only: a line narrower than the widest one already read reuses the buffer.
            if (recTensor.size < batchFloats) {
                recTensor = FloatArray(batchFloats)
            } else {
                java.util.Arrays.fill(recTensor, 0, batchFloats, 0.0f)
            }
            val plane = REC_HEIGHT * maxWidth
            val tPrep = System.nanoTime()
            for (i in start until end) {
                val plan = plans[order[i]]
                ImageOps.cropToTensor(
                    src = img,
                    cropW = plan.cropWidth,
                    cropH = plan.cropHeight,
                    targetW = plan.targetWidth,
                    targetH = REC_HEIGHT,
                    rotated = plan.rotated,
                    transform = plan.transform,
                    out = recTensor,
                    outOffset = (i - start) * 3 * plane,
                    outStride = maxWidth,
                )
            }
            prepNanos.addAndGet(System.nanoTime() - tPrep)
            runRecognitionBatch(plans, order, start, batchSize, maxWidth, lines)
            start = end
        }
        return lines.filterNotNull()
    }

    /** Detect + recognize; lines are returned in reading order (top to bottom, then left). */
    fun run(img: ArgbImage, maxSide: Int = 960): List<TextLine> {
        return readingOrder(recognize(img, detect(img, maxSide)))
    }

    private fun postProcess(probW: Int, probH: Int, srcW: Int, srcH: Int): List<Quad> {
        val total = probW * probH
        if (detVisited.size < total) {
            detVisited = BooleanArray(total)
            detQueue = IntArray(total)
        } else {
            java.util.Arrays.fill(detVisited, 0, total, false)
        }

        val boxes = ArrayList<Quad>()
        val scaleX = srcW.toFloat() / probW
        val scaleY = srcH.toFloat() / probH
        for (start in 0 until total) {
            if (detVisited[start] || detProbabilities[start] <= post.threshold) continue
            var head = 0
            var tail = 0
            detQueue[tail++] = start
            detVisited[start] = true
            var componentSize = 0
            var probabilitySum = 0.0
            while (head < tail) {
                val pixel = detQueue[head++]
                if (componentSize == componentXs.size) growComponentBuffers()
                val x = pixel % probW
                val y = pixel / probW
                componentXs[componentSize] = x
                componentYs[componentSize] = y
                componentSize++
                probabilitySum += detProbabilities[pixel]

                val xFrom = max(0, x - 1)
                val xTo = min(probW - 1, x + 1)
                val yFrom = max(0, y - 1)
                val yTo = min(probH - 1, y + 1)
                for (ny in yFrom..yTo) {
                    val row = ny * probW
                    for (nx in xFrom..xTo) {
                        val next = row + nx
                        if (!detVisited[next] && detProbabilities[next] > post.threshold) {
                            detVisited[next] = true
                            detQueue[tail++] = next
                        }
                    }
                }
            }

            // The cheap mean-confidence reject comes before the geometry: a rejected component
            // does not need its minimum-area rectangle fitted.
            if (probabilitySum / componentSize < post.boxThreshold) continue
            val rect = Geometry.minAreaRect(componentXs, componentYs, componentSize)
            if (rect.minSide < MIN_COMPONENT_SIDE) continue
            val unclipped = Geometry.unclip(rect, post.unclipRatio)
            if (unclipped.minSide < MIN_UNCLIPPED_SIDE) continue

            val corners = unclipped.corners()
            val xs = FloatArray(4)
            val ys = FloatArray(4)
            for (i in 0 until 4) {
                xs[i] = (corners[2 * i] * scaleX).coerceIn(0.0, srcW.toDouble()).toFloat()
                ys[i] = (corners[2 * i + 1] * scaleY).coerceIn(0.0, srcH.toDouble()).toFloat()
            }
            Geometry.startAtTopLeft(xs, ys)
            boxes.add(Quad(xs, ys))
        }
        // Bounds once per box: the comparator used to allocate a FloatArray on every comparison.
        if (boxes.size < 2) return boxes
        return boxes.map { q -> val b = q.bounds(); OrderedBox(q, (b[1] / 10.0f).toInt(), b[0]) }
            .sortedWith(compareBy<OrderedBox> { it.band }.thenBy { it.left })
            .map { it.quad }
    }

    private fun growComponentBuffers() {
        val newSize = max(4096, componentXs.size * 2)
        componentXs = componentXs.copyOf(newSize)
        componentYs = componentYs.copyOf(newSize)
    }

    private fun buildPlan(index: Int, quad: Quad): CropPlan {
        val shape = recShape(quad)
        val transform = ImageOps.homography(quad, shape.cropWidth.toDouble(), shape.cropHeight.toDouble())
        return CropPlan(index, quad, shape.cropWidth, shape.cropHeight, shape.targetWidth, shape.rotated, transform)
    }

    @Suppress("LongParameterList")
    private fun runRecognitionBatch(
        plans: Array<CropPlan>,
        order: IntArray,
        start: Int,
        batchSize: Int,
        maxWidth: Int,
        lines: Array<TextLine?>,
    ) {
        val (out, shape) = rec.run(recTensor, intArrayOf(batchSize, 3, REC_HEIGHT, maxWidth))
        require(shape.size >= 2) { "unexpected recognition output rank" }
        // ONNX gives (batch, steps, classes); ncnn drops the batch: (steps, classes).
        val batches = if (shape.size >= 3) shape[shape.size - 3] else 1
        val steps = shape[shape.size - 2]
        val classes = shape[shape.size - 1]
        val buffer = FloatBuffer.wrap(out)
        for (batch in 0 until min(batchSize, batches)) {
            val plan = plans[order[start + batch]]
            val tDecode = System.nanoTime()
            val line = decodeCtc(buffer, batch * steps * classes, steps, classes, plan.quad)
            decodeNanos.addAndGet(System.nanoTime() - tDecode)
            if (line != null) lines[plan.index] = line
        }
    }

    private fun decodeCtc(
        buffer: FloatBuffer,
        base: Int,
        steps: Int,
        classes: Int,
        quad: Quad,
    ): TextLine? {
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
            val offset = base + time * classes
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

    private fun readingOrder(lines: List<TextLine>): List<TextLine> {
        if (lines.size < 2) return lines
        val keyed = ArrayList<PositionedLine>(lines.size)
        for (line in lines) {
            val bounds = line.quad.bounds()
            keyed.add(PositionedLine(line, bounds[1], bounds[0]))
        }
        keyed.sortWith(compareBy<PositionedLine> { it.top }.thenBy { it.left })
        return keyed.map { it.line }
    }

    private class CropPlan(
        val index: Int,
        val quad: Quad,
        val cropWidth: Int,
        val cropHeight: Int,
        val targetWidth: Int,
        val rotated: Boolean,
        val transform: DoubleArray,
    )

    companion object {
        /** Time spent cropping lines into tensors and decoding reader output (debug traces). */
        val prepNanos = java.util.concurrent.atomic.AtomicLong()
        val decodeNanos = java.util.concurrent.atomic.AtomicLong()
        private const val BATCH_SIZE = 1 // CPU: batching pads every line to the widest one and measured ~2.5x slower
        private const val REC_HEIGHT = 48
        private const val MIN_REC_WIDTH = 8
        private const val MAX_REC_WIDTH = 3200
        private const val MIN_COMPONENT_SIDE = 3.0
        private const val MIN_UNCLIPPED_SIDE = 5.0
        private const val MAX_HEIGHT_RATIO = 1.45f
        private const val MAX_LINE_GAP = 0.75f
        private const val LEFT_EDGE_TOLERANCE = 0.15f
        /** Largest space between pieces of one row, in text heights. */
        private const val MAX_WORD_GAP = 1.2f
        /** About 8 degrees. */
        private const val MAX_ANGLE_DIFFERENCE = 0.14f

        private data class PositionedLine(val line: TextLine, val top: Float, val left: Float)

        /** A detected box with its sort keys, so sorting does not recompute bounds per comparison. */
        private class OrderedBox(val quad: Quad, val band: Int, val left: Float)

        /** How [recognize] crops a box and what input width it feeds the recognizer. */
        private class RecShape(val cropWidth: Int, val cropHeight: Int, val rotated: Boolean, val targetWidth: Int)

        /** The one definition of the recognizer input geometry, shared by [buildPlan] and [recWidth]. */
        private fun recShape(quad: Quad): RecShape {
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
            return RecShape(cropWidth, cropHeight, rotated, targetWidth)
        }

        /** The input width [recognize] uses for [quad]: the longer side, scaled to REC_HEIGHT. */
        fun recWidth(quad: Quad): Int = recShape(quad).targetWidth

        private class MutableBlock {
            val lines = ArrayList<TextLine>()
            /** See [closedQuote]; recomputed only when a line is appended, not for every candidate. */
            private var closed = false
            /** The last line's angle and bounds in its own frame, reused by [canFollow]. */
            var lastAngle = 0f; private set
            var lastBounds = FloatArray(0); private set

            fun append(line: TextLine) {
                lines.add(line); closed = computeClosedQuote()
                val quad = line.quad; lastAngle = quad.angle()
                lastBounds = quad.boundsIn(if (abs(lastAngle) < TextBlock.UPRIGHT) 0f else lastAngle)
            }

            fun lastQuad(): Quad = lines[lines.size - 1].quad
            fun closedQuote(): Boolean = closed

            /** A quotation that opened on the first line and closed on the last: the next line is its reply. */
            private fun computeClosedQuote(): Boolean {
                val first = lines[0].text.trimStart()
                val last = lines[lines.size - 1].text.trimEnd().trimEnd('.', ',', '!', '?', ':', ';', '…')
                return first.isNotEmpty() && first[0] in OPEN_QUOTES && last.length > 1 && last[last.length - 1] in CLOSE_QUOTES
            }
        }

        private const val OPEN_QUOTES = "\"„“«‘'‚"
        private const val CLOSE_QUOTES = "\"”“»’'"

        /**
         * Whether [nextQuad] continues the paragraph that the last line of a block ends. Compared in
         * that line's frame ([lastAngle]/[lastBounds]); [nextBounds0] is the next line's upright bounds.
         */
        private fun canFollow(
            lastAngle: Float, lastBounds: FloatArray, nextQuad: Quad, nextAngle: Float, nextBounds0: FloatArray,
        ): Boolean {
            if (abs(lastAngle - nextAngle) > MAX_ANGLE_DIFFERENCE) return false
            val theta = if (abs(lastAngle) < TextBlock.UPRIGHT) 0f else lastAngle
            val last = lastBounds
            val next = if (theta == 0f) nextBounds0 else nextQuad.boundsIn(theta)
            val lastHeight = last[3] - last[1]
            val nextHeight = next[3] - next[1]
            if (lastHeight <= 0.0f || nextHeight <= 0.0f) return false
            val maxHeight = max(lastHeight, nextHeight)
            val minHeight = min(lastHeight, nextHeight)
            if (maxHeight / minHeight > MAX_HEIGHT_RATIO) return false
            // Another piece of the same slanted row (LineMerge joins upright pieces only, and keeps
            // columns apart): within a word gap.
            if (theta != 0f && abs((next[1] + next[3]) / 2 - (last[1] + last[3]) / 2) < 0.5f * minHeight) {
                val hGap = max(next[0] - last[2], last[0] - next[2])
                return hGap < maxHeight * MAX_WORD_GAP
            }
            val gap = next[1] - last[3]
            if (gap > maxHeight * MAX_LINE_GAP) return false
            val overlap = min(last[2], next[2]) - max(last[0], next[0])
            if (overlap > 0.0f) return true
            val lastWidth = last[2] - last[0]
            val nextWidth = next[2] - next[0]
            val leftDifference = abs(next[0] - last[0])
            return leftDifference <= max(8.0f, max(lastWidth, nextWidth) * LEFT_EDGE_TOLERANCE)
        }

        /**
         * [lines] of one block in reading order within the block's own frame: rows top to bottom,
         * pieces of one row left to right. A slanted row split into pieces (not merged, since only
         * upright pieces are) otherwise reads in the order of their raised or lowered tops.
         */
        private fun inRows(lines: List<TextLine>): List<TextLine> {
            if (lines.size < 2) return lines
            val theta = TextBlock.frameAngle(lines)
            val framed = lines.map { it to it.quad.boundsIn(theta) }.sortedBy { (it.second[1] + it.second[3]) / 2 }
            val rows = ArrayList<MutableList<Pair<TextLine, FloatArray>>>()
            for (f in framed) {
                val b = f.second; val c = (b[1] + b[3]) / 2; val h = b[3] - b[1]
                val row = rows.lastOrNull()?.takeIf { r ->
                    val rb = r[0].second; abs((rb[1] + rb[3]) / 2 - c) < 0.5f * min(h, rb[3] - rb[1])
                }
                if (row != null) row.add(f) else rows.add(mutableListOf(f))
            }
            return rows.flatMap { r -> r.sortedBy { it.second[0] }.map { it.first } }
        }

        /**
         * Groups lines into paragraphs/blocks for translation overlays. Lines must be in reading
         * order; the result preserves that order.
         */
        fun groupBlocks(lines: List<TextLine>): List<TextBlock> {
            if (lines.isEmpty()) return emptyList()
            val ordered = if (lines.size < 2) {
                lines
            } else {
                val keyed = ArrayList<PositionedLine>(lines.size)
                for (line in lines) {
                    val bounds = line.quad.bounds()
                    keyed.add(PositionedLine(line, bounds[1], bounds[0]))
                }
                keyed.sortWith(compareBy<PositionedLine> { it.top }.thenBy { it.left })
                keyed.map { it.line }
            }
            val blocks = ArrayList<MutableBlock>()
            for (line in ordered) {
                // The next line's keys do not depend on the candidate block: compute them once.
                val nextAngle = line.quad.angle(); val nextBounds0 = line.quad.bounds()
                val target = blocks.lastOrNull {
                    !it.closedQuote() && canFollow(it.lastAngle, it.lastBounds, line.quad, nextAngle, nextBounds0)
                } ?: MutableBlock().also { blocks.add(it) }
                target.append(line)
            }
            return blocks.map { TextBlock(inRows(it.lines)) }
        }
    }
}
