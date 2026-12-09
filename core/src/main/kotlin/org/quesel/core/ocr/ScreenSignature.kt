package org.quesel.core.ocr

/**
 * The change detector of live translation: a coarse grid of mean brightness, and the rule that
 * one or two changed cells (a blinking cursor) are not a screen change while a few are.
 */
object ScreenSignature {
    /**
     * Cell brightness from every second pixel of every second row below [skipTop]. [row] returns
     * one row of packed 0xAARRGGBB pixels for a y coordinate.
     */
    fun of(width: Int, height: Int, skipTop: Int, rowPx: Int, cols: Int, row: (Int) -> IntArray): IntArray {
        require(width > 0 && height > 0) { "image dimensions must be positive" }
        require(rowPx > 0 && cols > 0) { "signature cell size must be positive" }
        val top = skipTop.coerceIn(0, height - 1)
        val rows = ((height - top) / rowPx).coerceIn(1, 256)
        val out = IntArray(rows * cols)
        val count = IntArray(out.size)
        val h = height - top
        var y = top
        while (y < height) {
            val line = row(y)
            require(line.size >= width) { "a row must hold at least width pixels" }
            val cellRow = ((y - top).toLong() * rows / h).toInt() * cols
            var x = 0
            while (x < width) {
                val p = line[x]
                val cell = cellRow + (x.toLong() * cols / width).toInt()
                out[cell] += (((p shr 16) and 0xff) * 299 + ((p shr 8) and 0xff) * 587 + (p and 0xff) * 114) / 1000
                count[cell]++
                x += 2
            }
            y += 2
        }
        for (i in out.indices) if (count[i] > 0) out[i] /= count[i]
        return out
    }

    /** A few changed cells (a new line of text) mean a change; one or two (a cursor) do not. */
    fun meaningful(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size) return true
        var changed = 0
        for (i in a.indices) if (kotlin.math.abs(a[i] - b[i]) >= 3) changed++
        return changed >= 4
    }
}
