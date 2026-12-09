package org.quesel.core.ocr

/**
 * The text the apps on screen report through accessibility and the OCR lines of the same screen:
 * which boxes cover each other, how to drop duplicate lines and how to merge the two readings.
 * Pure geometry, so the rules that decide what the user sees can be tested in `core`.
 */
object AppText {
    /** Whether [a]'s box covers at least [frac] of [b]'s. */
    fun covers(a: TextLine, b: TextLine, frac: Float): Boolean = covers(a.quad.bounds(), b.quad.bounds(), frac)

    /** Whether the app's own text already covers this detected box: no need to read it with OCR. */
    fun covered(app: List<TextLine>, box: Quad): Boolean {
        val q = box.bounds()
        return app.any { covers(it.quad.bounds(), q, 0.4f) }
    }

    fun covers(p: FloatArray, q: FloatArray, frac: Float): Boolean {
        val w = minOf(p[2], q[2]) - maxOf(p[0], q[0])
        val h = minOf(p[3], q[3]) - maxOf(p[1], q[1])
        if (w <= 0 || h <= 0) return false
        return w * h >= frac * (q[2] - q[0]) * (q[3] - q[1])
    }

    /** A container and its children can both report the same text: keep the longest copy. */
    fun dedupe(lines: List<TextLine>): List<TextLine> {
        val kept = ArrayList<TextLine>()
        for (l in lines.sortedByDescending { it.text.length }) if (kept.none { covers(it, l, 0.7f) }) kept += l
        return kept.sortedWith(compareBy({ it.quad.bounds()[1] }, { it.quad.bounds()[0] }))
    }

    /** The apps' own lines plus the OCR lines over places they do not cover (pictures). */
    fun merge(app: List<TextLine>, ocr: List<TextLine>): List<TextLine> =
        if (app.isEmpty()) ocr else app + ocr.filter { o -> app.none { covers(it, o, 0.4f) } }
}
