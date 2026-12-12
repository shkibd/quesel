package org.quesel.core.json

/**
 * Small, dependency-free JSON parser used for model configs and vocabularies.
 *
 * Values are returned as [Map] (objects), [List] (arrays), [String], [Long] for integral
 * numbers, [Double] for fractional/exponent numbers, [Boolean] and `null`.
 */
object MiniJson {
    /** Deepest nesting accepted; the app's own files nest three or four levels. */
    private const val MAX_DEPTH = 64

    fun parse(text: String): Any? = Parser(text).parseDocument()

    private class Parser(private val text: String) {
        private var pos = 0
        private val length = text.length

        fun parseDocument(): Any? {
            if (pos < length && text[pos] == '\uFEFF') pos++
            skipWhitespace()
            val value = readValue()
            skipWhitespace()
            if (pos != length) fail("trailing characters")
            return value
        }

        private fun readValue(): Any? {
            if (pos >= length) fail("unexpected end of input")
            return when (val c = text[pos]) {
                '{' -> nested { readObject() }
                '[' -> nested { readArray() }
                '"' -> readString()
                't' -> { expectLiteral("true"); true }
                'f' -> { expectLiteral("false"); false }
                'n' -> { expectLiteral("null"); null }
                '-', in '0'..'9' -> readNumber()
                else -> fail("unexpected character '$c'")
            }
        }

        private var depth = 0

        /** Bounds recursion: malformed input must end in a parse error, not a stack overflow. */
        private inline fun <T> nested(read: () -> T): T {
            if (++depth > MAX_DEPTH) fail("nested deeper than $MAX_DEPTH levels")
            return read().also { depth-- }
        }

        private fun readObject(): Map<String, Any?> {
            expect('{')
            skipWhitespace()
            val result = HashMap<String, Any?>()
            if (peek() == '}') {
                pos++
                return result
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("expected object key")
                val key = readString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                result[key] = readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> { pos++; return result }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun readArray(): List<Any?> {
            expect('[')
            skipWhitespace()
            val result = ArrayList<Any?>()
            if (peek() == ']') {
                pos++
                return result
            }
            while (true) {
                skipWhitespace()
                result.add(readValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> { pos++; return result }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun readString(): String {
            expect('"')
            val start = pos
            while (pos < length) {
                val c = text[pos]
                if (c == '"') {
                    val value = text.substring(start, pos)
                    pos++
                    return value
                }
                if (c == '\\') break
                if (c < ' ') fail("unescaped control character")
                pos++
            }
            val sb = StringBuilder()
            sb.append(text, start, pos)
            while (pos < length) {
                val c = text[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= length) fail("unfinished escape")
                        when (val e = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(readUnicodeEscape())
                            else -> fail("invalid escape '\\$e'")
                        }
                    }
                    else -> {
                        if (c < ' ') fail("unescaped control character")
                        sb.append(c)
                    }
                }
            }
            fail("unterminated string")
        }

        private fun readUnicodeEscape(): Char {
            if (pos + 4 > length) fail("truncated unicode escape")
            var value = 0
            for (k in 0 until 4) {
                val c = text[pos++]
                val digit = when (c) {
                    in '0'..'9' -> c - '0'
                    in 'a'..'f' -> c - 'a' + 10
                    in 'A'..'F' -> c - 'A' + 10
                    else -> fail("invalid hex digit '$c'")
                }
                value = (value shl 4) or digit
            }
            return value.toChar()
        }

        private fun readNumber(): Any {
            val start = pos
            val negative = peek() == '-'
            if (negative) pos++
            if (pos >= length) fail("truncated number")
            // Integers are accumulated as a negative Long so Long.MIN_VALUE, a legal JSON
            // integer, fits without a substring. Only an overflow or a fraction keeps the old
            // substring + toDouble() path, so the parsed values stay exactly the same.
            var value = 0L
            var overflow = false
            if (text[pos] == '0') {
                pos++
            } else if (text[pos] in '1'..'9') {
                value = -(text[pos] - '0').toLong()
                pos++
                while (pos < length && text[pos] in '0'..'9') {
                    val digit = (text[pos] - '0').toLong()
                    if (!overflow) {
                        if (value < (Long.MIN_VALUE + digit) / 10) overflow = true
                        else value = value * 10 - digit
                    }
                    pos++
                }
            } else {
                fail("invalid number")
            }
            var fractional = false
            if (pos < length && text[pos] == '.') {
                fractional = true
                pos++
                if (pos >= length || text[pos] !in '0'..'9') fail("invalid fraction")
                while (pos < length && text[pos] in '0'..'9') pos++
            }
            if (pos < length && (text[pos] == 'e' || text[pos] == 'E')) {
                fractional = true
                pos++
                if (pos < length && (text[pos] == '+' || text[pos] == '-')) pos++
                if (pos >= length || text[pos] !in '0'..'9') fail("invalid exponent")
                while (pos < length && text[pos] in '0'..'9') pos++
            }
            if (!fractional && !overflow) {
                if (negative) return value
                // A positive magnitude of 2^63 has no Long form; toLongOrNull() was null too.
                if (value != Long.MIN_VALUE) return -value
            }
            val token = text.substring(start, pos)
            return token.toDouble().also { if (!it.isFinite()) fail("number out of range") }
        }

        private fun expectLiteral(literal: String) {
            if (!text.startsWith(literal, pos)) fail("expected '$literal'")
            pos += literal.length
        }

        private fun expect(c: Char) {
            if (pos >= length || text[pos] != c) fail("expected '$c'")
            pos++
        }

        private fun peek(): Char {
            if (pos >= length) fail("unexpected end of input")
            return text[pos]
        }

        private fun skipWhitespace() {
            while (pos < length) {
                when (text[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }

        private fun fail(message: String): Nothing =
            throw IllegalArgumentException("JSON: $message at offset $pos")
    }
}
