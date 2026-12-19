package org.quesel.core.ocr6t

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.quesel.core.geom.Quad

/** One word of a line: text in logical order, quad in image pixels and its confidence. */
class Ocr6tWord(val text: String, val quad: Quad, val confidence: Float)

/** One recognised line: text in logical order, quad in image pixels and its confidence. */
class Ocr6tLine(
    val text: String,
    val quad: Quad,
    val confidence: Float,
    val words: List<Ocr6tWord>,
)

/** Per-stage timings in milliseconds, as reported by the engine. */
class Ocr6tStageTimes(
    val decodeMs: Double,
    val detPreMs: Double,
    val detInferMs: Double,
    val detPostMs: Double,
    val cropMs: Double,
    val clsMs: Double,
    val loadMs: Double,
    val recMs: Double,
    val totalMs: Double,
)

/** One image's result; [missingModels] lists optional model directories that were absent. */
class Ocr6tResult(
    val width: Int,
    val height: Int,
    val lines: List<Ocr6tLine>,
    val missingModels: List<String>,
    val stages: Ocr6tStageTimes,
)

/** Decodes the single little-endian byte array that the JNI shim returns. */
internal object Ocr6tResultCodec {
    private const val MAGIC = 0x3652434f // "OCR6" in little-endian bytes

    fun decode(bytes: ByteArray): Ocr6tResult {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        check(b.int == MAGIC) { "bad ocr6t result header" }
        val width = b.int
        val height = b.int
        val lineCount = count(b)
        val missingCount = count(b)
        val stages = Ocr6tStageTimes(
            b.double, b.double, b.double, b.double, b.double,
            b.double, b.double, b.double, b.double,
        )
        val missing = List(missingCount) { string(b) }
        val lines = List(lineCount) {
            val text = string(b)
            val confidence = b.float
            val quad = quad(b)
            val words = List(count(b)) {
                val wordText = string(b)
                val wordConfidence = b.float
                Ocr6tWord(wordText, quad(b), wordConfidence)
            }
            Ocr6tLine(text, quad, confidence, words)
        }
        check(b.remaining() == 0) { "trailing bytes in ocr6t result" }
        return Ocr6tResult(width, height, lines, missing, stages)
    }

    private fun count(b: ByteBuffer): Int {
        val n = b.int
        check(n >= 0 && n <= b.remaining()) { "bad count in ocr6t result" }
        return n
    }

    private fun string(b: ByteBuffer): String {
        val n = count(b)
        val bytes = ByteArray(n)
        b.get(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun quad(b: ByteBuffer): Quad {
        val xs = FloatArray(4)
        val ys = FloatArray(4)
        for (i in 0 until 4) {
            xs[i] = b.float
            ys[i] = b.float
        }
        return Quad(xs, ys)
    }
}
