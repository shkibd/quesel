package org.quesel.core.history

/**
 * Whether a history entry keeps a picture of [left, top, right, bottom] cut from a
 * [frameWidth] x [frameHeight] screenshot. A whole-screen action (translate the screen, search
 * the screen, a selection drawn around everything) keeps none: a picture of the whole screen
 * would store whatever else was on it, not what the user picked.
 */
object HistoryPicture {
    /** A side within this fraction of the frame counts as the whole side (edge slack of a drag). */
    private const val WHOLE = 0.97

    fun keeps(left: Int, top: Int, right: Int, bottom: Int, frameWidth: Int, frameHeight: Int): Boolean {
        if (frameWidth <= 0 || frameHeight <= 0 || right <= left || bottom <= top) return false
        val w = (minOf(right, frameWidth) - maxOf(left, 0)).toDouble()
        val h = (minOf(bottom, frameHeight) - maxOf(top, 0)).toDouble()
        return !(w >= WHOLE * frameWidth && h >= WHOLE * frameHeight)
    }
}
