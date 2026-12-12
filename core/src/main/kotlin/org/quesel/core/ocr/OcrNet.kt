package org.quesel.core.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * Whether the OCR hot path collects timing counters (nanoTime calls and atomics). The app sets
 * it once at start from BuildConfig.DEBUG, which core cannot see: release builds leave the
 * counters at zero instead of paying for them on every line and every read. The debug log that
 * prints the counters is unchanged.
 */
object OcrTiming {
    /** Set once at start, before any read; only the debug log reads the counters afterwards. */
    @JvmField @Volatile var enabled = false
}

/**
 * Per-worker scratch for [OcrNet.classify]: the greedy CTC argmax result of the last line.
 * The default holds a full-width line for every bundled reader (at most about 400 steps);
 * a larger output grows it, so a line is not normally inferred twice.
 */
class CtcScratch(initial: Int = 1024) {
    var ids = IntArray(initial)
    var scores = FloatArray(initial)

    fun ensure(capacity: Int) {
        if (ids.size >= capacity) return
        ids = IntArray(capacity)
        scores = FloatArray(capacity)
    }
}

/**
 * One forward pass of a network: an NCHW float input (batch 1, [shape] = n, c, h, w; [input] may
 * be longer than needed) in, its first output and that output's shape out. Lets the same
 * pipeline run on ONNX Runtime (desktop tests) and ncnn (the app).
 */
fun interface OcrNet {
    fun run(input: FloatArray, shape: IntArray): Pair<FloatArray, IntArray>

    /**
     * One forward pass plus the greedy CTC argmax over the last axis, written to [out] and
     * returning the number of steps. The default runs [run] and scans in Kotlin; ncnn overrides
     * it to decode on the native Mat, so the steps x classes tensor never reaches the JVM.
     */
    fun classify(input: FloatArray, shape: IntArray, out: CtcScratch): Int {
        val (data, outShape) = run(input, shape)
        require(outShape.size >= 2) { "unexpected recognition output rank" }
        val steps = outShape[outShape.size - 2]
        val classes = outShape[outShape.size - 1]
        out.ensure(steps)
        var offset = 0
        for (time in 0 until steps) {
            var bestClass = 0
            var bestProbability = data[offset]
            for (classIndex in 1 until classes) {
                val probability = data[offset + classIndex]
                if (probability > bestProbability) {
                    bestProbability = probability
                    bestClass = classIndex
                }
            }
            out.ids[time] = bestClass
            out.scores[time] = bestProbability
            offset += classes
        }
        return steps
    }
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
