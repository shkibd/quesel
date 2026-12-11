package org.quesel.ui

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BulletSpan
import android.text.style.StyleSpan
import android.text.style.TextAppearanceSpan
import android.text.style.TypefaceSpan
import org.quesel.core.text.MarkdownBlock
import org.quesel.core.text.MarkdownParser
import org.quesel.core.text.MarkdownTable

/**
 * Renders the parsed Markdown blocks into styled text: headings and table text from the M3 type
 * scale, bold/italic/code inline. Inline code and table cells need one monospace font to align;
 * that is the documented typeface exception. Anything the parser does not know stays as written.
 * No links are made clickable and no HTML is interpreted.
 */
object Markdown {
    fun render(context: Context, md: String): CharSequence {
        val out = SpannableStringBuilder()
        for (block in MarkdownParser.parse(md)) {
            when (block) {
                is MarkdownBlock.Heading -> {
                    val start = out.length
                    inline(out, block.text)
                    out.setSpan(bold(), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(TextAppearanceSpan(context, if (block.level <= 2)
                        com.google.android.material.R.style.TextAppearance_Material3_TitleLarge
                    else com.google.android.material.R.style.TextAppearance_Material3_TitleMedium),
                        start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownBlock.Bullet -> {
                    val start = out.length
                    inline(out, block.text)
                    out.setSpan(BulletSpan(context.dp(8)), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is MarkdownBlock.Table -> { table(context, out, block.rows); continue } // rows end with their newline
                is MarkdownBlock.Paragraph -> inline(out, block.text)
                is MarkdownBlock.Numbered -> inline(out, block.text)
            }
            out.append('\n')
        }
        while (out.isNotEmpty() && out.last() == '\n') out.delete(out.length - 1, out.length)
        return out
    }

    /**
     * Cells padded to their column's width, in monospace, so the table reads as a grid. A cell
     * wider than [MarkdownTable.CELL] wraps onto further lines of its row: nothing is cut (Copy
     * takes this text).
     */
    private fun table(context: Context, out: SpannableStringBuilder, rows: List<List<String>>) {
        if (rows.isEmpty()) return
        val cols = rows.maxOf { it.size }
        val wrapped = rows.map { row -> (0 until cols).map { c -> MarkdownTable.wrap(row.getOrNull(c).orEmpty()) } }
        val width = IntArray(cols) { c -> wrapped.maxOf { r -> r[c].maxOf { it.length } } }
        val start = out.length
        wrapped.forEachIndexed { r, row ->
            val lineStart = out.length
            for (k in 0 until row.maxOf { it.size }) {
                out.append((0 until cols).joinToString("  ") { c -> row[c].getOrElse(k) { "" }.padEnd(width[c]) }.trimEnd())
                out.append('\n')
            }
            if (r == 0) out.setSpan(bold(), lineStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        out.setSpan(TypefaceSpan("monospace"), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        out.setSpan(TextAppearanceSpan(context, com.google.android.material.R.style.TextAppearance_Material3_BodySmall),
            start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** Appends [s] with **bold**, *italic* / _italic_ and `code` turned into spans. */
    private fun inline(out: SpannableStringBuilder, s: String) {
        var last = 0
        for (m in TOKEN.findAll(s)) {
            out.append(s, last, m.range.first)
            val start = out.length
            val (text, span) = when {
                m.groups[1] != null -> m.groupValues[1] to bold()
                m.groups[2] != null -> m.groupValues[2] to bold()
                m.groups[3] != null -> m.groupValues[3] to TypefaceSpan("monospace") // code needs one font
                m.groups[4] != null -> m.groupValues[4] to italic()
                else -> m.groupValues[5] to italic()
            }
            out.append(text)
            out.setSpan(span, start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            last = m.range.last + 1
        }
        out.append(s, last, s.length)
    }

    // One StyleSpan factory per weight: spans are not reusable objects.
    private fun bold() = StyleSpan(Typeface.BOLD)
    private fun italic() = StyleSpan(Typeface.ITALIC)

    private val TOKEN = Regex("""\*\*(.+?)\*\*|__(.+?)__|`([^`]+)`|(?<![\w*])\*(?!\s)(.+?)(?<!\s)\*(?![\w*])|(?<!\w)_(?!\s)(.+?)(?<!\s)_(?!\w)""")
}
