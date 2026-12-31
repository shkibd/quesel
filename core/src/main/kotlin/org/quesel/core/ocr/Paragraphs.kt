package org.quesel.core.ocr

import kotlin.math.max

/**
 * Joins wrapped OCR lines into the sentence stream a translator sees. A wrapped line continues
 * its sentence after a space; a line that ended by choice keeps its line break, so a list, a menu
 * or a table column is translated item by item instead of as one run-on sentence ("Silesian
 * Małopolska" for two voivodeships). Scripts written without spaces are joined without one, and
 * their lines are not counted in words: a whole row would be a single one.
 */
object Paragraphs {
    fun paragraph(lines: List<TextLine>): String {
        val kept = lines.filter { it.text.isNotBlank() }
        if (kept.isEmpty()) return ""
        val bounds = kept.map { it.quad.bounds() }
        val left = bounds.minOf { it[0] }
        val right = bounds.maxOf { it[2] }
        val list = isList(kept, bounds, left, right)
        val sb = StringBuilder(kept[0].text.trim())
        for (i in 1 until kept.size) {
            val t = kept[i].text.trim()
            if (sb.endsWith("-") && t.firstOrNull()?.isLowerCase() == true) sb.setLength(sb.length - 1)
            else if (list || endedByChoice(kept[i - 1], bounds[i - 1], kept[i], bounds[i], right - left)) sb.append('\n')
            else if (!Unspaced.between(sb, t)) sb.append(' ')
            sb.append(t)
        }
        return sb.toString()
    }

    /**
     * Short lines of one or two words each, sharing their left edge, most ending well before the
     * block's right edge: items, not a wrapped paragraph, whose lines run to the edge. A centred
     * caption (a meme's, a poster's) has short lines too, but they do not share a left edge, and
     * a sentence wrapped in a narrow box has a line of three words or more ("miejsce 1 w").
     */
    private fun isList(lines: List<TextLine>, bounds: List<FloatArray>, left: Float, right: Float): Boolean {
        if (lines.size < 2) return false
        val words = lines.map { l -> l.text.trim().split(SPACE).count { it.isNotEmpty() } }.sorted()
        val height = bounds.map { it[3] - it[1] }.sorted()[bounds.size / 2]
        if (bounds.any { it[0] - left > max(8f, 0.5f * height) }) return false
        // Chinese and Japanese wrap at any character, so every row of a sentence but its last is full.
        val rows = if (lines.any { l -> l.text.count(Unspaced::cjk) > SHORT_ITEM }) bounds.dropLast(1) else bounds
        val short = rows.count { it[2] < left + SHORT_LINE * (right - left) }
        return words.last() <= 2 && short * 2 >= rows.size
    }

    /**
     * Whether [prev] ended short by choice: the next line's first word would have fit after it
     * within the block's [width], and the next line starts a sentence or [prev] ended one. A
     * typesetter only wraps a word that does not fit; comparing widths, not right edges, holds
     * for centred and right-aligned text too. The sentence check keeps a box measured short from
     * cutting a sentence.
     */
    private fun endedByChoice(prev: TextLine, pb: FloatArray, next: TextLine, nb: FloatArray, width: Float): Boolean {
        val p = prev.text.trim(); val n = next.text.trim()
        // In capitals (a meme, a heading) a capital letter does not mark a new sentence.
        val starts = n.firstOrNull()?.let { it.isUpperCase() || it.isDigit() } == true && n.any { it.isLowerCase() }
        if (!starts && p.lastOrNull()?.let { it in SENTENCE_END } != true) return false
        return hadRoom(prev, pb, next, nb, width)
    }

    /** Whether the first word of [next] would have fit after [prev] within [width]: the line did not have to end there. */
    internal fun hadRoom(prev: TextLine, pb: FloatArray, next: TextLine, nb: FloatArray, width: Float): Boolean {
        val n = next.text.trim()
        val firstWord = if (n.firstOrNull()?.let(Unspaced::cjk) == true) n.take(2) else n.substringBefore(' ')
        val wordWidth = (nb[2] - nb[0]) * (firstWord.length + 1) / n.length.coerceAtLeast(1)
        return pb[2] - pb[0] + wordWidth + 0.5f * (pb[3] - pb[1]) < width
    }

    private val SPACE = Regex("\\s+")
    private const val SENTENCE_END = ".!?:;…。！？"
    /** A list item's line ends before this share of the block's width. */
    private const val SHORT_LINE = 0.75f
    /** Up to so many Chinese or Japanese characters a line may be a menu entry however full it is. */
    private const val SHORT_ITEM = 6
}
