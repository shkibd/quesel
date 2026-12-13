package org.quesel.core.ocr

/**
 * One live-translation block, placed onto the overlay by [place]. Live translation caches blocks
 * as fractions of the OCR image (image pixel over image size), so a later frame with a moved
 * window passes its own offset and screen size instead of the mapping the text was read with.
 */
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
