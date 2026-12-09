package org.quesel.core.ocr

import kotlin.math.min

/** [org.quesel.core.geom.Region], kept at its historical package for callers. */
typealias Region = org.quesel.core.geom.Region

/**
 * Lays crops out for one upload: a row for one or two, a two-column grid for more. The crops
 * keep their aspect ratio and are only ever shrunk, so that the composition fits [maxSide] on the
 * longest side; [gap] pixels of white separate them, so a search service sees the separate
 * selections as distinct pictures rather than as one scene.
 *
 * A single crop that is the whole image and already fits [maxSide] is returned itself, not
 * copied: treat the result as read-only in that case (the same ownership rule as Android's
 * `Bitmap.createBitmap`).
 */
fun composeCrops(parts: List<ArgbImage>, maxSide: Int, gap: Int): ArgbImage =
    compose(parts.map { it to Region(0, 0, it.width, it.height) }, maxSide, gap)

/**
 * [composeCrops] for [regions] of one [src] image: each region is scaled straight from the
 * source into the result, so no full-size copy of any crop is made first.
 *
 * A single region that covers the whole [src] and fits [maxSide] returns [src] itself, not a
 * copy: do not mutate the result then.
 */
fun composeRegions(src: ArgbImage, regions: List<Region>, maxSide: Int, gap: Int): ArgbImage {
    for (r in regions) require(r.left >= 0 && r.top >= 0 && r.left + r.width <= src.width && r.top + r.height <= src.height) {
        "region outside the image"
    }
    return compose(regions.map { src to it }, maxSide, gap)
}

private fun compose(parts: List<Pair<ArgbImage, Region>>, maxSide: Int, gap: Int): ArgbImage {
    require(parts.isNotEmpty()) { "no crops to compose" }
    require(maxSide > 0) { "maxSide must be positive" }
    require(gap >= 0) { "gap must not be negative" }
    if (parts.size == 1) {
        val (src, r) = parts[0]
        val side = maxOf(r.width, r.height)
        if (side <= maxSide && r.width == src.width && r.height == src.height) return src
        val factor = min(1.0, maxSide.toDouble() / side)
        val w = (r.width * factor).toInt().coerceAtLeast(1)
        val h = (r.height * factor).toInt().coerceAtLeast(1)
        val out = IntArray(w * h)
        draw(src, r, out, w, 0, 0, w, h)
        return ArgbImage(w, h, out)
    }

    val rows = parts.chunked(2)
    val rowGap = gap * (rows.size - 1)
    // One common factor keeps the relative crop sizes; 1 is the largest, so nothing is enlarged.
    var factor = 1.0
    for (row in rows) {
        val widthLimit = maxSide - gap * (row.size - 1)
        factor = min(factor, widthLimit.toDouble() / row.sumOf { it.second.width })
    }
    factor = min(factor, (maxSide - rowGap).toDouble() / rows.sumOf { row -> row.maxOf { it.second.height } })
    factor = factor.coerceIn(1e-3, 1.0)

    fun sizeOf(r: Region) = Pair((r.width * factor).toInt().coerceIn(1, r.width), (r.height * factor).toInt().coerceIn(1, r.height))
    val sizes = rows.map { row -> row.map { sizeOf(it.second) } }
    val width = sizes.maxOf { row -> row.sumOf { it.first } + gap * (row.size - 1) }
    val height = sizes.sumOf { row -> row.maxOf { it.second } } + rowGap
    val out = IntArray(width * height) { GAP_COLOR }
    var y = 0
    rows.forEachIndexed { i, row ->
        val rowHeight = sizes[i].maxOf { it.second }
        var x = (width - (sizes[i].sumOf { it.first } + gap * (row.size - 1))) / 2
        row.forEachIndexed { j, (src, r) ->
            val (w, h) = sizes[i][j]
            draw(src, r, out, width, x, y + (rowHeight - h) / 2, w, h)
            x += w + gap
        }
        y += rowHeight + gap
    }
    return ArgbImage(width, height, out)
}

private const val GAP_COLOR = 0xFFFFFFFF.toInt()

/**
 * Region [r] of [src], resized to [w] × [h] (nearest neighbour: uploads are compressed anyway and
 * this stays cheap on a phone), written into [out] (row length [stride]) at [x], [y].
 */
private fun draw(src: ArgbImage, r: Region, out: IntArray, stride: Int, x: Int, y: Int, w: Int, h: Int) {
    for (dy in 0 until h) {
        val srcRow = (r.top + (dy.toLong() * r.height / h).toInt()) * src.width + r.left
        val dstRow = (y + dy) * stride + x
        if (w == r.width) { System.arraycopy(src.pixels, srcRow, out, dstRow, w); continue }
        for (dx in 0 until w) out[dstRow + dx] = src.pixels[srcRow + (dx.toLong() * r.width / w).toInt()]
    }
}
