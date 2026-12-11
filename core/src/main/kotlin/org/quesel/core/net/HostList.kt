package org.quesel.core.net

import java.io.Reader

/**
 * The scanning half of [BlocklistParser]. Line ranges are trimmed, comment-stripped, tokenized
 * and validated in place, so a 200k-line list allocates no line Strings, Regex matcher or token
 * lists: only a host token that reaches the normalizer becomes a String.
 */
internal object HostList {
    private const val MAX_HOST = 253
    private const val MAX_LABEL = 63
    private const val READ_BUFFER = 8192

    fun parse(text: String): Set<String> {
        val hosts = LinkedHashSet<String>()
        var lineStart = 0
        while (lineStart <= text.length) {
            var lineEnd = lineStart
            while (lineEnd < text.length && text[lineEnd] != '\n' && text[lineEnd] != '\r') lineEnd++
            host(text, lineStart, lineEnd)?.let { hosts.add(it) }
            if (lineEnd >= text.length) break
            lineStart = lineEnd + 1
            if (text[lineEnd] == '\r' && lineStart < text.length && text[lineStart] == '\n') lineStart++
        }
        return hosts
    }

    /**
     * Reads [reader] line by line and passes every accepted line's host to [sink], in the same
     * order and under the same line rules as [parse]. Duplicates are delivered once per line; the
     * caller's set or [HostSet.Builder] drops them. The line buffer is reused.
     *
     * There is deliberately no line-length cap: a hosts-file line can be arbitrarily long in its
     * whitespace run or comment tail and still yield a short second token, which [parse] accepts,
     * so skipping long lines would drop hosts.
     */
    fun parse(reader: Reader, sink: (String) -> Unit) {
        val line = StringBuilder()
        val buffer = CharArray(READ_BUFFER)
        var afterCarriageReturn = false
        while (true) {
            var read = reader.read(buffer)
            if (read < 0) break
            if (read == 0) {
                // A Reader may return 0 only for an empty buffer; a broken one that also does it
                // for a non-empty buffer must not spin this loop, so take one char through
                // read(), which blocks until there is one or returns -1.
                val single = reader.read()
                if (single < 0) break
                buffer[0] = single.toChar()
                read = 1
            }
            var index = 0
            while (index < read) {
                val c = buffer[index++]
                if (afterCarriageReturn) {
                    afterCarriageReturn = false
                    // "\r\n" is one line end, exactly as parse(text) advances past it.
                    if (c == '\n') continue
                }
                when (c) {
                    '\r' -> {
                        emit(line, sink)
                        line.setLength(0)
                        afterCarriageReturn = true
                    }
                    '\n' -> {
                        emit(line, sink)
                        line.setLength(0)
                    }
                    else -> line.append(c)
                }
            }
        }
        // parse(text) also scans the last range: an unterminated final line, or the empty range
        // after a final line end. Emitting what is left in the buffer covers both.
        emit(line, sink)
    }

    private fun emit(line: StringBuilder, sink: (String) -> Unit) {
        host(line, 0, line.length)?.let(sink)
    }

    /** The host of one line, or null when the line is a comment, a rule or an invalid name. */
    private fun host(text: CharSequence, rawStart: Int, rawEnd: Int): String? {
        var start = rawStart
        var end = rawEnd
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start >= end) return null
        if (text[start] == '#' || text[start] == '!') return null
        // An inline comment starts at the first " #" or "\t#", the two forms the old parser
        // stripped one after the other; the marker itself needs a blank before it.
        var i = start
        while (i + 1 < end) {
            if ((text[i] == ' ' || text[i] == '\t') && text[i + 1] == '#') { end = i; break }
            i++
        }
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start >= end) return null
        if (text[start] == '|' && start + 1 < end && text[start + 1] == '|' && text[end - 1] == '^') {
            return normalize(text, start + 2, end - 1)
        }
        var tokenEnd = start
        while (tokenEnd < end && !isAsciiSpace(text[tokenEnd])) tokenEnd++
        if (tokenEnd == end) return normalize(text, start, end)
        if (!isHostsAddress(text, start, tokenEnd)) return null
        var secondStart = tokenEnd
        while (secondStart < end && isAsciiSpace(text[secondStart])) secondStart++
        if (secondStart == end) return null
        var secondEnd = secondStart
        while (secondEnd < end && !isAsciiSpace(text[secondEnd])) secondEnd++
        return normalize(text, secondStart, secondEnd)
    }

    /**
     * The base parser split tokens on Java's regex `\\s`, which is this ASCII set, not the wider
     * Unicode whitespace that `Char.isWhitespace` (used for trimming) covers.
     */
    private fun isAsciiSpace(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

    private fun isHostsAddress(text: CharSequence, start: Int, end: Int): Boolean {
        val expected = when (end - start) {
            7 -> "0.0.0.0"
            9 -> "127.0.0.1"
            else -> return false
        }
        for (offset in expected.indices) {
            if (text[start + offset] != expected[offset]) return false
        }
        return true
    }

    /** Lowercase DNS name with at least two labels; IP addresses and single labels are rejected. */
    private fun normalize(text: CharSequence, from: Int, to: Int): String? {
        val host = text.subSequence(from, to).toString().trim().removeSuffix(".").lowercase()
        if (host.isEmpty() || host.length > MAX_HOST) return null
        var labels = 1
        var labelLength = 0
        var lastDot = -1
        for (index in host.indices) {
            val c = host[index]
            if (c == '.') {
                if (labelLength == 0 || labelLength > MAX_LABEL) return null
                labels++
                labelLength = 0
                lastDot = index
            } else {
                if (!(c.isLetterOrDigit() || c == '-' || c == '_')) return null
                labelLength++
            }
        }
        if (labelLength == 0 || labelLength > MAX_LABEL) return null
        if (labels < 2) return null
        // An all-numeric last label is an IP address, not a domain.
        for (index in lastDot + 1 until host.length) if (!host[index].isDigit()) return host
        return null
    }
}
