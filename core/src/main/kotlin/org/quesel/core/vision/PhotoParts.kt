package org.quesel.core.vision

/**
 * The separate pictures on a screen's grid, each with the box around it, to tell the backdrop of a
 * photo from what the photo shows: a wall, sky or lawn runs into the corners and along the sides
 * of its picture, an object in front of it seldom does.
 */
internal class PhotoParts(private val width: Int, private val height: Int, inPicture: (Int) -> Boolean, busy: (Int) -> Boolean) {
    private class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** Per cell the picture it belongs to, counted from 1; 0 outside. */
    private val part = IntArray(width * height)
    private val bounds = ArrayList<Bounds>()

    init {
        val queue = IntArray(part.size)
        for (start in part.indices) {
            if (part[start] != 0 || !inPicture(start)) continue
            val id = bounds.size + 1
            var l = width; var t = height; var r = 0; var b = 0
            var head = 0
            var tail = 0
            part[start] = id
            queue[tail++] = start
            while (head < tail) {
                val i = queue[head++]
                val x = i % width; val y = i / width
                l = minOf(l, x); r = maxOf(r, x + 1); t = minOf(t, y); b = maxOf(b, y + 1)
                for (d in 0 until 4) {
                    val nx = x + STEP_X[d]; val ny = y + STEP_Y[d]
                    if (nx !in 0 until width || ny !in 0 until height) continue
                    val n = ny * width + nx
                    if (part[n] == 0 && inPicture(n)) { part[n] = id; queue[tail++] = n }
                }
            }
            bounds += trimmed(Bounds(l, t, r, b), queue, tail, busy)
        }
    }

    /**
     * [box] without the rows and columns that hold little of the picture itself: closing the gaps
     * in a picture stretches it, over a narrow margin as far as the edge of the screen.
     */
    private fun trimmed(box: Bounds, cells: IntArray, count: Int, busy: (Int) -> Boolean): Bounds {
        val columns = IntArray(width)
        val rows = IntArray(height)
        for (k in 0 until count) if (busy(cells[k])) { columns[cells[k] % width]++; rows[cells[k] / width]++ }
        val inColumn = (box.bottom - box.top) * FILLED
        val inRow = (box.right - box.left) * FILLED
        val l = columns.indexOfFirst { it >= inColumn }
        val t = rows.indexOfFirst { it >= inRow }
        if (l < 0 || t < 0) return box
        return Bounds(l, t, columns.indexOfLast { it >= inColumn } + 1, rows.indexOfLast { it >= inRow } + 1)
    }

    /** Whether [mask] lies in its picture the way a backdrop does; [solid] is its share of the hull around it. */
    fun isBackdrop(mask: ObjectMask, solid: Float): Boolean {
        val p = pictureOf(mask) ?: return false
        if (covers(mask, p.left, p.top) || covers(mask, p.right - CORNER, p.top)) return true
        val rows = p.top until p.bottom
        val columns = p.left until p.right
        val left = rows.share { y -> (0 until SIDE).any { mask[p.left + it, y] } }
        val right = rows.share { y -> (1..SIDE).any { mask[p.right - it, y] } }
        val top = columns.share { x -> (0 until SIDE).any { mask[x, p.top + it] } }
        val bottom = columns.share { x -> (1..SIDE).any { mask[x, p.bottom - it] } }
        // Someone cropped by the lower edge of a portrait also reaches the sides, but stands up from there
        // in one compact shape; a backdrop has a bay where the object in front of it is.
        val standing = bottom > TOUCH && top <= TOUCH && solid >= COMPACT && (mask.bottom - mask.top) >= STANDING * (p.bottom - p.top)
        if (standing) return false
        return listOf(left, right, top, bottom).count { it > TOUCH } >= 3 || left + right + top + bottom > MAX_ALONG
    }

    /** The picture most of [mask] is in. */
    private fun pictureOf(mask: ObjectMask): Bounds? {
        val cells = IntArray(bounds.size + 1)
        mask.forEach { x, y -> cells[part[y * width + x]]++ }
        cells[0] = 0
        val most = cells.indices.maxBy { cells[it] }
        return if (cells[most] == 0) null else bounds[most - 1]
    }

    private fun covers(mask: ObjectMask, x: Int, y: Int): Boolean {
        var n = 0
        for (dy in 0 until CORNER) for (dx in 0 until CORNER) if (mask[x + dx, y + dy]) n++
        return n > CORNER * CORNER * CORNER_SHARE
    }

    private inline fun IntRange.share(hit: (Int) -> Boolean): Float = count(hit).toFloat() / count()

    private companion object {
        val STEP_X = intArrayOf(-1, 1, 0, 0)
        val STEP_Y = intArrayOf(0, 0, -1, 1)

        // Chosen on the same screens as the rules in ScreenOutlines (docs/research/objects.md).
        /** Cells from a picture's border that still count as touching it. */
        const val SIDE = 4
        /** Share of a row or column that must be busy for the picture to reach it. */
        const val FILLED = 0.25f
        const val CORNER = 6
        const val CORNER_SHARE = 0.3f
        const val TOUCH = 0.1f
        /** Sides' worth of a picture's border along which an object may run. */
        const val MAX_ALONG = 1f
        const val STANDING = 0.5f
        const val COMPACT = 0.8f
    }
}
