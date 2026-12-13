package org.quesel.core.vision

/**
 * Geometry of the JPEG sent to Cloud Vision. The request is the exact rectangle that was
 * selected or captured, shrunk so its longest side is at most [MAX_SIDE]; the word boxes in the
 * answer are in that shrunk image, so [backScale] must be applied before they are mapped back
 * onto the rectangle they came from.
 */
object CloudCrop {
    /** Longest side of the uploaded JPEG, as FEATURES.md documents. */
    const val MAX_SIDE = 1600

    /** Multiplier from a word box in the encoded image back to the [width]x[height] crop. */
    fun backScale(width: Int, height: Int, maxSide: Int = MAX_SIDE): Float {
        if (width <= 0 || height <= 0 || maxSide <= 0) return 1f
        val longest = maxOf(width, height)
        return if (longest <= maxSide) 1f else longest.toFloat() / maxSide
    }
}
