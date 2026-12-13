package org.quesel.ml

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine

/**
 * Text recognition for a frame much taller than the screen, such as a stitched long screenshot.
 * The detector shrinks a 12000-pixel page until its text is gone, so the frame is read in
 * horizontal tiles with a small overlap; the lines keep their coordinates in the tall frame.
 */
object TallOcr {
    fun run(img: ArgbImage, maxSide: Int = 1600, skip: ((Quad) -> Boolean)? = null,
            cancelled: () -> Boolean = { false }, counts: LocalOcr.Counts? = null): List<TextLine> {
        if (img.height <= img.width * 5 / 2) return LocalOcr.run(img, maxSide, skip, cancelled, counts)
        val tile = maxOf(img.width * 3 / 2, 480).coerceAtMost(img.height)
        val overlap = maxOf(24, tile / 10)
        val out = ArrayList<TextLine>()
        // One run's diagnostics per tile, summed here so the whole page, not its last tile,
        // decides whether it looks unreadable (the "script likely missing" hint).
        val total = LocalOcr.Counts()
        var top = 0
        while (true) {
            // Same contract as LocalOcr.run: a cancelled read has no result, never a prefix
            // that a caller could publish as the whole page.
            if (cancelled()) return emptyList()
            val bottom = minOf(top + tile, img.height)
            val part = if (top == 0 && bottom == img.height) img else crop(img, top, bottom)
            val shiftedSkip = if (skip == null) null else { q: Quad -> skip(offset(q, top)) }
            val tileCounts = LocalOcr.Counts()
            val lines = LocalOcr.run(part, maxSide, shiftedSkip, cancelled, tileCounts)
            // A cancelled tile leaves the previous tile's counts in place, so it must not be summed.
            if (cancelled()) return emptyList()
            total.add(tileCounts)
            for (l in lines) {
                val q = offset(l.quad, top)
                val b = q.bounds()
                if (top > 0 && (b[1] + b[3]) / 2 < top + overlap / 2) continue // already read above
                // A line cut by this tile's bottom edge is read whole by the next tile.
                if (bottom < img.height && b[3] >= bottom - 2) continue
                val line = TextLine(l.text, q, l.confidence, l.charPos, l.paragraph)
                if (!duplicate(out, line)) out += line
            }
            if (bottom >= img.height) break
            top = bottom - overlap
        }
        counts?.put(total.unread, total.readable)
        return out
    }

    private fun crop(img: ArgbImage, top: Int, bottom: Int): ArgbImage {
        val h = bottom - top
        val out = IntArray(img.width * h)
        System.arraycopy(img.pixels, top * img.width, out, 0, out.size)
        return ArgbImage(img.width, h, out)
    }

    private fun offset(q: Quad, dy: Int) = Quad(q.xs, FloatArray(4) { q.ys[it] + dy })

    /** A line crossing a tile boundary can be read twice: keep the first reading. */
    private fun duplicate(seen: List<TextLine>, line: TextLine): Boolean {
        val b = line.quad.bounds()
        for (i in maxOf(0, seen.size - 40) until seen.size) {
            val o = seen[i]
            if (o.text != line.text) continue
            val p = o.quad.bounds()
            val overlapX = minOf(b[2], p[2]) - maxOf(b[0], p[0])
            val minW = minOf(b[2] - b[0], p[2] - p[0])
            if (overlapX < 0.5f * minW) continue // a repeated label on the same row, not the same line
            val overlapY = minOf(b[3], p[3]) - maxOf(b[1], p[1])
            if (overlapY >= 0.5f * minOf(b[3] - b[1], p[3] - p[1])) return true
        }
        return false
    }
}
