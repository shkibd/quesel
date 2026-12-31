package org.quesel.core.ocr

/** Lines that run from right to left: their first letter has the largest place in [TextLine.charPos]. */
internal object RightToLeft {
    fun letter(c: Char): Boolean = VisualLine.direction(c) == VisualLine.Direction.RTL

    /** Whether at least half of the words of [text] are Hebrew, Arabic or the like: a long foreign name does not turn a line. */
    fun line(text: String): Boolean {
        var rtl = 0; var other = 0
        for (word in text.split(' ')) if (word.any(::letter)) rtl++ else if (word.any { it.isLetter() }) other++
        return rtl > 0 && rtl >= other
    }

    /**
     * From where to where the letters [from]..[to] of a line reach, as shares of its length, by the
     * places of the letters themselves: the spaces around a foreign word are on its other side.
     */
    fun span(at: FloatArray, from: Int, to: Int): Pair<Float, Float> {
        var a = 1f; var z = 0f
        for (i in from..to) { a = minOf(a, at[i]); z = maxOf(z, at[i]) }
        val half = if (to > from) (z - a) / (to - from) / 2 else 0.5f / at.size
        return (a - half).coerceIn(0f, 1f) to (z + half).coerceIn(0f, 1f)
    }
}
