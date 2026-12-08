package org.quesel.ui

import android.graphics.RectF
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.TextBlock
import org.quesel.core.ocr.TextLine

/** Text and placement shared by the overlay's Translate mode and live screen translation. */
object OverlayStyle {
    /** Joins wrapped lines into one sentence stream so the translator sees whole sentences. */
    fun paragraph(lines: List<TextLine>): String {
        val sb = StringBuilder()
        for (l in lines) {
            val t = l.text.trim()
            if (sb.isEmpty()) { sb.append(t); continue }
            if (sb.endsWith("-") && t.firstOrNull()?.isLowerCase() == true) sb.setLength(sb.length - 1) else sb.append(' ')
            sb.append(t)
        }
        return sb.toString()
    }

    /**
     * Covers a text block with its translation in colours sampled from just outside the block.
     * A slanted block gets a rectangle turned to its angle, so it covers its own text and not
     * its neighbours'.
     */
    fun overlayFor(img: ArgbImage, block: TextBlock, text: String): LensView.Overlay {
        val box = block.box()
        val lineH = block.lines.map { it.quad.height() }.sorted()[block.lines.size / 2]
        val c = kotlin.math.cos(box.angle); val s = kotlin.math.sin(box.angle)
        val samples = ArrayList<Int>()
        // A point (u, v) of the block's own frame, relative to its centre, read from the image.
        fun sample(u: Float, v: Float) {
            val x = (box.cx + u * c - v * s).toInt().coerceIn(0, img.width - 1)
            val y = (box.cy + u * s + v * c).toInt().coerceIn(0, img.height - 1)
            samples += img.pixels[y * img.width + x]
        }
        val hw = box.width / 2 + 2; val hh = box.height / 2 + 2
        for (k in 0..24) { val u = -hw + 2 * hw * k / 24; sample(u, -hh); sample(u, hh) }
        for (k in 0..8) { val v = -hh + 2 * hh * k / 8; sample(-hw, v); sample(hw, v) }
        fun med(sh: Int) = samples.map { (it shr sh) and 0xff }.sorted()[samples.size / 2]
        val rr = med(16); val gg = med(8); val bb = med(0)
        val bg = (0xff shl 24) or (rr shl 16) or (gg shl 8) or bb
        val lum = (0.299 * rr + 0.587 * gg + 0.114 * bb) / 255
        val rect = RectF(box.cx - box.width / 2, box.cy - box.height / 2, box.cx + box.width / 2, box.cy + box.height / 2)
        return LensView.Overlay(rect, text, bg, if (lum > 0.55) 0xFF141414.toInt() else 0xFFF5F5F5.toInt(), lineH,
            Math.toDegrees(box.angle.toDouble()).toFloat())
    }
}
