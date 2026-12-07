package org.quesel.core.vision

/**
 * PP-PicoDet 320 output decoding. The exported ncnn graph runs the sigmoid/objectness part; each
 * of the four feature levels gives 80 class scores and 4 x 8 distribution bins per anchor:
 *
 *   level  stride  grid    class tensor  box tensor
 *   0       8      40x40   [1600, 80]    [1600, 32]
 *   1      16      20x20   [ 400, 80]    [ 400, 32]
 *   2      32      10x10   [ 100, 80]    [ 100, 32]
 *   3      64       5x5    [  25, 80]    [  25, 32]
 *
 * Softmax over the eight bins gives the distance to each box side in stride units, as in
 * PaddleDetection's PicoDet post-processing. Pure arithmetic, so it is testable without the model.
 */
object PicoDet {
    const val INPUT = 320
    const val CLASSES = 80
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
        for (label in dets.map { it.label }.distinct()) {
            val group = dets.filter { it.label == label }.sortedByDescending { it.score }
            val kept = ArrayList<Detection>()
            for (d in group) if (kept.none { it.box.iou(d.box) > threshold }) kept += d
            out += kept
        }
        return out
    }

    /**
     * The object under the finger: the smallest box containing the tap. A spurious tiny box would
     * win that comparison, so boxes below [minAreaFrac] of the screen are ignored.
     */
    fun choose(dets: List<Detection>, tapX: Float, tapY: Float, width: Int, height: Int,
               minAreaFrac: Float = 0.0012f): Detection? {
        val minArea = width * height * minAreaFrac
        val maxArea = width * height * 0.8f
        return dets.asSequence()
            .filter { it.box.area in minArea..maxArea }
            .filter { it.box.contains(tapX, tapY, pad = 6f) }
            .minWithOrNull(compareBy<Detection>({ it.box.area }, { -it.score }))
    }

    /** Decodes all eight output tensors (class/box pairs per level). */
    @Suppress("LongParameterList")
    fun decodeAll(
        outputs: List<Pair<FloatArray, IntArray>>, originX: Float, originY: Float,
        scaleX: Float, scaleY: Float, imageWidth: Int, imageHeight: Int,
        scoreThreshold: Float = 0.30f,
    ): List<Detection> {
        if (outputs.size < STRIDES.size * 2) return emptyList()
        val all = ArrayList<Detection>()
        for (level in STRIDES.indices) {
            val (cls, cs) = outputs[level * 2]
            val (dis, ds) = outputs[level * 2 + 1]
            all += decode(cls, cs, dis, ds, STRIDES[level], originX, originY, scaleX, scaleY,
                imageWidth, imageHeight, scoreThreshold)
        }
        return nms(all)
    }
}
