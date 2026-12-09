package org.quesel.core.verify.ocr

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Geometry
import org.quesel.core.ocr.ImageOps
import org.quesel.core.ocr.OcrNet
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

/** The pre-refactor `PaddleOcr`, copied from commit 17d54e6, for behavioural comparison only. */
class BasePaddleOcr(
    private val det: OcrNet,
    private val rec: OcrNet,
    private val dict: List<String>,
    private val post: DetPost = DetPost.V5,
) {
    class DetPost(val threshold: Float, val boxThreshold: Double, val unclipRatio: Double) {
        companion object {
            val V5 = DetPost(0.35f, 0.6, 1.5)
            val V6 = DetPost(0.2f, 0.45, 1.4)
        }
    }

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
            for (i in start until end) maxWidth = max(maxWidth, plans[order[i]].targetWidth)
            val batchSize = end - start
            val batchFloats = batchSize * 3 * REC_HEIGHT * maxWidth
            if (recTensor.size < batchFloats) {
                recTensor = FloatArray(batchFloats)
            } else {
                java.util.Arrays.fill(recTensor, 0, batchFloats, 0.0f)
            }
            val plane = REC_HEIGHT * maxWidth
            for (i in start until end) {
                val plan = plans[order[i]]
                OldImageOps.cropToTensor(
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
            runRecognitionBatch(plans, order, start, batchSize, maxWidth, lines)
            start = end
        }
        return lines.filterNotNull()
    }

    fun run(img: ArgbImage, maxSide: Int = 960): List<TextLine> =
        BaseTextLayout.readingOrder(recognize(img, detect(img, maxSide)))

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
        val batches = if (shape.size >= 3) shape[shape.size - 3] else 1
        val steps = shape[shape.size - 2]
        val classes = shape[shape.size - 1]
        val buffer = FloatBuffer.wrap(out)
        for (batch in 0 until min(batchSize, batches)) {
            val plan = plans[order[start + batch]]
            val line = decodeCtc(buffer, batch * steps * classes, steps, classes, plan.quad)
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
                if (required > positions.size) positions = positions.copyOf(max(required, positions.size * 2))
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

    private class CropPlan(
        val index: Int,
        val quad: Quad,
        val cropWidth: Int,
        val cropHeight: Int,
        val targetWidth: Int,
        val rotated: Boolean,
        val transform: DoubleArray,
    )

    private class OrderedBox(val quad: Quad, val band: Int, val left: Float)

    private class RecShape(val cropWidth: Int, val cropHeight: Int, val rotated: Boolean, val targetWidth: Int)

    companion object {
        private const val BATCH_SIZE = 1
        private const val REC_HEIGHT = 48
        private const val MIN_REC_WIDTH = 8
        private const val MAX_REC_WIDTH = 3200
        private const val MIN_COMPONENT_SIDE = 3.0
        private const val MIN_UNCLIPPED_SIDE = 5.0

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
            val aspect = if (rotated) cropHeight.toDouble() / cropWidth else cropWidth.toDouble() / cropHeight
            val targetWidth = min(MAX_REC_WIDTH, max(MIN_REC_WIDTH, ceil(REC_HEIGHT * aspect).toInt()))
            return RecShape(cropWidth, cropHeight, rotated, targetWidth)
        }

        fun recWidth(quad: Quad): Int = recShape(quad).targetWidth
    }
}
