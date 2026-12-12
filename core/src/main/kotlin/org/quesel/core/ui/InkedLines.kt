package org.quesel.core.ui

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.TextLine

/**
 * A [TextLine] list that also carries the ink colour of every line, read from [image].
 *
 * The overlay computes a line's ink once while it cuts blocks by ink. Keeping the inks with the
 * lines lets the block overlay reuse the longest line's ink instead of scanning that line again;
 * the block type itself has no room for them. Sub-lists carry the matching slice of inks, so a
 * block split out of a paragraph keeps its colours.
 *
 * [inkAt] takes the image the overlay is about to draw on and answers only for the image the inks
 * were read from, so a block reused with another screenshot falls back to a fresh scan.
 */
class InkedLines(
    private val image: ArgbImage,
    private val lines: List<TextLine>,
    private val inks: List<Int>,
) : List<TextLine> by lines {
    init {
        require(lines.size == inks.size) { "one ink per line" }
    }

    /** The ink colour of the line at [index], or null when [source] is not the image read here. */
    fun inkAt(source: ArgbImage, index: Int): Int? = if (image === source) inks[index] else null

    override fun subList(fromIndex: Int, toIndex: Int): List<TextLine> =
        InkedLines(image, lines.subList(fromIndex, toIndex), inks.subList(fromIndex, toIndex))

    // A list that carried no list semantics would be a trap for callers comparing blocks.
    override fun equals(other: Any?): Boolean = lines == other

    override fun hashCode(): Int = lines.hashCode()
}
