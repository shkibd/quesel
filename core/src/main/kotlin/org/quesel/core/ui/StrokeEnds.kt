package org.quesel.core.ui

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage

/**
 * How far the letters of a text go on above and below the box the text reader gave it. The box of
 * a large headline often ends above the tails of g and p, which would stay visible under the
 * cover of its translation.
 */
object StrokeEnds {
    /** A tail or an accent is no longer than this part of the line's height. */
    private const val LONGEST = 0.4f
    /** An edge row with more than this share of strokes is the edge of a picture or a button. */
    private const val MOST = 0.35f
    /** The sum of the channel differences that makes a pixel part of a letter. */
    private const val DIFFERENT = 120

    /** [box] with the strokes that cross its upper and lower edge; [lineH] is the height of a line in it. */
    fun of(img: ArgbImage, box: Box, lineH: Float, background: Int): Box {
        val left = floor(box.left).toInt().coerceIn(0, img.width); val right = ceil(box.right).toInt().coerceIn(left, img.width)
        val top = floor(box.top).toInt(); val bottom = ceil(box.bottom).toInt()
        if (right == left || top < 0 || bottom > img.height || top >= bottom) return box
        val most = (lineH * LONGEST).toInt()
        fun stroke(x: Int, y: Int): Boolean {
            val c = img.pixels[y * img.width + x]
            return abs((c shr 16 and 255) - (background shr 16 and 255)) + abs((c shr 8 and 255) - (background shr 8 and 255)) + abs((c and 255) - (background and 255)) > DIFFERENT
        }
        /** The rows after [edge] in the direction of [step] with strokes that come out of it. */
        fun beyond(edge: Int, step: Int): Int {
            var from = BooleanArray(right - left) { stroke(left + it, edge) }
            if (from.count { it } > from.size * MOST) return 0
            for (n in 1..most + 1) {
                val y = edge + n * step
                if (y !in 0 until img.height) return n - 1
                val row = BooleanArray(from.size) { i -> (from[i] || i > 0 && from[i - 1] || i < from.lastIndex && from[i + 1]) && stroke(left + i, y) }
                if (row.none { it }) return n - 1
                from = row
            }
            // Something longer than a letter's tail: a line or a picture that starts in the text.
            return 0
        }
        return Box(box.left, box.top - beyond(top, -1), box.right, box.bottom + beyond(bottom - 1, 1))
    }
}
