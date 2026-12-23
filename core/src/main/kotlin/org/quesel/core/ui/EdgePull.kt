package org.quesel.core.ui

import kotlin.math.abs

/** Tells the system's pull from a screen edge (status bar, notifications) from a circle drawn there. */
object EdgePull {
    /**
     * Whether a finger that came from the edge, now ([dx], [dy]) from where it was first seen, is
     * pulling: it has moved straight away from it in one narrow stroke. [width] and [height] are the
     * extent of its whole path, so a loop that comes back is a circle.
     */
    fun isPull(dx: Float, dy: Float, width: Float, height: Float): Boolean =
        abs(dy) > 0f && abs(dy) >= STRAIGHT * height && width <= NARROW * height && abs(dx) <= abs(dy)

    private const val STRAIGHT = 0.8f
    private const val NARROW = 0.6f
}
