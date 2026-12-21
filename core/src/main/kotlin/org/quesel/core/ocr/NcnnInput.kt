package org.quesel.core.ocr

/** One input of [NcnnNet.runInputs]: an ncnn blob name, its data and its ncnn shape (c, h, w; fewer for 1D and 2D). */
class NcnnInput(val name: String, val data: FloatArray, vararg shape: Int) {
    private val shape: IntArray = shape

    init { require(shape.size in 1..3) { "ncnn input $name: 1 to 3 dims" } }

    /** The four ints the JNI call takes for each input: dims, c, h, w. */
    internal fun shapeInto(out: IntArray, at: Int) {
        out[at] = shape.size
        out[at + 1] = if (shape.size == 3) shape[0] else 1
        out[at + 2] = if (shape.size >= 2) shape[shape.size - 2] else 1
        out[at + 3] = shape[shape.size - 1]
    }
}
