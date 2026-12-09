package org.quesel.core.text

/** The Markdown subset AI answers use, as parsed blocks; inline emphasis stays in the text. */
sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class Bullet(val text: String) : MarkdownBlock
    /** Numbered lines are kept as written (no list indentation or renumbering). */
    data class Numbered(val text: String) : MarkdownBlock
    data class Table(val rows: List<List<String>>) : MarkdownBlock
}

/**
 * Parses the small Markdown subset into blocks: headings, bullet lists, numbered lines (kept as
 * written) and tables whose formatting markers are removed. Every other line is a paragraph, so
 * blank lines are preserved. Inline `**bold**`, `*italic*` and `` `code` `` are left for the
 * renderer.
 */
object MarkdownParser {
    private val HEADING = Regex("#{1,6} .*")
    private val BULLET = Regex("[-*+] .*")
    private val NUMBERED = Regex("\\d+[.)] .*")

    fun parse(md: String): List<MarkdownBlock> {
        val blocks = ArrayList<MarkdownBlock>()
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
                        // |---| is the alignment separator, not a row.
                        if (cells.none { c -> c.isNotEmpty() && !c.all { it == '-' || it == ':' } }) { i++; continue }
                        rows += cells.map { strip(it) }
                        i++
                    }
                    blocks += MarkdownBlock.Table(rows)
                    continue
                }
                trimmed.matches(HEADING) -> {
                    val level = trimmed.takeWhile { it == '#' }.length
                    blocks += MarkdownBlock.Heading(level, trimmed.drop(level).trim())
                }
                trimmed.matches(BULLET) -> blocks += MarkdownBlock.Bullet(trimmed.drop(2))
                trimmed.matches(NUMBERED) -> blocks += MarkdownBlock.Numbered(trimmed)
                else -> blocks += MarkdownBlock.Paragraph(line)
            }
            i++
        }
        return blocks
    }

    /** The plain text of a cell: emphasis markers removed. */
    private fun strip(s: String) = s.replace("**", "").replace("__", "").replace("`", "")
}

/** Table cell wrapping: a cell wider than [CELL] breaks at spaces where possible, never cuts text. */
object MarkdownTable {
    const val CELL = 28

    fun wrap(cell: String): List<String> {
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
}
