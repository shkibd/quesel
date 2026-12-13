package org.quesel.core.ocr

/** An axis-aligned rectangle in image pixels: the pure form of Android's Rect. */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * Text geometry shared by the overlay and its tests: which characters a selection border
 * actually covers, which lines lie inside it, what is worth translating and half-size pixels.
 */
object TextGeometry {
    /**
     * [line] cut to the characters whose centre lies between [x0] and [x1] ([left], [width]: the
     * line's frame x and width), so the text matches what the selection border shows.
     */
    fun clipChars(line: TextLine, left: Float, width: Float, x0: Float, x1: Float): TextLine? {
        val text = line.text; val pos = line.charPos
        if (pos.size != text.length) return line.takeIf { left >= x0 && left + width <= x1 }
        val keep = StringBuilder(); val kept = ArrayList<Float>()
        for (k in text.indices) if (left + width * pos[k] in x0..x1) {
            if (text[k] == ' ' && (keep.isEmpty() || keep.last() == ' ')) continue
            keep.append(text[k]); kept += pos[k]
        }
        while (keep.isNotEmpty() && keep.last() == ' ') { keep.setLength(keep.length - 1); kept.removeAt(kept.size - 1) }
        if (keep.isEmpty()) return null
        return if (keep.length == text.length) line else TextLine(keep.toString(), line.quad, line.confidence, kept.toFloatArray(), line.paragraph)
    }

    /**
     * [lines] read from [area] (a region of the frame) cut to what the selection border [sel]
     * shows: lines at least 60 % inside it vertically, cut to the characters inside it.
     */
    fun inside(lines: List<TextLine>, area: PixelRect, sel: PixelRect): List<TextLine> = lines.mapNotNull { line ->
        val b = line.quad.bounds(); val top = b[1] + area.top; val bottom = b[3] + area.top
        val overlap = minOf(bottom, sel.bottom.toFloat()) - maxOf(top, sel.top.toFloat())
        if (overlap < 0.6f * (bottom - top)) null
        else clipChars(line, b[0] + area.left, b[2] - b[0], sel.left.toFloat(), sel.right.toFloat())
    }

    /** Lines worth translating: not in the captured status bar, and containing real words. */
    fun translatable(lines: List<TextLine>, statusBarHeight: Int): List<TextLine> = lines.filter { line ->
        val b = line.quad.bounds()
        b[1] >= statusBarHeight && line.text.count { it.isLetter() } >= 2 && line.confidence >= 0.5f
    }

    /** [img] at half size, each pixel the average of a 2×2 block. Odd trailing row/column is dropped. */
    fun half(img: ArgbImage): ArgbImage {
        val w = img.width / 2; val h = img.height / 2; val src = img.pixels; val out = IntArray(w * h)
        for (y in 0 until h) {
            val r0 = 2 * y * img.width; val r1 = r0 + img.width
            for (x in 0 until w) {
                val a = src[r0 + 2 * x]; val b = src[r0 + 2 * x + 1]; val c = src[r1 + 2 * x]; val d = src[r1 + 2 * x + 1]
                fun ch(sh: Int) = (((a shr sh) and 255) + ((b shr sh) and 255) + ((c shr sh) and 255) + ((d shr sh) and 255)) / 4
                out[y * w + x] = (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }
        }
        return ArgbImage(w, h, out)
    }
}
