package org.quesel.core.text

/**
 * Inline emphasis in one line of Markdown, found left to right in one pass.
 *
 * The renderer used to run a regex with lazy `(.+?)` groups: every unmatched opening marker
 * scanned to the end of the line, quadratic on a long paragraph (which an AI answer renders on
 * the UI thread). A closing marker that is missing after one opening is missing for every later
 * opening too, so a failed search stops that marker for the rest of the line. The markers and the
 * results are the same as the old pattern's.
 */
object MarkdownInline {
    /** The style of a token; the marker characters themselves are outside [Token.start]..[Token.end]. */
    enum class Kind { BOLD, CODE, ITALIC }

    /**
     * One match: [start] and [end] bound the content without the `**`, `__`, `` ` `` or `*`/`_`;
     * [matchStart] and [matchEnd] bound the whole match with its markers, for the text between
     * matches.
     */
    class Token(val start: Int, val end: Int, val kind: Kind, val matchStart: Int, val matchEnd: Int)

    fun tokens(s: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        // Emphasis markers cannot cross a line, so the line's end bounds every search on it.
        var lineEnd = lineLimit(s, 0)
        // A missing closer stays missing for later openings of the same marker on this line.
        var boldStar = true
        var boldUnderscore = true
        var codeMark = true
        var italicStar = true
        var italicUnderscore = true
        while (i < s.length) {
            // A code span may carry the loop over a line break the scanner never visited.
            if (i > lineEnd) {
                lineEnd = lineLimit(s, i)
                boldStar = true
                boldUnderscore = true
                italicStar = true
                italicUnderscore = true
            }
            val c = s[i]
            var next = -1
            when {
                c == '*' -> {
                    if (boldStar && i + 1 < s.length && s[i + 1] == '*') {
                        val close = closing(s, i + 2, "**", lineEnd)
                        if (close >= 0) { out += Token(i + 2, close, Kind.BOLD, i, close + 2); next = close + 2 } else boldStar = false
                    }
                    if (next < 0 && italicStar && opensItalic(s, i, '*')) {
                        val close = closingItalic(s, i + 2, '*', lineEnd)
                        if (close >= 0) { out += Token(i + 1, close, Kind.ITALIC, i, close + 1); next = close + 1 } else italicStar = false
                    }
                }
                c == '_' -> {
                    if (boldUnderscore && i + 1 < s.length && s[i + 1] == '_') {
                        val close = closing(s, i + 2, "__", lineEnd)
                        if (close >= 0) { out += Token(i + 2, close, Kind.BOLD, i, close + 2); next = close + 2 } else boldUnderscore = false
                    }
                    if (next < 0 && italicUnderscore && opensItalic(s, i, '_')) {
                        val close = closingItalic(s, i + 2, '_', lineEnd)
                        if (close >= 0) { out += Token(i + 1, close, Kind.ITALIC, i, close + 1); next = close + 1 } else italicUnderscore = false
                    }
                }
                c == '`' && codeMark -> {
                    // A code span may cross line breaks: its class is "anything but a backtick".
                    // An immediate backtick is an empty span, not a closer for this opening.
                    val close = s.indexOf('`', i + 1)
                    if (close > i + 1) { out += Token(i + 1, close, Kind.CODE, i, close + 1); next = close + 1 }
                    else if (close < 0) codeMark = false
                }
                isLineTerminator(c) -> {
                    boldStar = true
                    boldUnderscore = true
                    italicStar = true
                    italicUnderscore = true
                    lineEnd = lineLimit(s, i + 1)
                }
            }
            i = if (next >= 0) next else i + 1
        }
        return out
    }

    /** The first [marker] at or after [from], before [limit], with at least one character before it; -1 when none. */
    private fun closing(s: String, from: Int, marker: String, limit: Int): Int {
        var p = s.indexOf(marker, from)
        while (p >= 0 && p + marker.length <= limit) {
            if (p > from) return p
            p = s.indexOf(marker, p + 1) // empty content: the lazy group needs one character
        }
        return -1
    }

    /** The first closing [marker] before [limit] whose neighbours satisfy the old lookarounds; -1 when none. */
    private fun closingItalic(s: String, from: Int, marker: Char, limit: Int): Int {
        var p = s.indexOf(marker, from)
        while (p >= 0 && p < limit) {
            val before = s[p - 1]
            val after = if (p + 1 < s.length) s[p + 1] else null
            if (!isSpace(before) && (after == null || !(isWord(after) || after == marker))) return p
            p = s.indexOf(marker, p + 1)
        }
        return -1
    }

    /** The old regex's opening lookarounds for a single `*` or `_`. */
    private fun opensItalic(s: String, i: Int, marker: Char): Boolean {
        if (i + 1 >= s.length || isSpace(s[i + 1])) return false
        if (i == 0) return true
        val before = s[i - 1]
        return !isWord(before) && (marker == '_' || before != '*')
    }

    /** Where the line that starts at [from] ends: `.` in the old pattern did not cross these. */
    private fun lineLimit(s: String, from: Int): Int {
        var i = from
        while (i < s.length && !isLineTerminator(s[i])) i++
        return i
    }

    // Java regex \w, \s and its line terminators in their default (ASCII) meaning, as the old pattern read them.
    private fun isWord(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'
    private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'
    private fun isLineTerminator(c: Char) = c == '\n' || c == '\r' || c == '\u0085' || c == '\u2028' || c == '\u2029'
}
