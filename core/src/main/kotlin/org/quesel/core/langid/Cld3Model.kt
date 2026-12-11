package org.quesel.core.langid

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * The trained CLD3 network shipped as `app/src/main/assets/langid/cld3.bin`.
 * The arrays are read once and never changed, so one instance can serve many threads.
 */
class Cld3Model private constructor(
    /** Softmax row order, upstream language codes (`de`, `zh-Latn`, ...). */
    val languages: List<String>,
    val embeddings: List<Embedding>,
    val hiddenRows: Int,
    val hiddenCols: Int,
    val hidden: FloatArray,
    val hiddenBias: FloatArray,
    val softmaxRows: Int,
    val softmaxCols: Int,
    val softmax: FloatArray,
    val softmaxBias: FloatArray,
) {
    /** One uint8 embedding matrix with one float16 scale per row. */
    class Embedding(
        val rows: Int,
        val cols: Int,
        val featureSpaces: Int,
        val dim: Int,
        val domainSize: Int,
        val concatOffset: Int,
        val weights: ByteArray,
        val scales: FloatArray,
    )

    val languageCount: Int get() = languages.size

    companion object {
        private const val MAGIC = 0x33444c43 // "CLD3" little-endian
        private const val VERSION = 1

        /** Reads and validates the asset. The stream is left open; callers own it. */
        fun read(input: InputStream): Cld3Model {
            val reader = Reader(input.readBytes())
            if (reader.u32() != MAGIC) throw IOException("not a CLD3 asset")
            if (reader.u32() != VERSION) throw IOException("unsupported CLD3 asset version")
            val languageCount = reader.count(1024)
            val languages = ArrayList<String>(languageCount)
            repeat(languageCount) { languages.add(reader.string()) }
            val embeddingCount = reader.count(16)
            val embeddings = ArrayList<Embedding>(embeddingCount)
            repeat(embeddingCount) {
                val rows = reader.count(1 shl 16)
                val cols = reader.count(1 shl 16)
                val spaces = reader.u32()
                val dim = reader.u32()
                val domain = reader.u32()
                val offset = reader.u32()
                val quant = reader.u32()
                val scales = reader.count(1 shl 16)
                if (quant != 1 || scales != rows) throw IOException("unsupported CLD3 embedding")
                if (rows.toLong() * cols > 32L shl 20) throw IOException("CLD3 embedding too large")
                val weights = reader.bytes(rows * cols)
                val scaleValues = FloatArray(scales) { Float.fromBits(reader.u16() shl 16) }
                embeddings.add(Embedding(rows, cols, spaces, dim, domain, offset, weights, scaleValues))
            }
            val hiddenRows = reader.count(1 shl 12)
            val hiddenCols = reader.count(1 shl 16)
            if (hiddenRows <= 0 || hiddenCols <= 0 || hiddenRows.toLong() * hiddenCols > 1L shl 20) {
                throw IOException("CLD3 hidden layer too large")
            }
            val hidden = reader.floats(hiddenRows * hiddenCols)
            val hiddenBias = reader.floats(reader.count(1 shl 16))
            val softmaxRows = reader.count(1 shl 12)
            val softmaxCols = reader.count(1 shl 16)
            if (softmaxRows <= 0 || softmaxCols <= 0 || softmaxRows.toLong() * softmaxCols > 1L shl 20) {
                throw IOException("CLD3 softmax layer too large")
            }
            val softmax = reader.floats(softmaxRows * softmaxCols)
            val softmaxBias = reader.floats(reader.count(1 shl 16))
            if (softmaxRows != hiddenBias.size || softmaxBias.size != languages.size) {
                throw IOException("CLD3 layer sizes disagree")
            }
            return Cld3Model(languages, embeddings, hiddenRows, hiddenCols, hidden, hiddenBias,
                softmaxRows, softmaxCols, softmax, softmaxBias)
        }
    }

    private class Reader(private val data: ByteArray) {
        private var position = 0

        val remaining: Int get() = data.size - position

        fun u8(): Int {
            if (position >= data.size) throw EOFException("truncated CLD3 asset")
            return data[position++].toInt() and 0xFF
        }

        fun u16(): Int = u8() or (u8() shl 8)

        fun u32(): Int {
            val value = u16() or (u16() shl 16)
            if (value < 0) throw IOException("CLD3 asset field out of range")
            return value
        }

        fun raw32(): Int = u16() or (u16() shl 16)

        fun count(limit: Int): Int {
            val value = u32()
            if (value > limit) throw IOException("CLD3 asset count out of range")
            return value
        }

        fun bytes(size: Int): ByteArray {
            if (size < 0 || size > remaining) throw EOFException("truncated CLD3 asset")
            val value = data.copyOfRange(position, position + size)
            position += size
            return value
        }

        fun floats(size: Int): FloatArray {
            if (size < 0 || size.toLong() * 4 > remaining) throw EOFException("truncated CLD3 asset")
            val values = FloatArray(size)
            for (index in 0 until size) values[index] = Float.fromBits(raw32())
            return values
        }

        fun string(): String {
            val size = u16()
            if (size > remaining) throw EOFException("truncated CLD3 asset")
            val value = String(data, position, size, Charsets.UTF_8)
            position += size
            return value
        }
    }
}
