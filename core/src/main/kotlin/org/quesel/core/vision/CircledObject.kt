package org.quesel.core.vision

import org.quesel.core.geom.Box

/**
 * Which object a circle was drawn around. People draw loosely and around the thing they mean, so
 * the object lies in the circle and takes up a good part of it. A circle around several things, or
 * around a scene with something small in it, means all of what it holds.
 */
object CircledObject {
    /** The answer for one circle: [index] of the object it is meant for, or -1; [several] when it holds more than one. */
    class Pick(val index: Int, val several: Boolean)

    fun pick(circle: Box, objects: List<Box>): Pick {
        val held = objects.indices.filter { fits(circle, objects[it]) }
        val largest = held.maxByOrNull { objects[it].area } ?: return Pick(-1, false)
        val main = objects[largest]
        // A part of the largest one (a face, a wheel) is not another object.
        val another = held.any { it != largest && shared(objects[it], main) < PART * objects[it].area && objects[it].area >= RIVAL * main.area }
        return if (another) Pick(-1, true) else Pick(largest, false)
    }

    private fun fits(circle: Box, o: Box): Boolean {
        val inside = shared(circle, o)
        return o.area > 0f && inside >= INSIDE * o.area && inside >= FILLS * circle.area
    }

    private fun shared(a: Box, b: Box): Float {
        val w = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        return if (w <= 0f || h <= 0f) 0f else w * h
    }

    /** The share of the object that must lie in the circle: strokes cut corners. */
    private const val INSIDE = 0.75f
    /** The share of the circle the object must take up: drawn with twice its width and height around it. */
    private const val FILLS = 0.22f
    /** Another object counts from this share of the largest one's size on. */
    private const val RIVAL = 0.35f
    private const val PART = 0.6f
}
