package org.quesel.core.ui

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine
import org.quesel.core.ocr.TextRows

/** The texts of a picture that are translated and drawn as one. */
object InkBlocks {
    /**
     * [lines] grouped into paragraphs by spacing, then cut where the ink changes (a heading, a
     * link), so each block is translated as its own text and drawn in its own colour. A sentence
     * with links in it stays whole. The per-line inks travel with the block ([InkedLines]).
     */
    fun of(img: ArgbImage, lines: List<TextLine>): List<TextBlock> = TextLayout.groupBlocks(lines).flatMap { b ->
        val inks = b.lines.map { TextColors.of(img, TextBlock(listOf(it)).box()).ink }
        val words = arrayOfNulls<List<Int>>(b.lines.size)
        fun of(i: Int) = words[i] ?: TextRows.words(b.lines[i]).map { TextColors.of(img, TextBlock(listOf(it)).box()).ink }.also { words[i] = it }
        TextLayout.splitByInk(TextBlock(InkedLines(img, b.lines, inks)), inks, TextColors::sameInk,
            shared = { i, j -> of(i).any { x -> of(j).any { TextColors.sameInk(x, it) } } },
            marked = { a, b -> colourful(b) - colourful(a) > LINK })
    }

    private fun colourful(c: Int): Int { val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255; return maxOf(r, g, b) - minOf(r, g, b) }

    /** A link's colour is at least so much stronger than the text's. */
    private const val LINK = 60
}
