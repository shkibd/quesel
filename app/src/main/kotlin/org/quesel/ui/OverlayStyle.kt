package org.quesel.ui

import android.graphics.RectF
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine
import org.quesel.core.ui.TextColors

/** Placement of translated blocks shared by the overlay's Translate mode and live screen translation. */
object OverlayStyle {
    /**
     * [lines] grouped into the blocks to translate: paragraphs by spacing, then cut where the ink
     * changes (a heading, a link), so each block is translated as its own text and drawn in its
     * own colour.
     */
    fun blocks(img: ArgbImage, lines: List<TextLine>): List<TextBlock> = TextLayout.groupBlocks(lines).flatMap { b ->
        TextLayout.splitByInk(b, b.lines.map { TextColors.of(img, TextBlock(listOf(it)).box()).ink }, TextColors::sameInk)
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
        val colors = TextColors.of(img, box)
        val rect = RectF(box.cx - box.width / 2, box.cy - box.height / 2, box.cx + box.width / 2, box.cy + box.height / 2)
        return LensView.Overlay(rect, text, colors.background, colors.ink, lineH, Math.toDegrees(box.angle.toDouble()).toFloat())
    }
}
