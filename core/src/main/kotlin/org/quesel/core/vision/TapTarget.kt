package org.quesel.core.vision

/**
 * What a tap may take as the object under the finger. Accessibility trees often report the whole
 * window, a scroll container or a full-screen background as an image; selecting it would select
 * the whole screen. A picture that covers most of the frame is a container, not an object.
 */
object TapTarget {
    /** Pictures larger than this share of the frame are windows or containers, not objects. */
    const val MAX_PICTURE_FRACTION = 0.6f

    /** Whether a [width] x [height] picture in a [frameWidth] x [frameHeight] frame is an object. */
    fun isPicture(width: Float, height: Float, frameWidth: Int, frameHeight: Int): Boolean {
        if (width <= 0f || height <= 0f || frameWidth <= 0 || frameHeight <= 0) return false
        return width * height <= frameWidth.toFloat() * frameHeight * MAX_PICTURE_FRACTION
    }
}
