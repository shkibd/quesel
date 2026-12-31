package org.quesel.core.queselocr

import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.quesel.core.geom.Weights
import org.quesel.core.geom.bilinear
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.RightToLeft
import org.quesel.core.ocr.TextLine
import org.quesel.core.settings.OcrSpeed

/**
 * Pure translation between the Quesel OCR engine's results and the app's OCR contract: the speed
 * setting maps to a profile file, the caller's `maxSide` bounds the image and quads scale back
 * to its pixel space, and lines become [TextLine]s with character centres taken from the
 * engine's word boxes. Holds no engine state, so the seam logic is testable on the host.
 */
object QueselOcrBridge {
    /** Model directories the engine always requires (HANDOFF section 5). */
    val REQUIRED_MODEL_DIRS: List<String> = listOf(
        "v6_tiny_det_fg", "v6_tiny_rec_fg", "script_cls_v5", "script_cls_v6",
    )

    /** Just over the engine's own limits for small pictures: `det_max_aspect` (1.6), and the `--small-max-aspect` (1.8) of the other profiles. */
    private fun screenAspect(speed: OcrSpeed) = if (speed == OcrSpeed.FAST) 1.62 else 1.82
    /** The profiles' `--long-cap`. */
    private const val LONG_CAP = 960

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

    /**
     * The size to pad a part of a screen to, so that the engine looks for its lines at the size it
     * has. Anything squarer than [screenAspect] is a photo to the engine, whose short side it
     * enlarges to 960 px: up to six times the pixels, for the same words on a screen.
     */
    fun asScreen(width: Int, height: Int, speed: OcrSpeed): Pair<Int, Int> {
        val long = ceil(min(width, height) * screenAspect(speed)).toInt()
        // A longer page is made smaller, which costs more words than enlarging it costs time.
        if (long <= max(width, height) || long > LONG_CAP) return width to height
        return if (width >= height) long to height else width to long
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
     * boxes before recognition, while Quesel OCR reads the whole image in one native call that has
     * usually begun before the app's text arrives, so the predicate filters its lines afterwards.
     */
    fun convert(result: QueselOcrResult, scale: Scaled, skip: ((Quad) -> Boolean)? = null): List<TextLine> {
        val out = ArrayList<TextLine>(result.lines.size)
        for (line in result.lines) {
            val along = readingQuad(line)
            val quad = scaleQuad(along, scale.toSourceX, scale.toSourceY)
            if (skip != null && skip(quad)) continue
            out.add(TextLine(line.text, quad, line.confidence, charPositions(line, along)))
        }
        return out
    }

    /**
     * The line's box with its corners starting where the text starts. The engine's line boxes start
     * at the top left of the page whichever way the text runs; its word boxes follow the text, so
     * they tell a line that runs down, up or upside down.
     */
    fun readingQuad(line: QueselOcrLine): Quad {
        var dx = 0f; var dy = 0f
        for (w in line.words) with(w.quad) { dx += xs[1] - xs[0] + xs[2] - xs[3]; dy += ys[1] - ys[0] + ys[2] - ys[3] }
        if (dx == 0f && dy == 0f) return line.quad
        val quarters = Math.floorMod(((atan2(dy, dx) - line.quad.angle()) / (Math.PI / 2)).roundToInt(), 4)
        if (quarters == 0) return line.quad
        return Quad(FloatArray(4) { line.quad.xs[(it + quarters) % 4] }, FloatArray(4) { line.quad.ys[(it + quarters) % 4] })
    }

    /**
     * Character centres as fractions of the line length, filled from the engine's word boxes so
     * the overlay's word selection (`OcrTextWords`) sees word-sized boxes.
     * Spaces next to a word take that word's edge; a line without matching words falls back to
     * an even distribution.
     */
    fun charPositions(line: QueselOcrLine, quad: Quad): FloatArray {
        val text = line.text
        if (text.isEmpty()) return FloatArray(0)
        val rtl = RightToLeft.line(text)
        val pos = FloatArray(text.length) { (it + 0.5f) / text.length }
        if (rtl) pos.reverse()
        if (line.words.isEmpty()) return pos
        // Measured along the text: across the page, the words of a slanted line overlap.
        val slant = quad.turned()?.angle ?: 0f
        val b = quad.boundsIn(slant)
        val left = b[0]
        val width = b[2] - b[0]
        if (width <= 0f) return pos
        // The words come from left to right as on the picture; the first word of a Hebrew or Arabic text is the last one there.
        var search = 0
        for (word in if (rtl) line.words.asReversed() else line.words) {
            if (word.text.isEmpty()) continue
            // The words of a foreign phrase keep their own order: each is looked for from the last Hebrew or Arabic one.
            val at = text.indexOf(word.text, search)
            if (at < 0) continue
            val len = word.text.length
            val back = rtl && word.text.any(RightToLeft::letter)
            if (!rtl || back) search = at + len
            val w = word.quad.boundsIn(slant)
            val a = ((w[0] - left) / width).coerceIn(0f, 1f)
            val c = ((w[2] - left) / width).coerceIn(0f, 1f)
            val lo = min(a, c)
            val hi = max(a, c)
            for (k in 0 until len) pos[at + k] = if (back) hi - (k + 0.5f) / len * (hi - lo) else lo + (k + 0.5f) / len * (hi - lo)
            if (rtl) continue
            // Put a shared space halfway between the adjacent word boxes.
            if (at > 0 && text[at - 1] == ' ') pos[at - 1] = (pos[at - 1] + lo) / 2f
            if (search < text.length && text[search] == ' ') pos[search] = hi
        }
        if (rtl) for (k in 1 until text.lastIndex) if (text[k] == ' ') pos[k] = (pos[k - 1] + pos[k + 1]) / 2f
        return pos
    }
}
