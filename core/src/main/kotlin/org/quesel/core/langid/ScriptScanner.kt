package org.quesel.core.langid

/**
 * CLD2's ScriptScanner in plain-text mode: copies runs of letters in one script,
 * replaces every run of non-letters with one space, and lowercases the result.
 * The state tables are replaced by JVM Unicode data; see [Scripts].
 */
internal class ScriptScanner(
    private val input: ByteArray,
    private val inputStart: Int,
    inputLength: Int,
) {
    class Span {
        var buffer: ByteArray = ByteArray(0)
        var textBytes = 0
        var ulscript = 0
        var truncated = false
    }

    private var next = inputStart
    private var length = inputLength
    private val buffer = ByteArray(kMaxScriptBuffer)
    private val lowerBuffer = ByteArray(kMaxScriptLowerBuffer)

    fun getOneScriptSpan(span: Span): Boolean {
        span.buffer = buffer
        span.textBytes = 0
        span.ulscript = 0
        span.truncated = false
        var putSoftLimit = kMaxScriptBytes - kWithinScriptTail
        if (kMaxScriptBytes <= length && length < 2 * kMaxScriptBytes) putSoftLimit = length / 2

        buffer[0] = ' '.code.toByte()
        buffer[1] = 0
        var take = 0
        var put = 1
        var spanscript = 0
        var sc = 0

        val skip = skipToFrontOfSpan()
        next += skip
        length -= skip
        if (length <= 0) return false
        val first = Scripts.decode(input, next, next + length)
        spanscript = if (first < 0) 0 else Scripts.letterScript(first)
        span.ulscript = spanscript

        while (take < length) {
            var needBreak = false
            while (take < length) {
                val tlen = Scripts.oneCharLen(input[next + take].toInt() and 0xFF)
                val codepoint = Scripts.decode(input, next + take, next + length)
                sc = if (codepoint < 0) 0 else Scripts.letterScript(codepoint)
                System.arraycopy(input, next + take, buffer, put, tlen)
                if (sc != spanscript && sc != Scripts.INHERITED) {
                    if (sc == 0) {
                        needBreak = true
                    } else {
                        val following = scriptAt(next + take + tlen)
                        if (following != 0 && following != spanscript) needBreak = true
                    }
                }
                if (needBreak) break
                take += tlen
                put += tlen
                if (put >= kMaxScriptBytes) {
                    span.truncated = true
                    break
                }
            }

            while (take < length) {
                val skipped = scanToLetter(next + take, length - take)
                take += skipped
                if (take >= length) break
                val tlen = Scripts.oneCharLen(input[next + take].toInt() and 0xFF)
                val codepoint = Scripts.decode(input, next + take, next + length)
                sc = if (codepoint < 0) 0 else Scripts.letterScript(codepoint)
                if (sc != 0) break
                take += tlen
            }

            buffer[put++] = ' '.code.toByte()
            if (sc != spanscript && sc != Scripts.INHERITED) break
            if (put >= putSoftLimit) {
                span.truncated = true
                break
            }
        }

        while (take > 0 && take < length && (input[next + take].toInt() and 0xC0) == 0x80) {
            take--
            put--
        }
        next += take
        length -= take
        buffer[put] = ' '.code.toByte()
        buffer[put + 1] = ' '.code.toByte()
        buffer[put + 2] = ' '.code.toByte()
        buffer[put + 3] = 0
        span.textBytes = put
        return true
    }

    fun getOneScriptSpanLower(span: Span): Boolean {
        if (!getOneScriptSpan(span)) return false
        lower(span)
        return true
    }

    /** Lowercases the span's letters with the JVM's Unicode data, in place. */
    private fun lower(span: Span) {
        val source = span.buffer
        val limit = span.textBytes + 3
        var read = 0
        var write = 0
        while (read < limit) {
            val codepoint = Scripts.decode(source, read, limit)
            if (codepoint < 0) {
                lowerBuffer[write++] = source[read++]
                continue
            }
            read += Scripts.oneCharLen(source[read].toInt() and 0xFF)
            write = Scripts.encode(Character.toLowerCase(codepoint), lowerBuffer, write)
        }
        lowerBuffer[write] = 0
        span.buffer = lowerBuffer
        span.textBytes = write - 3
    }

    private fun skipToFrontOfSpan(): Int {
        var skip = 0
        while (skip < length) {
            skip += scanToLetter(next + skip, length - skip)
            if (skip >= length) return length
            val tlen = Scripts.oneCharLen(input[next + skip].toInt() and 0xFF)
            val codepoint = Scripts.decode(input, next + skip, next + length)
            if (codepoint >= 0 && Scripts.letterScript(codepoint) != 0) return skip
            skip += tlen
        }
        return skip
    }

    /** Bytes up to the next letter or mark; the input is interchange-valid. */
    private fun scanToLetter(start: Int, limit: Int): Int {
        var position = 0
        while (position < limit) {
            val length = Scripts.oneCharLen(input[start + position].toInt() and 0xFF)
            if (start + position + length > start + limit) return limit
            val codepoint = Scripts.decode(input, start + position, start + limit)
            if (codepoint >= 0 && Scripts.letterScript(codepoint) != 0) return position
            position += length
        }
        return position
    }

    private fun scriptAt(position: Int): Int {
        if (position >= next + length) return 0
        val codepoint = Scripts.decode(input, position, next + length)
        return if (codepoint < 0) 0 else Scripts.letterScript(codepoint)
    }

    private companion object {
        const val kMaxScriptBuffer = 40960
        const val kMaxScriptLowerBuffer = kMaxScriptBuffer * 3 / 2
        const val kMaxScriptBytes = kMaxScriptBuffer - 32
        const val kWithinScriptTail = 32
    }
}
