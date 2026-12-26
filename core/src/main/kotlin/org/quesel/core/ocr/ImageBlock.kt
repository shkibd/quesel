package org.quesel.core.ocr

/** One live-translation block in the pixels of the picture it was read in, placed onto the overlay by [place]. */
data class ImageBlock(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val lineH: Float,
    val pitch: Float,
) {
    /** Overlay coordinates: scale, then move the captured window into place. */
    fun place(dx: Float, dy: Float, sx: Float, sy: Float) = ImageBlock(
        left * sx + dx,
        top * sy + dy,
        right * sx + dx,
        bottom * sy + dy,
        lineH * sy,
        pitch * sy,
    )
}
