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

    /**
     * The [rows] of one text without those the app squeezed: of a row half scrolled away only a
     * strip is left, and one that is gone may come with letters many times as high as wide.
     */
    fun whole(rows: List<TextLine>): List<TextLine> {
        if (rows.isEmpty()) return rows
        val high = rows.map { l -> l.quad.bounds().let { it[3] - it[1] } }
        val usual = high.sorted()[rows.size / 2]
        return rows.filterIndexed { i, l ->
            val b = l.quad.bounds(); val letter = (b[2] - b[0]) / l.text.length
            val cut = (i == 0 || i == rows.lastIndex) && high[i] < usual * CUT
            !cut && (l.text.length < FEW || high[i] in letter * LOWEST..letter * HIGHEST)
        }
    }

    private const val CUT = 0.6f
    /** Fewer letters than this may all be narrow. */
    private const val FEW = 3
    /** How high a row is, in the widths of its letters: Chinese in a tight row, and "ill" in a wide one. */
    private const val LOWEST = 0.8f
    private const val HIGHEST = 6.5f

    /**
     * [lines] without the paragraphs the app told only parts of: [unplaced] are boxes of texts whose
     * letters it did not place (a browser may place the links of a sentence and not the words
     * between them). Such a paragraph has to be read as a whole, or its pieces make no sense.
     */
    fun solid(lines: List<TextLine>, unplaced: List<FloatArray>): List<TextLine> {
        if (unplaced.isEmpty()) return lines
        val left = lines.toMutableList()
        val gaps = ArrayDeque(unplaced)
        while (gaps.isNotEmpty() && left.isNotEmpty()) {
            val g = gaps.removeFirst()
            val near = left.filter { l ->
                val b = l.quad.bounds(); val h = b[3] - b[1]
                // The next row of the paragraph, or the next piece of the same one.
                val inRow = minOf(b[3], g[3]) - maxOf(b[1], g[1]) > h / 2
                if (inRow) minOf(b[2], g[2]) - maxOf(b[0], g[0]) > -h / 2
                else minOf(b[2], g[2]) > maxOf(b[0], g[0]) && maxOf(b[1], g[1]) - minOf(b[3], g[3]) < NEXT_ROW * h
            }
            left -= near.toSet()
            near.mapTo(gaps) { it.quad.bounds() }
        }
        return left
    }

    /** Rows of one paragraph are closer together than this, in text heights. */
    private const val NEXT_ROW = 0.75f

    /** The apps' own lines plus the OCR lines over places they do not cover (pictures). */
    fun merge(app: List<TextLine>, ocr: List<TextLine>): List<TextLine> =
        if (app.isEmpty()) ocr else app + ocr.filter { o -> app.none { covers(it, o, 0.4f) } }
}
