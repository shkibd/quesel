package org.quesel.core.vision

import org.quesel.core.geom.Box

/**
 * PP-PicoDet 320 decoding: four levels (stride 8/16/32/64, grids 40/20/10/5) of 80 class scores
 * and 4 x 8 distance bins per anchor. Pure arithmetic, testable without the model.
 */
object PicoDet {
    const val INPUT = 320
    const val CLASSES = 80
    /** Class and box tensor per feature level. */
    const val OUTPUTS = 8
    private const val REG_MAX = 7
    private val STRIDES = intArrayOf(8, 16, 32, 64)

    class Detection(val box: Box, val score: Float, val label: Int)

    /** Decodes one feature level; [origin]/[scale] map input pixels back to the screenshot. */
    @Suppress("LongParameterList")
    fun decode(
        cls: FloatArray, clsShape: IntArray, dis: FloatArray, disShape: IntArray,
        stride: Int, originX: Float, originY: Float, scaleX: Float, scaleY: Float,
        imageWidth: Int, imageHeight: Int, scoreThreshold: Float,
    ): List<Detection> {
        val n = if (clsShape.size == 3) clsShape[1] else clsShape[0]
        val classes = if (clsShape.size == 3) clsShape[2] else clsShape[1]
        val m = if (disShape.size == 3) disShape[1] else disShape[0]
        if (classes != CLASSES || n != m || n == 0) return emptyList()
        val grid = INPUT / stride
        if (grid * grid != n) return emptyList()
        val out = ArrayList<Detection>()
        val probs = FloatArray(REG_MAX + 1)
        for (idx in 0 until n) {
            var best = 0; var score = 0f
            val base = idx * classes
            for (c in 0 until CLASSES) {
                val s = cls[base + c]
                if (s > score) { score = s; best = c }
            }
            if (score < scoreThreshold) continue
            val col = idx % grid; val row = idx / grid
            val cx = (col + 0.5f) * stride; val cy = (row + 0.5f) * stride
            var dl = 0f; var dt = 0f; var dr = 0f; var db = 0f
            for (side in 0 until 4) {
                var max = Float.NEGATIVE_INFINITY
                for (b in 0..REG_MAX) {
                    val v = dis[idx * 32 + side * 8 + b]
                    probs[b] = v
                    if (v > max) max = v
                }
                var sum = 0f
                for (b in 0..REG_MAX) { probs[b] = kotlin.math.exp(probs[b] - max); sum += probs[b] }
                var d = 0f
                // The division stays: multiplying by 1/sum rounds differently and changes boxes.
                for (b in 0..REG_MAX) d += b * probs[b] / sum
                d *= stride
                when (side) { 0 -> dl = d; 1 -> dt = d; 2 -> dr = d; 3 -> db = d }
            }
            val l = ((cx - dl).coerceIn(0f, INPUT.toFloat())) * scaleX + originX
            val t = ((cy - dt).coerceIn(0f, INPUT.toFloat())) * scaleY + originY
            val r = ((cx + dr).coerceIn(0f, INPUT.toFloat())) * scaleX + originX
            val b = ((cy + db).coerceIn(0f, INPUT.toFloat())) * scaleY + originY
            val box = Box(l, t, r, b).clamp(imageWidth, imageHeight)
            if (box.width < 2f || box.height < 2f) continue
            out += Detection(box, score, best)
        }
        return out
    }

    /** Per-class non-maximum suppression (the COCO boxes of one class overlap only when they are the same object). */
    fun nms(dets: List<Detection>, threshold: Float = 0.45f): List<Detection> {
        if (dets.size < 2) return dets
        val out = ArrayList<Detection>(dets.size)
        // One grouping pass in first-appearance order, not one scan of the whole list per class.
        for (group in dets.groupBy { it.label }.values) {
            val kept = ArrayList<Detection>()
            for (d in group.sortedByDescending { it.score }) if (kept.none { it.box.iou(d.box) > threshold }) kept += d
            out += kept
        }
        return out
    }

    /** The smallest box containing the tap; boxes below [minAreaFrac] of the screen are ignored. */
    fun choose(dets: List<Detection>, tapX: Float, tapY: Float, width: Int, height: Int,
               minAreaFrac: Float = 0.0012f): Detection? {
        val minArea = width * height * minAreaFrac
        val maxArea = width * height * 0.8f
        return dets.asSequence()
            .filter { it.box.area in minArea..maxArea }
            .filter { it.box.contains(tapX, tapY, pad = 6f) }
            .minWithOrNull(compareBy<Detection>({ it.box.area }, { -it.score }))
    }

    /**
     * Pairs tensors by shape (anchor count, 80 vs 32 columns), not position. A level without
     * its two tensors is an error, not a silent drop.
     */
    fun decodeAll(
        outputs: List<Pair<FloatArray, IntArray>>, originX: Float, originY: Float,
        scaleX: Float, scaleY: Float, imageWidth: Int, imageHeight: Int,
        scoreThreshold: Float = 0.30f,
    ): List<Detection> {
        require(outputs.size == OUTPUTS) { "PicoDet needs $OUTPUTS outputs, got ${outputs.size}" }
        val missing = STRIDES.indices.filter { level ->
            val anchors = anchorsOf(level)
            outputs.none { isClassTensor(it.second, anchors) } || outputs.none { isBoxTensor(it.second, anchors) }
        }
        check(missing.isEmpty()) {
            "PicoDet export is missing a tensor for level(s) $missing; shapes " +
                outputs.joinToString { it.second.contentToString() }
        }
        val all = ArrayList<Detection>()
        for (level in STRIDES.indices) {
            val anchors = anchorsOf(level)
            val cls = outputs.first { isClassTensor(it.second, anchors) }
            val dis = outputs.first { isBoxTensor(it.second, anchors) }
            all += decode(cls.first, cls.second, dis.first, dis.second, STRIDES[level], originX, originY,
                scaleX, scaleY, imageWidth, imageHeight, scoreThreshold)
        }
        return nms(all)
    }

    private fun anchorsOf(level: Int): Int {
        val grid = INPUT / STRIDES[level]
        return grid * grid
    }

    /** Anchor count of a `[n, classes]` or `[1, n, classes]` tensor. */
    private fun anchorCount(shape: IntArray): Int = if (shape.size == 3) shape[1] else if (shape.size == 2) shape[0] else -1

    private fun classCount(shape: IntArray): Int = if (shape.size == 3) shape[2] else if (shape.size == 2) shape[1] else -1

    private fun isClassTensor(shape: IntArray, anchors: Int): Boolean =
        anchorCount(shape) == anchors && classCount(shape) == CLASSES

    private fun isBoxTensor(shape: IntArray, anchors: Int): Boolean =
        anchorCount(shape) == anchors && classCount(shape) == 4 * (REG_MAX + 1)
}
