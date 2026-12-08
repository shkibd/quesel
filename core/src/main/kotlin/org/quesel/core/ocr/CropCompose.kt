package org.quesel.core.ocr

import kotlin.math.min

/**
 * Lays crops out for one upload: a row for one or two, a two-column grid for more. The crops
 * keep their aspect ratio and are only ever shrunk, so that the composition fits [maxSide] on the
 * longest side; [gap] pixels of white separate them, so a search service sees the separate
 * selections as distinct pictures rather than as one scene.
 */
fun composeCrops(parts: List<ArgbImage>, maxSide: Int, gap: Int): ArgbImage {
    require(parts.isNotEmpty()) { "no crops to compose" }
    require(maxSide > 0) { "maxSide must be positive" }
    require(gap >= 0) { "gap must not be negative" }
    if (parts.size == 1) return fit(parts[0], maxSide)

    val rows = parts.chunked(2)
    val rowGap = gap * (rows.size - 1)
    // One common factor keeps the relative crop sizes; 1 is the largest, so nothing is enlarged.
    var factor = 1.0
    for (row in rows) {
        val widthLimit = maxSide - gap * (row.size - 1)
        factor = min(factor, widthLimit.toDouble() / row.sumOf { it.width })
    }
    factor = min(factor, (maxSide - rowGap).toDouble() / rows.sumOf { row -> row.maxOf { it.height } })
    factor = factor.coerceIn(1e-3, 1.0)

    val scaledRows = rows.map { row ->
        row.map { src ->
            val w = (src.width * factor).toInt().coerceIn(1, src.width)
            val h = (src.height * factor).toInt().coerceIn(1, src.height)
            scale(src, w, h)
        }
    }
    val width = scaledRows.maxOf { row -> row.sumOf { it.width } + gap * (row.size - 1) }
    val height = scaledRows.sumOf { row -> row.maxOf { it.height } } + rowGap
    val out = IntArray(width * height) { GAP_COLOR }
    var y = 0
    for (row in scaledRows) {
        val rowHeight = row.maxOf { it.height }
        val rowWidth = row.sumOf { it.width } + gap * (row.size - 1)
        var x = (width - rowWidth) / 2
        for (img in row) {
            val top = y + (rowHeight - img.height) / 2
            for (rowY in 0 until img.height) {
                System.arraycopy(img.pixels, rowY * img.width, out, (top + rowY) * width + x, img.width)
            }
            x += img.width + gap
        }
        y += rowHeight + gap
    }
    return ArgbImage(width, height, out)
}

private const val GAP_COLOR = 0xFFFFFFFF.toInt()

/** The crop, shrunk to fit a [maxSide] square when it is larger; returned unchanged otherwise. */
private fun fit(src: ArgbImage, maxSide: Int): ArgbImage {
    val side = maxOf(src.width, src.height)
    if (side <= maxSide) return src
    val factor = maxSide.toDouble() / side
    return scale(src, (src.width * factor).toInt().coerceAtLeast(1), (src.height * factor).toInt().coerceAtLeast(1))
}

/** Nearest-neighbour resize: uploads are compressed anyway and this stays cheap on a phone. */
private fun scale(src: ArgbImage, width: Int, height: Int): ArgbImage {
    if (width == src.width && height == src.height) return src
    val out = IntArray(width * height)
    for (y in 0 until height) {
        val srcRow = (y.toLong() * src.height / height).toInt() * src.width
        val dstRow = y * width
        for (x in 0 until width) out[dstRow + x] = src.pixels[srcRow + (x.toLong() * src.width / width).toInt()]
    }
    return ArgbImage(width, height, out)
}
