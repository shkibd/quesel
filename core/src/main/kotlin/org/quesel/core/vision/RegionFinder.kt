package org.quesel.core.vision

import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import kotlin.math.max
import kotlin.math.min

/**
 * Finds the visually distinct rectangle around a tap without a model: the card, image or panel
 * whose long straight edges enclose the finger. A cheap projection of horizontal and vertical
 * colour gradients (sampled, never per pixel objects) finds the nearest strong line on each side
 * of the tap; a box is returned only when all four sides are straight and long enough to be a
 * real surface rather than text or texture.
 *
 * This is the fallback where the outline network finds no object or is not installed, and the
 * "region" half of smart selection (a product tile, a picture in a feed) when the accessibility
 * tree has nothing.
 */
object RegionFinder {

    fun find(img: ArgbImage, tapX: Float, tapY: Float, maxSide: Int = min(img.width, img.height)): Box? {
        val w = img.width
        val h = img.height
        val side = minOf(maxSide, w, h)
        if (side < 64) return null
        val x0 = (tapX - side / 2f).coerceIn(0f, (w - side).toFloat()).toInt()
        val y0 = (tapY - side / 2f).coerceIn(0f, (h - side).toFloat()).toInt()
        val rw = minOf(side, w - x0)
        val rh = minOf(side, h - y0)
        val tx = (tapX - x0).toInt()
        val ty = (tapY - y0).toInt()

        val colStep = max(1, rw / 220)
        val rowStep = max(1, rh / 160)
        val vp = FloatArray(rw)          // vertical edge strength at each x
        val vf = FloatArray(rw)          // fraction of sampled rows where it is an edge
        val vMax = RegionGradients.vertical(img, x0, y0, rw, rh, rowStep, vp, vf)
        val hp = FloatArray(rh)          // horizontal edge strength at each y
        val hf = FloatArray(rh)
        val hMax = RegionGradients.horizontal(img, x0, y0, rw, rh, colStep, hp, hf)

        smooth(vp)
        smooth(vf)
        smooth(hp)
        smooth(hf)
        val vThr = max(9f, vMax * 0.30f)
        val hThr = max(9f, hMax * 0.30f)
        val left = line(vp, vf, tx - 2, 2, vThr, -1) ?: return null
        val right = line(vp, vf, tx + 2, rw - 2, vThr, 1) ?: return null
        val top = line(hp, hf, ty - 2, 2, hThr, -1) ?: return null
        val bottom = line(hp, hf, ty + 2, rh - 2, hThr, 1) ?: return null
        val box = Box(x0 + left.toFloat(), y0 + top.toFloat(), x0 + right.toFloat(), y0 + bottom.toFloat())
        val minSide = max(72f, min(w, h) * 0.06f)
        if (box.width < minSide || box.height < minSide) return null
        if (!box.contains(tapX, tapY)) return null
        // All four lines must be real edges, not one strong border and three weak ones.
        val score = (vp[left] / vThr).coerceAtMost(2f) + (vp[right] / vThr).coerceAtMost(2f) +
            (hp[top] / hThr).coerceAtMost(2f) + (hp[bottom] / hThr).coerceAtMost(2f)
        if (score < 3.2f) return null
        return box
    }

    /** Nearest line from [from] towards [to] whose strength and coverage pass the thresholds. */
    private fun line(profile: FloatArray, frac: FloatArray, from: Int, to: Int, threshold: Float, step: Int): Int? {
        var i = from
        while (if (step > 0) i <= to else i >= to) {
            if (profile[i] >= threshold && frac[i] >= 0.45f) return i
            i += step
        }
        return null
    }

    private fun smooth(a: FloatArray) {
        if (a.size < 5) return
        // Rolling read of the original values: a copy of the array is not needed.
        var previous = a[0]
        var current = a[1]
        for (i in 1 until a.size - 1) {
            val next = a[i + 1]
            a[i] = (previous + 2 * current + next) / 4
            previous = current
            current = next
        }
    }
}
