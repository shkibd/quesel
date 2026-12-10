package org.quesel.core.ui

import org.quesel.core.geom.Box

/**
 * Where the small chips of detected QR/barcodes go on the overlay. Each chip prefers a spot under
 * its code, then above it, then over it; a spot counts only if it lies inside the band that the
 * top controls, the panel and the search bar leave free, and does not touch a chip placed before.
 * A code at least partly in that band always gets its chip inside it.
 * Codes higher on the screen choose first, so their chips keep the natural spot under the code.
 */
object ChipPlacement {
    /** A chip [width] x [height] for the code at [code]. */
    class Chip(val code: Box, val width: Float, val height: Float)

    /**
     * The top-left corner of each chip in [chips], in the same order, inside a host
     * [hostWidth] wide whose free band runs from [top] to [bottom]. [margin] is the gap kept to
     * the code, the host's sides and the other chips.
     */
    fun place(chips: List<Chip>, hostWidth: Float, top: Float, bottom: Float, margin: Float): List<Pair<Float, Float>> {
        val out = arrayOfNulls<Pair<Float, Float>>(chips.size)
        val taken = ArrayList<Box>()
        for (i in chips.indices.sortedBy { chips[it].code.top }) {
            val c = chips[i]
            val w = c.width; val h = c.height; val r = c.code
            val x = (r.centerX - w / 2f).coerceIn(margin, maxOf(margin, hostWidth - w - margin))
            val wanted = listOf(r.bottom + margin, r.top - margin - h, r.centerY - h / 2f)
            // A code the panel or a bar covers completely keeps its chip beside it, under that
            // cover too: a chip pulled into view for a code nobody can see only crowds the others.
            if (r.bottom <= top || r.top >= bottom) { out[i] = x to wanted[0]; continue }
            fun free(y: Float) = taken.none { overlaps(it, Box(x, y - margin, x + w, y + h + margin)) }
            fun clamp(y: Float) = y.coerceIn(top, maxOf(top, bottom - h))
            val y = wanted.firstOrNull { it >= top && it + h <= bottom && free(it) }
                ?: wanted.map(::clamp).firstOrNull(::free)
                ?: clamp(wanted[0])
            taken += Box(x, y, x + w, y + h)
            out[i] = x to y
        }
        return out.map { it ?: (0f to 0f) }
    }

    private fun overlaps(a: Box, b: Box) =
        minOf(a.right, b.right) > maxOf(a.left, b.left) && minOf(a.bottom, b.bottom) > maxOf(a.top, b.top)
}
