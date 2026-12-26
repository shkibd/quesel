package org.quesel.core.live

import org.quesel.core.geom.Box

/** Puts places to read together: many small ones cost more than a few larger ones. */
object Areas {
    /** Areas that touch or overlap become one. */
    fun joined(boxes: List<Box>): List<Box> = merged(boxes) { a, b ->
        a.left <= b.right + CLOSE && b.left <= a.right + CLOSE && a.top <= b.bottom + CLOSE && b.top <= a.bottom + CLOSE
    }

    /** Areas also become one where the space between them adds little to what is read. */
    fun packed(boxes: List<Box>): List<Box> = merged(joined(boxes)) { a, b -> union(a, b).area <= (a.area + b.area) * WASTE + EACH }

    private inline fun merged(boxes: List<Box>, together: (Box, Box) -> Boolean): List<Box> {
        val out = boxes.toMutableList()
        var i = 0
        while (i < out.size) {
            val j = out.indices.firstOrNull { it != i && together(out[i], out[it]) }
            if (j == null) { i++; continue }
            out[i] = union(out[i], out[j])
            out.removeAt(j); i = 0
        }
        return out
    }

    private fun union(a: Box, b: Box) = Box(minOf(a.left, b.left), minOf(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))

    /** The part of [b] inside [a]; without any width or height when there is none. */
    fun cut(b: Box, a: Box): Box {
        val l = maxOf(a.left, b.left); val t = maxOf(a.top, b.top)
        return Box(l, t, maxOf(l, minOf(a.right, b.right)), maxOf(t, minOf(a.bottom, b.bottom)))
    }

    /** How much of [b] lies inside [a], from 0 to 1. */
    fun covered(b: Box, a: Box): Float {
        val w = minOf(a.right, b.right) - maxOf(a.left, b.left); val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        return if (w <= 0 || h <= 0 || b.area <= 0) 0f else w * h / b.area
    }

    private const val CLOSE = 8f
    private const val WASTE = 1.4f
    /** Reading a place has a price of its own, as much as this many pixels. */
    private const val EACH = 4000f
}
