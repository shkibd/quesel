package org.quesel.core.verify.overlay

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.text.EntityText
import org.quesel.core.text.TextLineSpan

/**
 * Independent base-compatibility check for the pure line/title extraction moved from
 * `ui/EntityFinder.kt` to `core/text/EntityText.kt`. The base functions are copied verbatim with
 * their `Triple` model and compared on scripted and random selections.
 */
class EntityTextBaseCompatTest {

    private data class OldLine(val first: Int, val second: Int, val third: String)

    private fun oldSplitLines(text: String): List<OldLine> {
        val lines = ArrayList<OldLine>()
        var offset = 0
        for (line in text.split('\n')) {
            lines += OldLine(offset, offset + line.length, line)
            offset += line.length + 1
        }
        return lines
    }

    private val SPACES = Regex("""\s+""")

    private fun oldTitle(lines: List<OldLine>, start: Int, end: Int): String {
        val index = lines.indexOfFirst { start in it.first..it.second }.coerceAtLeast(0)
        val line = lines.getOrNull(index) ?: return ""
        fun clean(s: String) = s.replace(SPACES, " ").trim().trim(',', '.', ':', ';', '-', '|').take(80)
        val same = clean(line.third.substring(0, (start - line.first).coerceIn(0, line.third.length)) + " " +
            line.third.substring((end - line.first).coerceIn(0, line.third.length)))
        if (same.count { it.isLetter() } >= 6) return same
        for (i in index - 1 downTo 0) {
            val t = clean(lines[i].third)
            if (t.count { it.isLetter() } >= 3 && t.none { it.isDigit() }) return t
        }
        for (i in index + 1 until lines.size) {
            val t = clean(lines[i].third)
            if (t.count { it.isLetter() } >= 3 && t.none { it.isDigit() }) return t
        }
        return ""
    }

    private fun spans(lines: List<OldLine>) = lines.map { TextLineSpan(it.first, it.second, it.third) }

    @Test
    fun splitLinesKeepsTheBaseRanges() {
        val texts = listOf(
            "",
            "one",
            "one\n",
            "\n",
            "\n\n\n",
            "a\nbb\nccc",
            "trailing\r\ncrlf\nline",
            "  spaces  \n\ttab\t",
        )
        for (text in texts) {
            val expected = oldSplitLines(text).map { Triple(it.first, it.second, it.third) }
            val actual = EntityText.splitLines(text).map { Triple(it.start, it.end, it.text) }
            assertEquals("split changed for '${text.replace("\n", "\\n")}'", expected, actual)
        }
    }

    @Test
    fun titleKeepsTheBaseChoiceForScriptedSelections() {
        val texts = listOf(
            "Dinner at Luigi's\n2026-12-09 20:00",
            "2026-12-09 20:00\nDinner at Luigi's",
            "Monday 9 December 2026\nStandup with the team\nRoom 4",
            "123 Main Street\nSpringfield",
            "Meet me at the pier\n09/12/2026 19:30\nBring snacks",
            "short\na\nbb\nccc",
            "no date here",
        )
        for (text in texts) {
            val lines = oldSplitLines(text)
            for (start in 0..text.length) {
                for (end in start..text.length) {
                    val expected = oldTitle(lines, start, end)
                    val actual = EntityText.title(spans(lines), start, end)
                    assertEquals("title changed for '$text' [$start,$end]", expected, actual)
                }
            }
        }
    }

    @Test
    fun titleKeepsTheBaseChoiceOnRandomSelections() {
        val random = Random(20261209)
        val words = listOf("2026-12-09", "12/08/2026", "19:30", "Dinner", "at", "Luigi's", "Room", "42", "Standup", "-", "…", "")
        repeat(300) { round ->
            val text = (0 until random.nextInt(1, 8)).joinToString(if (random.nextBoolean()) "\n" else " ") {
                words[random.nextInt(words.size)]
            }
            val lines = oldSplitLines(text)
            val start = random.nextInt(text.length + 1)
            val end = start + random.nextInt(text.length - start + 1)
            assertEquals("title changed for '${text.replace("\n", "\\n")}' [$start,$end] round $round",
                oldTitle(lines, start, end), EntityText.title(spans(lines), start, end))
        }
    }
}
