package org.quesel.core.ocr

/**
 * Finds the windows a screenshot shows blacked out. In split screen or picture-in-picture the
 * platform captures a FLAG_SECURE window (a banking app, an incognito tab) as solid black while
 * the accessibility tree still offers its text: that text must not be shown, copied or sent.
 */
object SecurePane {
    /** A window's bounds in screen pixels. */
    class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** Channel value at or below which a pixel counts as black (a scaled copy is not exact). */
    private const val DARK = 8

    /** Fewer visible samples than this say nothing about a window. */
    private const val MIN_SAMPLES = 4

    /**
     * Indices of [windows] (top window first) whose visible part is black in [img], a copy of the
     * screen scaled by [scale] image pixels per screen pixel. Only the part not under a window
     * listed before it counts, and pixels within [margin] image pixels of any window edge are
     * skipped: scaling blends them with the neighbouring window. A window with too few visible
     * samples is not reported (its text is hidden under the windows above it anyway).
     */
    fun blackedOut(img: ArgbImage, scale: Float, windows: List<Bounds>, margin: Int = 2): Set<Int> {
        require(scale > 0f) { "scale must be positive" }
        val out = HashSet<Int>()
        val m = margin / scale // the margin in screen pixels
        for ((i, w) in windows.withIndex()) {
            val x0 = maxOf(0, (w.left * scale).toInt()); val x1 = minOf(img.width, (w.right * scale).toInt() + 1)
            val y0 = maxOf(0, (w.top * scale).toInt()); val y1 = minOf(img.height, (w.bottom * scale).toInt() + 1)
            var samples = 0
            var black = true
            loop@ for (y in y0 until y1) {
                val sy = (y + 0.5f) / scale
                for (x in x0 until x1) {
                    val sx = (x + 0.5f) / scale
                    if (!inside(w, sx, sy, -m)) continue
                    if ((0 until i).any { inside(windows[it], sx, sy, m) }) continue
                    samples++
                    val p = img.pixels[y * img.width + x]
                    if ((p shr 16 and 0xff) > DARK || (p shr 8 and 0xff) > DARK || (p and 0xff) > DARK) { black = false; break@loop }
                }
            }
            if (black && samples >= MIN_SAMPLES) out += i
        }
        return out
    }

    /** Whether ([x], [y]) is inside [b] grown by [grow] screen pixels (shrunk when negative). */
    private fun inside(b: Bounds, x: Float, y: Float, grow: Float) =
        x >= b.left - grow && x < b.right + grow && y >= b.top - grow && y < b.bottom + grow
}
