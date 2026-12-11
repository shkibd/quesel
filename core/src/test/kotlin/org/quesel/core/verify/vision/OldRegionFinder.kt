package org.quesel.core.verify.vision

import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The pre-3.4 `RegionFinder` (commit d72b8c2), copied unchanged for comparison. */
/**
 * Finds the visually distinct rectangle around a tap without a model: the card, image or panel
 * whose long straight edges enclose the finger. A cheap projection of horizontal and vertical
 * colour gradients (sampled, never per pixel objects) finds the nearest strong line on each side
 * of the tap; a box is returned only when all four sides are straight and long enough to be a
 * real surface rather than text or texture.
 *
 * This is the fallback for objects the COCO detector does not know, and the "region" half of
 * smart selection (a product tile, a picture in a feed) when the accessibility tree has nothing.
 */
object OldRegionFinder {

    fun find(img: ArgbImage, tapX: Float, tapY: Float, maxSide: Int = min(img.width, img.height)): Box? {
        val w = img.width; val h = img.height
        val side = minOf(maxSide, w, h)
        if (side < 64) return null
        val x0 = (tapX - side / 2f).coerceIn(0f, (w - side).toFloat()).toInt()
        val y0 = (tapY - side / 2f).coerceIn(0f, (h - side).toFloat()).toInt()
        val rw = minOf(side, w - x0); val rh = minOf(side, h - y0)
        val tx = (tapX - x0).toInt(); val ty = (tapY - y0).toInt()

        val colStep = max(1, rw / 220)
        val rowStep = max(1, rh / 160)
        val vp = FloatArray(rw)          // vertical edge strength at each x
        val vf = FloatArray(rw)          // fraction of sampled rows where it is an edge
        var vMax = 0f
        for (x in 2 until rw - 2) {
            var sum = 0f; var n = 0; var strong = 0
            var y = 2
            while (y < rh - 2) {
                val g = abs(lum(img, x0 + x + 1, y0 + y) - lum(img, x0 + x - 1, y0 + y))
                sum += g; n++; if (g > EDGE) strong++
                y += rowStep
            }
            if (n > 0) { vp[x] = sum / n; vf[x] = strong.toFloat() / n; vMax = max(vMax, vp[x]) }
        }
        val hp = FloatArray(rh)          // horizontal edge strength at each y
        val hf = FloatArray(rh)
        var hMax = 0f
        for (y in 2 until rh - 2) {
            var sum = 0f; var n = 0; var strong = 0
            var x = 2
            while (x < rw - 2) {
                val g = abs(lum(img, x0 + x, y0 + y + 1) - lum(img, x0 + x, y0 + y - 1))
                sum += g; n++; if (g > EDGE) strong++
                x += colStep
            }
            if (n > 0) { hp[y] = sum / n; hf[y] = strong.toFloat() / n; hMax = max(hMax, hp[y]) }
        }

        smooth(vp); smooth(vf); smooth(hp); smooth(hf)
        val vThr = max(9f, vMax * 0.30f); val hThr = max(9f, hMax * 0.30f)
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
        val copy = a.copyOf()
        for (i in 1 until a.size - 1) a[i] = (copy[i - 1] + 2 * copy[i] + copy[i + 1]) / 4
    }

    private fun lum(img: ArgbImage, x: Int, y: Int): Float {
        val p = img.pixels[y * img.width + x]
        return ((p ushr 16 and 0xFF) * 0.299f + (p ushr 8 and 0xFF) * 0.587f + (p and 0xFF) * 0.114f)
    }

    private const val EDGE = 14f
}
