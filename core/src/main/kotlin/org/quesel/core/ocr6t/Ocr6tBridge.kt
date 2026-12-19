package org.quesel.core.ocr6t

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.quesel.core.geom.Weights
import org.quesel.core.geom.bilinear
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import org.quesel.core.settings.OcrSpeed

/**
 * Pure translation between the ocr6t engine's results and the app's OCR contract: the speed
 * setting maps to a profile file, the caller's `maxSide` bounds the image and quads scale back
 * to its pixel space, and lines become [TextLine]s with character centres taken from the
 * engine's word boxes. Holds no engine state, so the seam logic is testable on the host.
 */
object Ocr6tBridge {
    /** Model directories the engine always requires (HANDOFF section 5). */
    val REQUIRED_MODEL_DIRS: List<String> = listOf(
        "v6_tiny_det_fg", "v6_tiny_rec_fg", "script_cls_v2", "script_cls_v4",
    )

    /** OCR speed to profile name: FAST=fast, BALANCED=best, ACCURATE=accurate. */
    fun profileFor(speed: OcrSpeed): String = when (speed) {
        OcrSpeed.FAST -> "fast"
        OcrSpeed.BALANCED -> "best"
        OcrSpeed.ACCURATE -> "accurate"
    }

    /** Profile file relative to the model root. */
    fun profilePath(speed: OcrSpeed): String = "profiles/${profileFor(speed)}.txt"

    /**
     * The image size to hand the engine and the factors that map its quads back to the source.
     * When the source fits [maxSide] it is passed unchanged.
     */
    class Scaled(val width: Int, val height: Int, val toSourceX: Float, val toSourceY: Float)

    fun scaled(width: Int, height: Int, maxSide: Int): Scaled {
        require(width > 0 && height > 0) { "image dimensions must be positive" }
        require(maxSide > 0) { "maxSide must be positive" }
        val longest = max(width, height)
        if (longest <= maxSide) return Scaled(width, height, 1f, 1f)
        val factor = maxSide.toDouble() / longest
        val w = max(1, (width * factor).roundToInt())
        val h = max(1, (height * factor).roundToInt())
        return Scaled(w, h, width.toFloat() / w, height.toFloat() / h)
    }

    /** Bilinear resize to [target]'s size; returns [img] itself when no scaling is needed. */
    fun scaleImage(img: ArgbImage, target: Scaled): ArgbImage {
        if (target.width == img.width && target.height == img.height) return img
        val dstW = target.width
        val dstH = target.height
        val srcW = img.width
        val srcPixels = img.pixels
        val out = IntArray(dstW * dstH)
        val x = Weights(srcW, dstW)
        val y = Weights(img.height, dstH)
        var o = 0
        for (row in 0 until dstH) {
            val row0 = y.low[row] * srcW
            val row1 = y.high[row] * srcW
            val fy = y.weight[row]
            for (col in 0 until dstW) {
                val p00 = srcPixels[row0 + x.low[col]]
                val p10 = srcPixels[row0 + x.high[col]]
                val p01 = srcPixels[row1 + x.low[col]]
                val p11 = srcPixels[row1 + x.high[col]]
                val fx = x.weight[col]
                val a = channel(bilinear(p00, p10, p01, p11, 24, fx, fy))
                val r = channel(bilinear(p00, p10, p01, p11, 16, fx, fy))
                val g = channel(bilinear(p00, p10, p01, p11, 8, fx, fy))
                val b = channel(bilinear(p00, p10, p01, p11, 0, fx, fy))
                out[o++] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return ArgbImage(dstW, dstH, out)
    }

    private fun channel(v: Float): Int = v.roundToInt().coerceIn(0, 255)

    /** [q] moved from the engine's image pixels back into the caller's pixel space. */
    fun scaleQuad(q: Quad, sx: Float, sy: Float): Quad {
        if (sx == 1f && sy == 1f) return Quad(q.xs.copyOf(), q.ys.copyOf())
        val xs = FloatArray(4) { q.xs[it] * sx }
        val ys = FloatArray(4) { q.ys[it] * sy }
        return Quad(xs, ys)
    }

    /**
     * Converts an engine result to the app's line type in the caller's coordinates. [skip] is
     * the overlay's "the app already has this text" rule: the Classic pipeline drops detected
     * boxes before recognition, while ocr6t reads the whole image in one native call and cannot
     * skip boxes beforehand, so the same predicate filters its converted lines afterwards.
     */
    fun convert(result: Ocr6tResult, scale: Scaled, skip: ((Quad) -> Boolean)? = null): List<TextLine> {
        val out = ArrayList<TextLine>(result.lines.size)
        for (line in result.lines) {
            val quad = scaleQuad(line.quad, scale.toSourceX, scale.toSourceY)
            if (skip != null && skip(quad)) continue
            out.add(TextLine(line.text, quad, line.confidence, charPositions(line, line.quad)))
        }
        return out
    }

    /**
     * Character centres as fractions of the line length, filled from the engine's word boxes so
     * the overlay's word selection (`OcrTextWords` / `textWordsOf`) sees word-sized boxes.
     * Spaces next to a word take that word's edge; a line without matching words falls back to
     * an even distribution.
     */
    fun charPositions(line: Ocr6tLine, quad: Quad): FloatArray {
        val text = line.text
        if (text.isEmpty()) return FloatArray(0)
        val pos = FloatArray(text.length)
        for (i in text.indices) pos[i] = (i + 0.5f) / text.length
        if (line.words.isEmpty()) return pos
        val b = quad.bounds()
        val left = b[0]
        val width = b[2] - b[0]
        if (width <= 0f) return pos
        var search = 0
        for (word in line.words) {
            if (word.text.isEmpty()) continue
            val at = text.indexOf(word.text, search)
            if (at < 0) continue
            val wb = word.quad.bounds()
            val a = ((wb[0] - left) / width).coerceIn(0f, 1f)
            val c = ((wb[2] - left) / width).coerceIn(0f, 1f)
            val lo = min(a, c)
            val hi = max(a, c)
            val len = word.text.length
            for (k in 0 until len) pos[at + k] = lo + (k + 0.5f) / len * (hi - lo)
            // Adjacent words share the space character between them: place it midway through
            // the word gap so the derivation keeps both word boxes separated.
            if (at > 0 && text[at - 1] == ' ') pos[at - 1] = (pos[at - 1] + lo) / 2f
            if (at + len < text.length && text[at + len] == ' ') pos[at + len] = hi
            search = at + len
        }
        return pos
    }
}
