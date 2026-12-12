package org.quesel.ui

import android.graphics.RectF
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine
import org.quesel.core.ui.InkedLines
import org.quesel.core.ui.TextColors
import org.quesel.core.ui.TextMetrics

/** Placement of translated blocks shared by the overlay's Translate mode and live screen translation. */
object OverlayStyle {
    /** WCAG contrast an ink needs on the block's background, as [TextColors] asks of its own. */
    private const val MIN_CONTRAST = 3.0

    /**
     * [lines] grouped into the blocks to translate: paragraphs by spacing, then cut where the ink
     * changes (a heading, a link), so each block is translated as its own text and drawn in its
     * own colour. The per-line inks travel with the block for [overlayFor].
     */
    fun blocks(img: ArgbImage, lines: List<TextLine>): List<TextBlock> = TextLayout.groupBlocks(lines).flatMap { b ->
        val inks = b.lines.map { TextColors.of(img, TextBlock(listOf(it)).box()).ink }
        TextLayout.splitByInk(TextBlock(InkedLines(img, b.lines, inks)), inks, TextColors::sameInk)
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
        // The ink comes from the longest line, whose box holds the least besides letters: a flag
        // or an icon beside a short line would otherwise decide the block's text colour. The inks
        // computed while cutting blocks are reused; a block from elsewhere is scanned here.
        val longest = block.lines.indices.maxBy { TextBlock(listOf(block.lines[it])).box().width }
        val lineInk = (block.lines as? InkedLines)?.inkAt(img, longest)
            ?: TextColors.of(img, TextBlock(listOf(block.lines[longest])).box()).ink
        val ink = lineInk.takeIf { TextColors.contrast(it, background) >= MIN_CONTRAST }
            ?: TextColors.readableOn(background)
        val rect = RectF(box.cx - box.width / 2, box.cy - box.height / 2, box.cx + box.width / 2, box.cy + box.height / 2)
        return LensView.Overlay(rect, text, background, ink, lineH, Math.toDegrees(box.angle.toDouble()).toFloat(), TextMetrics.pitch(block))
    }
}
