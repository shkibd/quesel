package org.quesel.core.ocr

/**
 * The geometry of one live-translation frame: [sx] and [sy] scale fractions of its OCR image to
 * the captured window's size on screen, [dx] and [dy] move that window onto the overlay.
 */
data class ScreenMapping(val dx: Float, val dy: Float, val sx: Float, val sy: Float)

/**
 * Keeps the translated boxes of the last live frame on their text when the frame's signature did
 * not change: a window that moved or was resized moves or scales them with it, and a scroll that
 * cleared the overlay puts them back without reading or translating the frame again.
 */
object LiveRemap {
    /**
     * The mapping [cached] must be re-placed with, or null when they already sit where they
     * belong. [last] is the mapping they were placed with (null before the first frame); [blank]
     * says a scroll cleared the overlay, which must be filled even at the same geometry.
     */
    fun of(last: ScreenMapping?, blank: Boolean, now: ScreenMapping): ScreenMapping? =
        if (blank || last != now) now else null
}
