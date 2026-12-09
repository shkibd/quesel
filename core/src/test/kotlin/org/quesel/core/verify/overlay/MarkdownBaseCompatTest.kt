package org.quesel.core.verify.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.quesel.core.text.MarkdownBlock
import org.quesel.core.text.MarkdownParser
import org.quesel.core.text.MarkdownTable

/**
 * Independent base-compatibility check for the Markdown move to `core`.
 *
 * The base renderer was an Android span builder; its text structure (which lines are headings,
 * bullets, numbered lines and table rows, and what plain text each produces) is copied here and
 * compared with the new parser plus the table helper. Colours and text appearances are
 * Android-only and were deliberately changed by the review, so only structure is compared.
 *
 * The base renderer skipped the per-line newline after a table (`continue`); the new renderer
 * appends one newline per block, so a table is followed by a blank line. That difference is
 * pinned by [tableIsFollowedByABlankLineInTheNewRenderer].
 */
class MarkdownBaseCompatTest {

    private companion object {
        const val CELL = 28
        val TOKEN = Regex("""\*\*(.+?)\*\*|__(.+?)__|`([^`]+)`|(?<![\w*])\*(?!\s)(.+?)(?<!\s)\*(?![\w*])|(?<!\w)_(?!\s)(.+?)(?<!\s)_(?!\w)""")
        val HEADING_RE = Regex("#{1,6} .*")
        val BULLET_RE = Regex("[-*+] .*")
        val NUMBERED_RE = Regex("\\d+[.)] .*")
    }

    // ------------------------------------------------------------------ the base renderer

    /** The plain text the base renderer appended for [md] (spans removed). */
    private fun basePlainText(md: String): String {
        val out = StringBuilder()
        val lines = md.replace("\r\n", "\n").lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            when {
                trimmed.startsWith("|") -> {
                    val rows = ArrayList<List<String>>()
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        val cells = lines[i].trim().trim('|').split('|').map { it.trim() }
                        if (cells.none { c -> c.isNotEmpty() && !c.all { ch -> ch == '-' || ch == ':' } }) { i++; continue }
                        rows += cells.map { strip(it) }
                        i++
                    }
                    table(out, rows)
                    continue // the base skipped the per-line newline after a table
                }
                trimmed.matches(HEADING_RE) -> {
                    val level = trimmed.takeWhile { it == '#' }.length
                    inline(out, trimmed.drop(level).trim())
                }
                trimmed.matches(BULLET_RE) -> inline(out, trimmed.drop(2))
                trimmed.matches(NUMBERED_RE) -> inline(out, trimmed)
                else -> inline(out, line)
            }
            out.append('\n')
            i++
        }
        while (out.isNotEmpty() && out.last() == '\n') out.delete(out.length - 1, out.length)
        return out.toString()
    }

    /** The base table renderer: cells wrapped and padded to a grid, one row per line. */
    private fun table(out: StringBuilder, rows: List<List<String>>) {
        if (rows.isEmpty()) return
        val cols = rows.maxOf { it.size }
        val wrapped = rows.map { row -> (0 until cols).map { c -> wrap(row.getOrNull(c).orEmpty()) } }
        val width = IntArray(cols) { c -> wrapped.maxOf { r -> r[c].maxOf { it.length } } }
        wrapped.forEach { row ->
            for (k in 0 until row.maxOf { it.size }) {
                out.append((0 until cols).joinToString("  ") { c -> row[c].getOrElse(k) { "" }.padEnd(width[c]) }.trimEnd())
                out.append('\n')
            }
        }
    }

    private fun wrap(cell: String): List<String> {
        if (cell.length <= CELL) return listOf(cell)
        val lines = ArrayList<String>()
        var rest = cell
        while (rest.length > CELL) {
            val cut = rest.lastIndexOf(' ', CELL).takeIf { it > CELL / 2 } ?: CELL
            lines += rest.substring(0, cut).trimEnd()
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) lines += rest
        return lines
    }

    private fun strip(s: String) = s.replace("**", "").replace("__", "").replace("`", "")

    private fun inline(out: StringBuilder, s: String) {
        var last = 0
        for (m in TOKEN.findAll(s)) {
            out.append(s, last, m.range.first)
            out.append(
                when {
                    m.groups[1] != null -> m.groupValues[1]
                    m.groups[2] != null -> m.groupValues[2]
                    m.groups[3] != null -> m.groupValues[3]
                    m.groups[4] != null -> m.groupValues[4]
                    else -> m.groupValues[5]
                },
            )
            last = m.range.last + 1
        }
        out.append(s, last, s.length)
    }

    // ------------------------------------------------------------------ the live renderer's plain text

    /**
     * Mirror of `ui/Markdown.render`: every block is followed by one newline, and the table
     * helper itself already ends each row with a newline.
     */
    private fun livePlainText(md: String): String {
        val out = StringBuilder()
        for (block in MarkdownParser.parse(md)) {
            when (block) {
                is MarkdownBlock.Heading -> inline(out, block.text)
                is MarkdownBlock.Bullet -> inline(out, block.text)
                is MarkdownBlock.Numbered -> inline(out, block.text)
                is MarkdownBlock.Paragraph -> inline(out, block.text)
                is MarkdownBlock.Table -> parsedTable(out, block.rows)
            }
            out.append('\n')
        }
        while (out.isNotEmpty() && out.last() == '\n') out.delete(out.length - 1, out.length)
        return out.toString()
    }

    private fun parsedTable(out: StringBuilder, rows: List<List<String>>) {
        if (rows.isEmpty()) return
        val cols = rows.maxOf { it.size }
        val wrapped = rows.map { row -> (0 until cols).map { c -> MarkdownTable.wrap(row.getOrNull(c).orEmpty()) } }
        val width = IntArray(cols) { c -> wrapped.maxOf { r -> r[c].maxOf { it.length } } }
        wrapped.forEach { row ->
            for (k in 0 until row.maxOf { it.size }) {
                out.append((0 until cols).joinToString("  ") { c -> row[c].getOrElse(k) { "" }.padEnd(width[c]) }.trimEnd())
                out.append('\n')
            }
        }
    }

    // ------------------------------------------------------------------ cases

    private val noTableDocuments = listOf(
        "# Title\n\nA paragraph with **bold**, *italic*, _also italic_ and `code`.\n",
        "## Sub\n### Small\n#### Four\n##### Five\n###### Six\n",
        "- one\n- two with **bold**\n* three\n+ four\n",
        "1. first\n2) second\n10. tenth\n",
        "A long line that is not a table at all\n",
        "not a heading # x\nno space after hash#\n*no space after star\n1.no space\n",
        "text\r\nwith crlf\r\nand **bold**\r\n",
        "\n\nblank lines stay\n\n\nand here\n",
        "trailing newlines\n\n\n",
        "",
        "\n",
    )

    @Test
    fun plainTextStructureMatchesTheBaseRendererWithoutTables() {
        for (doc in noTableDocuments) {
            assertEquals("markdown structure changed for: ${doc.replace("\n", "\\n")}",
                basePlainText(doc), livePlainText(doc))
        }
    }

    @Test
    fun tableIsFollowedByABlankLineInTheNewRenderer() {
        val md = "| a | b |\n| c | d |\nnot a table row"
        assertEquals("a  b\nc  d\nnot a table row", basePlainText(md))
        assertEquals("a  b\nc  d\n\nnot a table row", livePlainText(md))

        // A block that is only the |---| separator has no rows: the base dropped it without a
        // newline, the new renderer emits a leading blank line.
        val separatorOnly = "|---|---|\nnext"
        assertEquals("next", basePlainText(separatorOnly))
        assertEquals("\nnext", livePlainText(separatorOnly))
    }

    @Test
    fun tableRowsMatchTheBaseRowExtraction() {
        val md = "| Name | Value |\n|---|---|\n| **a** | `1` |\n| longer cell | x |"
        val blocks = MarkdownParser.parse(md)
        assertEquals(1, blocks.size)
        val table = blocks[0] as MarkdownBlock.Table
        assertEquals(listOf(listOf("Name", "Value"), listOf("a", "1"), listOf("longer cell", "x")), table.rows)
    }

    @Test
    fun blockKindsMatchTheBaseLineRules() {
        val md = "# H\n- b\n1. n\n| a | b |\n|---|---|\n| c | d |\nplain"
        val blocks = MarkdownParser.parse(md)
        assertEquals(
            listOf("Heading", "Bullet", "Numbered", "Table", "Paragraph"),
            blocks.map { it::class.simpleName },
        )
        assertEquals("# H", (blocks[0] as MarkdownBlock.Heading).let { "#".repeat(it.level) + " " + it.text })
        assertEquals("b", (blocks[1] as MarkdownBlock.Bullet).text)
        assertEquals("1. n", (blocks[2] as MarkdownBlock.Numbered).text)
        assertEquals("plain", (blocks[4] as MarkdownBlock.Paragraph).text)
    }

    @Test
    fun tableWrapMatchesTheBaseWrapper() {
        val cells = listOf(
            "",
            "short",
            "1234567890123456789012345678",
            "12345678901234567890123456789",
            "a long cell that wraps at a space somewhere near the limit",
            "averylongsinglewordwithnospacesatallthatmustbecut",
        )
        for (cell in cells) assertEquals("wrap changed for '$cell'", wrap(cell), MarkdownTable.wrap(cell))
    }

    @Test
    fun tableAtTheEndHasNoTrailingBlankLineInEitherRenderer() {
        val md = "| a | b |\n|---|---|\n| c | d |"
        assertEquals(basePlainText(md), livePlainText(md))
        assertNotEquals("", livePlainText(md))
    }
}
