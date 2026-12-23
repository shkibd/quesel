package org.quesel.core.ui

import org.quesel.core.geom.TurnedBox

/** Which word a finger means, for upright and slanted text alike: distances are taken along each word's own line. */
object WordHit {
    /**
     * The word at ([x], [y]) or closest to it within [pad] of its box; -1 without one. With [nearest]
     * a point off the words takes the nearest line first (the distance across it counts most) and
     * then the closest word on that line.
     */
    inline fun <T> at(
        words: List<T>, x: Float, y: Float, pad: Float, nearest: Boolean, box: (T) -> TurnedBox, line: (T) -> Int,
    ): Int {
        var hit = -1; var best = Float.MAX_VALUE
        var closest = -1; var gap = Float.MAX_VALUE
        for (i in words.indices) {
            val b = box(words[i])
            val along = b.gapAlong(x, y); val across = b.gapAcross(x, y)
            if (along <= pad && across <= pad && along + across < best) { best = along + across; hit = i }
            val d = across * LINE_FIRST + along
            if (d < gap) { gap = d; closest = i }
        }
        if (hit >= 0 || !nearest || closest < 0) return hit
        val on = line(words[closest])
        var along = Float.MAX_VALUE
        for (i in words.indices) {
            if (line(words[i]) != on) continue
            val d = box(words[i]).gapAlong(x, y)
            if (d < along) { along = d; hit = i }
        }
        return hit
    }

    /** One pixel off a line outweighs any distance along it. */
    const val LINE_FIRST = 1000f
}
