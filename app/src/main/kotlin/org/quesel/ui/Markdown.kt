package org.quesel.ui

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BulletSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/**
 * Renders the small Markdown subset AI answers use into styled text: headings, bold, italic,
 * inline code, bullet and numbered lists, and tables (as aligned monospace rows). Anything else
 * stays as written. No links are made clickable and no HTML is interpreted.
 */
object Markdown {
    // Compiled once: render() runs for every line of an answer.
    private const val CELL = 28
    private val HEADING = Regex("#{1,6} .*")
    private val BULLET = Regex("[-*+] .*")
    private val NUMBERED = Regex("\\d+[.)] .*")
    private val TOKEN = Regex("""\*\*(.+?)\*\*|__(.+?)__|`([^`]+)`|(?<![\w*])\*(?!\s)(.+?)(?<!\s)\*(?![\w*])|(?<!\w)_(?!\s)(.+?)(?<!\s)_(?!\w)""")

    fun render(md: String): CharSequence {
        val out = SpannableStringBuilder()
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
                        if (cells.none { c -> c.isNotEmpty() && !c.all { it == '-' || it == ':' } }) { i++; continue } // |---|
                        rows += cells.map { strip(it) }
                        i++
                    }
                    table(out, rows)
                    continue
                }
                trimmed.matches(HEADING) -> {
                    val level = trimmed.takeWhile { it == '#' }.length
                    val start = out.length
                    inline(out, trimmed.drop(level).trim())
                    out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(RelativeSizeSpan(if (level <= 2) 1.15f else 1.05f), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                trimmed.matches(BULLET) -> {
                    val start = out.length
                    inline(out, trimmed.drop(2))
                    out.setSpan(BulletSpan(16), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                trimmed.matches(NUMBERED) -> inline(out, trimmed)
                else -> inline(out, line)
            }
            out.append('\n')
            i++
        }
        while (out.isNotEmpty() && out.last() == '\n') out.delete(out.length - 1, out.length)
        return out
    }

    /**
     * Cells padded to their column's width, in monospace, so the table reads as a grid. A cell
     * wider than [CELL] wraps onto further lines of its row: nothing is cut (Copy takes this text).
     */
    private fun table(out: SpannableStringBuilder, rows: List<List<String>>) {
        if (rows.isEmpty()) return
        val cols = rows.maxOf { it.size }
        val wrapped = rows.map { row -> (0 until cols).map { c -> wrap(row.getOrNull(c).orEmpty()) } }
        val width = IntArray(cols) { c -> wrapped.maxOf { r -> r[c].maxOf { it.length } } }
        val start = out.length
        wrapped.forEachIndexed { r, row ->
            val lineStart = out.length
            for (k in 0 until row.maxOf { it.size }) {
                out.append((0 until cols).joinToString("  ") { c -> row[c].getOrElse(k) { "" }.padEnd(width[c]) }.trimEnd())
                out.append('\n')
            }
            if (r == 0) out.setSpan(StyleSpan(Typeface.BOLD), lineStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        out.setSpan(TypefaceSpan("monospace"), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(RelativeSizeSpan(0.85f), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** [cell] in lines of at most [CELL] characters, broken at spaces where possible. */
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

    /** The plain text of a cell: emphasis markers removed. */
    private fun strip(s: String) = s.replace("**", "").replace("__", "").replace("`", "")

    /** Appends [s] with **bold**, *italic* / _italic_ and `code` turned into spans. */
    private fun inline(out: SpannableStringBuilder, s: String) {
        val token = TOKEN
        var last = 0
        for (m in token.findAll(s)) {
            out.append(s, last, m.range.first)
            val start = out.length
            val (text, span) = when {
                m.groups[1] != null -> m.groupValues[1] to StyleSpan(Typeface.BOLD)
                m.groups[2] != null -> m.groupValues[2] to StyleSpan(Typeface.BOLD)
                m.groups[3] != null -> m.groupValues[3] to TypefaceSpan("monospace")
                m.groups[4] != null -> m.groupValues[4] to StyleSpan(Typeface.ITALIC)
                else -> m.groupValues[5] to StyleSpan(Typeface.ITALIC)
            }
            out.append(text)
            out.setSpan(span, start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            last = m.range.last + 1
        }
        out.append(s, last, s.length)
    }
}
