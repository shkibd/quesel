package org.quesel.core.live

import org.quesel.core.geom.Box
import kotlin.math.ceil
import kotlin.math.floor

/**
 * A place of a frame that shows something Quesel drew over the screen instead of the screen
 * itself (Android 13 and older photograph the whole display, translations included). [under] is
 * an earlier picture of the content there, which moved by [motion] since; null when nobody knows
 * what is there.
 */
class Veil(val box: Box, val under: Luma?, val motion: Motion)

/**
 * Takes the [veils] off this frame before it is compared: what is known to be under them is put
 * back where it is by now, so a page with translations on it compares like the page alone. Where
 * nothing is known the place becomes plain, in whole cells, so its edge does not count as content.
 */
fun Luma.unveil(veils: List<Veil>) {
    for (v in veils) {
        val grid = if (v.under == null) ScreenChange.CELL else 1
        val l = (floor(v.box.left / grid).toInt() * grid).coerceIn(0, width); val r = (ceil(v.box.right / grid).toInt() * grid).coerceIn(0, width)
        val t = (floor(v.box.top / grid).toInt() * grid).coerceIn(0, height); val b = (ceil(v.box.bottom / grid).toInt() * grid).coerceIn(0, height)
        for (y in t until b) for (x in l until r) {
            val was = v.under?.at((x - v.motion.dx) / v.motion.scale, (y - v.motion.dy) / v.motion.scale) ?: 0f
            px[y * width + x] = maxOf(0f, was).toInt().toByte()
        }
    }
}
