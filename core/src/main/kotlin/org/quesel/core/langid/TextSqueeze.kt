package org.quesel.core.langid

import java.io.ByteArrayOutputStream
import kotlin.math.min

/** CLD2's CheapSqueezeInplace and the snippet selection used before inference. */
internal object TextSqueeze {
    private const val PREDICTION_TABLE_SIZE = 4096
    private const val CHUNK = 48
    private const val SPACES_THRESHOLD_PERCENT = 30
    private const val PREDICT_THRESHOLD_PERCENT = 40

    /**
     * Removes chunks with many spaces or highly repetitive text, in place, and
     * returns the new length. [input] must have a few zero/space pad bytes after
     * [srcLength] (the scanner buffer does).
     */
    fun squeeze(input: ByteArray, srcLength: Int): Int {
        var src = 0
        var dst = 0
        var skipping = false
        val hash = IntArray(1)
        val predictions = IntArray(PREDICTION_TABLE_SIZE)
        val spaceThreshold = CHUNK * SPACES_THRESHOLD_PERCENT / 100
        val predictThreshold = CHUNK * PREDICT_THRESHOLD_PERCENT / 100

        while (src < srcLength) {
            var length = min(CHUNK, srcLength - src)
            while (src + length < input.size && input[src + length].toInt() and 0xC0 == 0x80) length++
            val spaces = countSpaces4(input, src, length)
            val predicted = countPredictedBytes(input, src, length, predictions, hash)
            if (spaces >= spaceThreshold || predicted >= predictThreshold) {
                if (!skipping) {
                    dst -= backscanToSpace(input, dst)
                    if (dst == 0) input[dst++] = ' '.code.toByte()
                    skipping = true
                }
            } else {
                if (skipping) {
                    val forward = forwardscanToSpace(input, src, length)
                    src += forward
                    length -= forward
                    skipping = false
                }
                if (length > 0) {
                    System.arraycopy(input, src, input, dst, length)
                    dst += length
                }
            }
            src += length
        }

        if (dst < srcLength - 3) {
            input[dst] = ' '.code.toByte()
            input[dst + 1] = ' '.code.toByte()
            input[dst + 2] = ' '.code.toByte()
            input[dst + 3] = 0
        } else if (dst < srcLength) {
            input[dst] = ' '.code.toByte()
        }
        return dst
    }

    /** Selects the whole text or five equally spread snippets of at most 700 bytes. */
    fun select(input: ByteArray, start: Int, textSize: Int): ByteArray {
        val out = ByteArrayOutputStream(textSize.coerceAtMost(705))
        if (textSize > 700) {
            val skip = (textSize - 700) / 6
            var end = start
            repeat(5) {
                val actualSkip = validPrefix(input, end, skip)
                val begin = end + actualSkip
                val actualSize = validPrefix(input, begin, 140)
                end = begin + actualSize
                out.write(input, begin, actualSize)
                out.write(' '.code)
            }
        } else {
            out.write(input, start, textSize)
        }
        return out.toByteArray()
    }

    private fun validPrefix(input: ByteArray, start: Int, maximum: Int): Int {
        val limit = min(input.size, start + maximum)
        var position = start
        while (position < limit) {
            val codepoint = Scripts.decode(input, position, limit)
            if (codepoint < 0) break
            position += Scripts.oneCharLen(input[position].toInt() and 0xFF)
        }
        return position - start
    }

    private fun countSpaces4(input: ByteArray, start: Int, length: Int): Int {
        var count = 0
        var index = 0
        while (index < (length and 3.inv())) {
            if (input[start + index] == ' '.code.toByte()) count++
            if (input[start + index + 1] == ' '.code.toByte()) count++
            if (input[start + index + 2] == ' '.code.toByte()) count++
            if (input[start + index + 3] == ' '.code.toByte()) count++
            index += 4
        }
        return count
    }

    private fun countPredictedBytes(
        input: ByteArray,
        start: Int,
        length: Int,
        table: IntArray,
        hashState: IntArray,
    ): Int {
        var hash = hashState[0]
        var position = start
        val limit = start + length
        var predicted = 0
        while (position < limit) {
            val first = input[position].toInt() and 0xFF
            var value = first
            val step = when {
                first < 0xC0 -> 1
                first and 0xE0 == 0xC0 -> {
                    value = (first shl 8) or (input[position + 1].toInt() and 0xFF)
                    2
                }
                first and 0xF0 == 0xE0 -> {
                    value = (first shl 16) or ((input[position + 1].toInt() and 0xFF) shl 8) or
                        (input[position + 2].toInt() and 0xFF)
                    3
                }
                else -> {
                    value = (first shl 24) or ((input[position + 1].toInt() and 0xFF) shl 16) or
                        ((input[position + 2].toInt() and 0xFF) shl 8) or
                        (input[position + 3].toInt() and 0xFF)
                    4
                }
            }
            position += step
            val old = table[hash]
            table[hash] = value
            if (value == old) predicted += step
            hash = ((hash shl 4) xor value) and 0xFFF
        }
        hashState[0] = hash
        return predicted
    }

    private fun backscanToSpace(input: ByteArray, dst: Int): Int {
        val upTo = min(dst, 32)
        var count = 0
        while (count < upTo) {
            if (input[dst - count - 1] == ' '.code.toByte()) return count
            count++
        }
        count = 0
        while (count < upTo) {
            if (input[dst - count].toInt() and 0xC0 != 0x80) return count
            count++
        }
        return 0
    }

    private fun forwardscanToSpace(input: ByteArray, start: Int, limit: Int): Int {
        val upTo = min(limit, 32)
        var count = 0
        while (count < upTo) {
            if (input[start + count] == ' '.code.toByte()) return count + 1
            count++
        }
        count = 0
        while (count < upTo) {
            if (input[start + count].toInt() and 0xC0 != 0x80) return count
            count++
        }
        return 0
    }
}
