package org.quesel.core.vision

import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import kotlin.math.min

/**
 * Objects found on the whole screen when the overlay opens: square tiles over the frame plus one
 * coarse whole-frame pass, class-agnostic merging across tiles, and the hit test a tap uses to
 * select exactly the object it landed on. Pure work; the caller runs it on a worker thread with a
 * detector and a frame.
 */
object ScreenObjects {
    /** One suggested object: its box in frame pixels and the detector's score. */
    class Marker(val box: Box, val score: Float)

    /** One detector answer before merging; [cut] marks a box that a tile edge clipped. */
    class Proposal(val box: Box, val score: Float, val cut: Boolean = false)

    /** At most this many marked objects, the highest scores first. */
    const val MAX_MARKERS = 12

    /** Two boxes this similar are the same object, whatever class each detector head named. */
    const val MERGE_IOU = 0.5f

    /** A tile-clipped box this much inside a kept box is a fragment of it and is dropped. */
    const val FRAGMENT_COVER = 0.7f

    /**
     * The detection passes for a [width] x [height] frame: first the whole frame (a coarse pass
     * that keeps large objects whole), then square tiles of [side] px, the last row and column
     * aligned to the frame edge, overlapping by [overlap]. A tile is never larger than the frame.
     */
    fun tiles(width: Int, height: Int, side: Int = 800, overlap: Float = 0.25f): List<Box> {
        if (width <= 0 || height <= 0) return emptyList()
        val square = minOf(side, width, height)
        if (square <= 0) return emptyList()
        val step = maxOf(1, (square * (1f - overlap.coerceIn(0f, 0.9f))).toInt())
        val xs = axis(width, square, step)
        val ys = axis(height, square, step)
        val out = ArrayList<Box>(1 + xs.size * ys.size)
        out += Box(0f, 0f, width.toFloat(), height.toFloat())
        for (y in ys) for (x in xs) {
            out += Box(x.toFloat(), y.toFloat(), (x + square).toFloat(), (y + square).toFloat())
        }
        return out
    }

    /**
     * Runs [detector] on every tile and merges the answers into at most [maxMarkers] markers.
     * [minSide] is the smallest accepted side in frame pixels (the app passes 48 dp). Stops early
     * with no markers when [cancelled] turns true, so a closed overlay does not keep scanning.
     */
    @Suppress("LongParameterList")
    fun detect(
        detector: BoxDetector, img: ArgbImage, minSide: Float,
        side: Int = 800, overlap: Float = 0.25f, maxMarkers: Int = MAX_MARKERS,
        scoreThreshold: Float = 0.30f, cancelled: () -> Boolean = { false },
    ): List<Marker> {
        val passes = tiles(img.width, img.height, side, overlap)
        val proposals = ArrayList<Proposal>()
        // Every square tile has the same size, so one scratch crop serves all of them.
        var scratch: IntArray? = null
        for ((index, tile) in passes.withIndex()) {
            if (cancelled()) return emptyList()
            val whole = index == 0
            val w = tile.width.toInt()
            val h = tile.height.toInt()
            if (w <= 0 || h <= 0) continue
            val crop = if (whole) img else {
                val buffer = scratch?.takeIf { it.size == w * h } ?: IntArray(w * h).also { scratch = it }
                cut(img, tile, w, h, buffer)
                ArgbImage(w, h, buffer)
            }
            for (d in detector.detectAll(crop, scoreThreshold)) {
                val box = if (whole) d.box else Box(
                    d.box.left + tile.left, d.box.top + tile.top,
                    d.box.right + tile.left, d.box.bottom + tile.top,
                )
                proposals += Proposal(box, d.score, cut = !whole && clipped(tile, d.box, img.width, img.height))
            }
        }
        return merge(proposals, img.width, img.height, minSide, maxMarkers)
    }

    /**
     * Class-agnostic merge across tiles. [Proposal]s under [minSide] or over
     * [TapTarget.MAX_PICTURE_FRACTION] of the frame are dropped; overlapping boxes are suppressed
     * at [MERGE_IOU], and a box a tile edge clipped loses to its full twin even with a lower
     * score. The survivors are the [maxMarkers] highest scores.
     */
    fun merge(
        proposals: List<Proposal>, frameWidth: Int, frameHeight: Int,
        minSide: Float, maxMarkers: Int = MAX_MARKERS,
    ): List<Marker> {
        if (frameWidth <= 0 || frameHeight <= 0) return emptyList()
        val frameArea = frameWidth.toFloat() * frameHeight
        val found = proposals.filter { p ->
            val b = p.box
            b.area > 0f && min(b.width, b.height) >= minSide && b.area <= frameArea * TapTarget.MAX_PICTURE_FRACTION
        }
        // Uncut first: the tile-edge twin is the same object seen through a smaller window.
        val ordered = found.sortedWith(compareBy<Proposal> { if (it.cut) 1 else 0 }.thenByDescending { it.score })
        val kept = ArrayList<Proposal>(ordered.size)
        for (p in ordered) {
            // A clipped box mostly inside a kept one is a piece of that object, even when the
            // IoU is low because the piece is small.
            if (kept.none { it.box.iou(p.box) > MERGE_IOU || (p.cut && covered(p.box, it.box) >= FRAGMENT_COVER) }) kept += p
        }
        return kept.sortedByDescending { it.score }.take(maxMarkers).map { Marker(it.box, it.score) }
    }

    /** Share of [part]'s area that lies inside [whole]. */
    private fun covered(part: Box, whole: Box): Float {
        val w = minOf(part.right, whole.right) - maxOf(part.left, whole.left)
        val h = minOf(part.bottom, whole.bottom) - maxOf(part.top, whole.top)
        if (w <= 0f || h <= 0f || part.area <= 0f) return 0f
        return w * h / part.area
    }

    /** The smallest marker containing ([x], [y]), or null outside every marker. */
    fun hit(markers: List<Marker>, x: Float, y: Float): Marker? =
        markers.filter { it.box.contains(x, y) }.minByOrNull { it.box.area }

    /** Positions along one axis: 0, then a step, with the last one flush against the edge. */
    private fun axis(length: Int, side: Int, step: Int): IntArray {
        if (side >= length) return intArrayOf(0)
        val last = length - side
        val out = ArrayList<Int>(last / step + 2)
        var p = 0
        while (p < last) {
            out += p
            p += step
        }
        out += last
        return out.toIntArray()
    }

    /** [tile] of [img] into [into], row by row (no per-pixel work beyond the copy). */
    private fun cut(img: ArgbImage, tile: Box, w: Int, h: Int, into: IntArray) {
        val left = tile.left.toInt()
        val top = tile.top.toInt()
        for (y in 0 until h) {
            System.arraycopy(img.pixels, (top + y) * img.width + left, into, y * w, w)
        }
    }

    /** Whether a tile edge inside the frame cut [box] (a box at the frame border is not cut). */
    private fun clipped(tile: Box, box: Box, frameWidth: Int, frameHeight: Int): Boolean =
        (tile.left > 0f && box.left <= 1f) ||
            (tile.top > 0f && box.top <= 1f) ||
            (tile.right < frameWidth && box.right >= tile.width - 1f) ||
            (tile.bottom < frameHeight && box.bottom >= tile.height - 1f)
}
