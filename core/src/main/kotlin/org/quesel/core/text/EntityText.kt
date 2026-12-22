package org.quesel.core.text

/** One line of a text with its character range; [end] is the position after the last character. */
data class TextLineSpan(val start: Int, val end: Int, val text: String)

/**
 * Pure text work for the entity actions: splitting a selection into lines and choosing the
 * title a calendar event gets from a date and the lines around it.
 */
object EntityText {
    private val SPACES = Regex("""\s+""")

    fun splitLines(text: String): List<TextLineSpan> {
        val lines = ArrayList<TextLineSpan>()
        var offset = 0
        for (line in text.split('\n')) {
            lines += TextLineSpan(offset, offset + line.length, line)
            offset += line.length + 1
        }
        return lines
    }

    /**
     * The nearest line with words on it, minus the date text: "Dinner at Luigi's" for a date line
     * under it.
     */
    fun title(lines: List<TextLineSpan>, start: Int, end: Int): String {
        val index = lines.indexOfFirst { start in it.start..it.end }.coerceAtLeast(0)
        val line = lines.getOrNull(index) ?: return ""
        fun clean(s: String) = s.replace(SPACES, " ").trim().trim(',', '.', ':', ';', '-', '|').take(80)
        val same = clean(line.text.substring(0, (start - line.start).coerceIn(0, line.text.length)) + " " +
            line.text.substring((end - line.start).coerceIn(0, line.text.length)))
        if (same.count { it.isLetter() } >= 6) return same
        for (i in index - 1 downTo 0) {
            val t = clean(lines[i].text)
            if (t.count { it.isLetter() } >= 3 && t.none { it.isDigit() }) return t
        }
        for (i in index + 1 until lines.size) {
            val t = clean(lines[i].text)
            if (t.count { it.isLetter() } >= 3 && t.none { it.isDigit() }) return t
        }
        return ""
    }
}
