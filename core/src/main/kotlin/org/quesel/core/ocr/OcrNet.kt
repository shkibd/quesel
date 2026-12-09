package org.quesel.core.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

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
