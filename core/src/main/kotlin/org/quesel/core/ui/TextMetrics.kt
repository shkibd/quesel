package org.quesel.core.ui

import kotlin.math.abs
import kotlin.math.min
import org.quesel.core.ocr.TextBlock

/**
 * How big a translation is set over the text it replaces: the original's line pitch, so a
 * translated paragraph keeps the original's line spacing instead of packing its lines tighter
 * and leaving a gap under it.
 */
object TextMetrics {
    /**
     * Font size per pixel of OCR line height. The detector's line boxes are about 1.18 times the
     * font size: on the Dimensity, Noto Sans lines of 36, 44 and 56 px gave boxes of 41, 52 and
     * 66 px. The overlay used 0.72, which set translations about 15 % smaller than the original.
     */
    const val FONT_PER_LINE_HEIGHT = 0.85f

    /**
     * The distance between the centres of consecutive rows of [block], in its own frame (the
     * median, so one wide gap does not set it), or 0 for a block of one row.
     */
    fun pitch(block: TextBlock): Float {
        if (block.lines.size < 2) return 0f
        val theta = TextBlock.frameAngle(block.lines)
        val rows = ArrayList<Pair<Float, Float>>() // centre across the rows, height
        for (line in block.lines.map { it.quad.boundsIn(theta) }.sortedBy { (it[1] + it[3]) / 2 }) {
            val centre = (line[1] + line[3]) / 2; val height = line[3] - line[1]
            val last = rows.lastOrNull()
            if (last != null && abs(centre - last.first) < 0.5f * min(height, last.second)) continue
            rows += centre to height
        }
        if (rows.size < 2) return 0f
        val gaps = (1 until rows.size).map { rows[it].first - rows[it - 1].first }.sorted()
        return gaps[gaps.size / 2]
    }

    /**
     * The line-spacing multiplier that sets lines [pitch] apart at a font whose own spacing is
     * [fontSpacing]: never tighter than the font's, never more than double it.
     */
    fun spacing(pitch: Float, fontSpacing: Float): Float =
        if (pitch <= 0f || fontSpacing <= 0f) 1f else (pitch / fontSpacing).coerceIn(1f, 2f)
}
