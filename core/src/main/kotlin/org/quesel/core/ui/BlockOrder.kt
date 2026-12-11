package org.quesel.core.ui

/**
 * Reading order for boxes of text that come from different sources (translated blocks and the
 * screen's untranslated lines): rows top to bottom, where boxes overlapping vertically by half
 * the smaller height share a row, then left to right within a row. The same rule as the
 * overlay's line order, applied to whole blocks.
 */
object BlockOrder {
    /** The indices of [boxes] (each left, top, right, bottom) in reading order. */
    fun order(boxes: List<FloatArray>): List<Int> {
        val sorted = boxes.indices.sortedBy { boxes[it][1] }
        val rows = ArrayList<MutableList<Int>>()
        var rowTop = 0f; var rowBottom = 0f
        for (i in sorted) {
            val b = boxes[i]
            val overlap = minOf(b[3], rowBottom) - maxOf(b[1], rowTop)
            if (rows.isNotEmpty() && overlap >= 0.5f * minOf(b[3] - b[1], rowBottom - rowTop)) {
                rows.last() += i; rowBottom = maxOf(rowBottom, b[3])
            } else { rows += mutableListOf(i); rowTop = b[1]; rowBottom = b[3] }
        }
        return rows.flatMap { r -> r.sortedBy { boxes[it][0] } }
    }
}
