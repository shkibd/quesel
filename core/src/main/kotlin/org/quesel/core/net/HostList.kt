package org.quesel.core.net

/**
 * The scanning half of [BlocklistParser]. Line ranges are trimmed, comment-stripped, tokenized
 * and validated in place, so a 200k-line list allocates no line Strings, Regex matcher or token
 * lists: only a host token that reaches the normalizer becomes a String.
 */
internal object HostList {
    private const val MAX_HOST = 253
    private const val MAX_LABEL = 63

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

    /** The host of one line, or null when the line is a comment, a rule or an invalid name. */
    private fun host(text: String, rawStart: Int, rawEnd: Int): String? {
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

    private fun isHostsAddress(text: String, start: Int, end: Int): Boolean =
        (end - start == 7 && text.regionMatches(start, "0.0.0.0", 0, 7)) ||
            (end - start == 9 && text.regionMatches(start, "127.0.0.1", 0, 9))

    /** Lowercase DNS name with at least two labels; IP addresses and single labels are rejected. */
    private fun normalize(text: String, from: Int, to: Int): String? {
        val host = text.substring(from, to).trim().removeSuffix(".").lowercase()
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
