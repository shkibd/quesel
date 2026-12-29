package org.quesel.ui

import android.graphics.RectF
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine
import org.quesel.core.ocr.TextRows
import org.quesel.core.ui.InkedLines
import org.quesel.core.ui.StrokeEnds
import org.quesel.core.ui.TextColors
import org.quesel.core.ui.TextMetrics
import kotlin.math.abs

/** Placement of translated blocks shared by the overlay's Translate mode and live screen translation. */
object OverlayStyle {
    /** WCAG contrast an ink needs on the block's background, as [TextColors] asks of its own. */
    private const val MIN_CONTRAST = 3.0
    /** Radians: a text turned by less has its rows along the picture's. */
    private const val LEVEL = 0.01f

    /**
     * [lines] grouped into the blocks to translate: paragraphs by spacing, then cut where the ink
     * changes (a heading, a link), so each block is translated as its own text and drawn in its
     * own colour. A sentence with links in it stays whole. The per-line inks travel with the
     * block for [overlayFor].
     */
    fun blocks(img: ArgbImage, lines: List<TextLine>): List<TextBlock> = TextLayout.groupBlocks(lines).flatMap { b ->
        val inks = b.lines.map { TextColors.of(img, TextBlock(listOf(it)).box()).ink }
        val words = arrayOfNulls<List<Int>>(b.lines.size)
        fun of(i: Int) = words[i] ?: TextRows.words(b.lines[i]).map { TextColors.of(img, TextBlock(listOf(it)).box()).ink }.also { words[i] = it }
        TextLayout.splitByInk(TextBlock(InkedLines(img, b.lines, inks)), inks, TextColors::sameInk,
            shared = { i, j -> of(i).any { x -> of(j).any { TextColors.sameInk(x, it) } } })
    }

    /**
     * Covers a text block with its translation in the block's own background and ink colours
     * ([TextColors]). A slanted block gets a rectangle turned to its angle, so it covers its own
     * text and not its neighbours'. [block] must have at least one line (as every [TextBlock]
     * from block grouping does): an empty block has no line height to place text on.
     */
    fun overlayFor(img: ArgbImage, block: TextBlock, text: String): LensView.Overlay {
        require(block.lines.isNotEmpty()) { "a translated block needs at least one line" }
        val box = block.box()
        val lineH = block.lines.map { it.quad.height() }.sorted()[block.lines.size / 2]
        val background = TextColors.of(img, box).background
        // The colour of most of the text: a flag or an icon beside a short line, or a line that is
        // mostly link, must not decide it. The inks computed while cutting blocks are reused; a
        // block from elsewhere is scanned here.
        val inks = block.lines.indices.map { (block.lines as? InkedLines)?.inkAt(img, it) ?: TextColors.of(img, TextBlock(listOf(block.lines[it])).box()).ink }
        val widths = block.lines.map { TextBlock(listOf(it)).box().width }
        val lineInk = inks.maxBy { ink -> inks.indices.filter { TextColors.sameInk(ink, inks[it]) }.map { widths[it] }.sum() }
        val ink = lineInk.takeIf { TextColors.contrast(it, background) >= MIN_CONTRAST }
            ?: TextColors.readableOn(background)
        val upright = Box(box.cx - box.width / 2, box.cy - box.height / 2, box.cx + box.width / 2, box.cy + box.height / 2)
        val whole = if (abs(box.angle) < LEVEL) StrokeEnds.of(img, upright, lineH, background) else upright
        val rect = RectF(whole.left, whole.top, whole.right, whole.bottom)
        return LensView.Overlay(rect, text, background, ink, lineH, Math.toDegrees(box.angle.toDouble()).toFloat(), TextMetrics.pitch(block))
    }
}
