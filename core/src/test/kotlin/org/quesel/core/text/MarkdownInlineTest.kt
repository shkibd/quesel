package org.quesel.core.text

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * The linear inline scanner must produce exactly the tokens the renderer's old lazy regex found,
 * and must stay fast on a long line of unmatched markers.
 */
class MarkdownInlineTest {
    private enum class OldKind { BOLD, CODE, ITALIC }

    /** The pattern the renderer used before [MarkdownInline] (421d694 `ui/Markdown.kt`). */
    private val oldPattern = Regex("""\*\*(.+?)\*\*|__(.+?)__|`([^`]+)`|(?<![\w*])\*(?!\s)(.+?)(?<!\s)\*(?![\w*])|(?<!\w)_(?!\s)(.+?)(?<!\s)_(?!\w)""")

    /** The content the old renderer appended for one match: the group without its markers. */
    private fun oldContent(m: MatchResult): String = when {
        m.groups[1] != null -> m.groupValues[1]
        m.groups[2] != null -> m.groupValues[2]
        m.groups[3] != null -> m.groupValues[3]
        m.groups[4] != null -> m.groupValues[4]
        else -> m.groupValues[5]
    }

    private fun oldTokens(s: String): List<Pair<OldKind, String>> = oldPattern.findAll(s).map { m ->
        val kind = when {
            m.groups[1] != null || m.groups[2] != null -> OldKind.BOLD
            m.groups[3] != null -> OldKind.CODE
            else -> OldKind.ITALIC
        }
        kind to oldContent(m)
    }.toList()

    /** The old renderer's plain text: source between matches, each match by its content. */
    private fun oldPlainText(s: String): String {
        val out = StringBuilder()
        var last = 0
        for (m in oldPattern.findAll(s)) {
            out.append(s, last, m.range.first)
            out.append(oldContent(m))
            last = m.range.last + 1
        }
        out.append(s, last, s.length)
        return out.toString()
    }

    /** The same text built from [MarkdownInline.Token]s the way `ui/Markdown.inline` does. */
    private fun newPlainText(s: String): String {
        val out = StringBuilder()
        var last = 0
        for (t in MarkdownInline.tokens(s)) {
            out.append(s, last, t.matchStart)
            out.append(s, t.start, t.end)
            last = t.matchEnd
        }
        out.append(s, last, s.length)
        return out.toString()
    }

    private fun newTokens(s: String): List<Pair<OldKind, String>> = MarkdownInline.tokens(s).map { t ->
        val kind = when (t.kind) {
            MarkdownInline.Kind.BOLD -> OldKind.BOLD
            MarkdownInline.Kind.CODE -> OldKind.CODE
            MarkdownInline.Kind.ITALIC -> OldKind.ITALIC
        }
        kind to s.substring(t.start, t.end)
    }

    @Test
    fun matchesTheOldPatternOnTypicalLines() {
        val lines = listOf(
            "**bold** and *italic* and `code`",
            "a __strong__ word and _em_ word",
            "**a* b**",
            "*a**b*",
            "____",
            "****",
            "` `",
            "``",
            "`a**b`",
            "**unclosed and *open and `code",
            "an *italic with a **bold** inside* end",
            "2 * 3 and a_b_c and snake_case",
            "** bold ** and * space * and ` code `",
            "\\\\*escaped*?",
            "",
        )
        for (line in lines) assertEquals("tokens for '$line'", oldTokens(line), newTokens(line))
    }

    @Test
    fun matchesTheOldPatternOnRandomText() {
        // The alphabet covers markers, word characters, spaces and the line terminators the old
        // `.` and `\s` read in their own way.
        val alphabet = "ab AB012 *_`\n\r\t"
        val random = Random(20261211)
        repeat(3000) {
            val length = random.nextInt(0, 48)
            val text = String(CharArray(length) { alphabet[random.nextInt(alphabet.length)] })
            assertEquals("tokens for '${text.replace("\n", "\\n").replace("\r", "\\r")}'",
                oldTokens(text), newTokens(text))
        }
    }

    @Test
    fun plainTextMatchesTheOldRenderer() {
        val lines = listOf(
            "**bold** and *italic* and `code`",
            "a __strong__ word and _em_ word",
            "**a* b** *x* `y**z`",
            "before **bold** after and `code` end",
            "`a\nb` and *c\nd*",
            "",
        )
        for (line in lines) assertEquals("plain text for '$line'", oldPlainText(line), newPlainText(line))
    }

    @Test
    fun plainTextMatchesTheOldRendererOnRandomText() {
        // The alphabet the review named: markers, letters, a space, a newline, é and a digit.
        val alphabet = "*_`ab \né1"
        val random = Random(421_694)
        repeat(3000) {
            val text = String(CharArray(random.nextInt(0, 48)) { alphabet[random.nextInt(alphabet.length)] })
            assertEquals("plain text for '${text.replace("\n", "\\n")}'", oldPlainText(text), newPlainText(text))
        }
    }

    @Test(timeout = 5_000)
    fun longLineWithUnmatchedMarkersFinishesQuickly() {
        // 20,001 characters: 7,000 unclosable stars, 3,000 underscores that never open (the
        // preceding character is a word) and one unmatched backtick. The old lazy regex rescanned
        // to the end of the line for every star; the scanner stops after the first failed search.
        val line = "*a".repeat(7000) + "_b".repeat(3000) + "`"
        assertEquals(20_001, line.length)
        assertEquals(emptyList<MarkdownInline.Token>(), MarkdownInline.tokens(line))
    }

    @Test(timeout = 5_000)
    fun longLineOfManyMatchedTokensFinishesQuickly() {
        // 15,000 characters of 2,500 small bold tokens: every search has its closing marker on
        // the same line, and the line end must not be rescanned for each of them.
        val line = "**a** ".repeat(2500)
        assertEquals(15_000, line.length)
        assertEquals(2500, MarkdownInline.tokens(line).size)
    }
}
