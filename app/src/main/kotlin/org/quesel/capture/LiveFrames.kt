package org.quesel.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo
import org.quesel.core.geom.Box
import org.quesel.core.live.Luma
import org.quesel.core.live.Motion
import org.quesel.core.live.Sight
import org.quesel.core.live.Veil
import org.quesel.core.live.unveil
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.ImageBlock
import org.quesel.runSafely
import org.quesel.ui.LensView
import kotlin.math.roundToInt

/**
 * One picture of the screen for live translation, at the size it is read at. [bounds] is where it
 * is on the screen, [window] whether it shows one app's window alone, and ([dx], [dy]) moves
 * screen places into the overlay's view. [veils] were on the picture and are off the [sight];
 * they had been moved by [step] since the last one.
 */
internal class LiveFrame(val img: ArgbImage, val sight: Sight, val bounds: Rect, val window: Boolean, dx: Float, dy: Float, val at: Long,
                         val veils: List<Veil>, val step: Motion) {
    private val sx = bounds.width().toFloat() / img.width
    private val sy = bounds.height().toFloat() / img.height
    private val left = bounds.left + dx
    private val top = bounds.top + dy

    /** Places on the screen as places of [img], and back. */
    fun x(screen: Float) = (screen - bounds.left) / sx
    fun y(screen: Float) = (screen - bounds.top) / sy

    /**
     * [text], read in a picture of this size, on the overlay after its content moved by [m] (in
     * [Luma]'s pixels). Its look is made anew only when its size changes: a layout for every
     * frame of a scroll is what made the texts stutter.
     */
    fun item(text: LiveText, words: String, m: Motion, shown: android.graphics.RectF?): LiveLayer.Item {
        val look = text.placed?.takeIf { text.scaleX == m.scale * sx && text.scaleY == m.scale * sy } ?: run {
            val o = text.look
            val p = ImageBlock(o.rect.left, o.rect.top, o.rect.right, o.rect.bottom, o.lineH, o.pitch).place(0f, 0f, m.scale * sx, m.scale * sy)
            text.scaleX = m.scale * sx; text.scaleY = m.scale * sy
            LensView.Overlay(android.graphics.RectF(p.left, p.top, p.right, p.bottom), words, o.bg, o.fg, p.lineH, o.angle, p.pitch).also { text.placed = it }
        }
        return LiveLayer.Item(text, look, m.dx * Luma.SCALE * sx + left, m.dy * Luma.SCALE * sy + top, shown, m)
    }

    /** A place in [Luma]'s pixels on the overlay. */
    fun place(b: Box) = android.graphics.RectF(b.left * Luma.SCALE * sx + left, b.top * Luma.SCALE * sy + top,
        b.right * Luma.SCALE * sx + left, b.bottom * Luma.SCALE * sy + top)
}

/** What of a picture is not the screen but Quesel's: the translations on it, and its own controls ([covers], on the screen). */
internal class LiveVeils(val drawn: List<LiveLayer.Drawn>, val covers: List<Rect>)

/** Where Quesel's own controls are on the screen: the pill, the bubble, pins, the strips. What only draws covers all of it. */
internal fun EdgeService.ownWindows(): List<Rect> {
    val all = runSafely { windows }.getOrNull().orEmpty() // the service is disconnecting: its windows go too
    val display = wm.maximumWindowMetrics.bounds
    return all.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.map { w -> Rect().also(w::getBoundsInScreen) }
        .filter { it.width() < display.width() || it.height() < display.height() / 2 }.also { all.forEach(::recycle) }
}

/** Turns screenshots into [LiveFrame]s; one task at a time uses it. The large buffers are used again. */
internal class LiveFrames {
    private var scaled: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val canvas = Canvas()
    /** Pixels of frames nobody reads any more. */
    private val spare = ArrayList<IntArray>(2)

    /** [bmp] is recycled here. Null when it cannot be read; the next shot may work. [skipTop]: rows of the screen that are never news (the status bar's clock). */
    fun of(bmp: Bitmap, bounds: Rect, window: Boolean, dx: Float, dy: Float, skipTop: Int, at: Long, veils: LiveVeils?): LiveFrame? = runSafely {
        val sw = if (bmp.config == Bitmap.Config.HARDWARE) bmp.copy(Bitmap.Config.ARGB_8888, false).also { bmp.recycle() } else bmp
        val img = try { pixels(sw) } finally { sw.recycle() }
        val luma = Luma.of(img)
        val rows = (skipTop.toLong() * luma.height / bounds.height()).toInt().coerceIn(0, luma.height)
        luma.px.fill(0, 0, rows * luma.width)
        val off = veils?.let { lifted(it, img, luma, bounds, dx, dy) }.orEmpty()
        val went = veils?.drawn?.firstOrNull { it.movedX != 0f || it.movedY != 0f }
        LiveFrame(img, Sight(luma), bounds, window, dx, dy, at, off,
            if (went == null) Motion.STILL else Motion(1f, went.movedX * luma.width / bounds.width(), went.movedY * luma.height / bounds.height()))
    }.onFailure { logged("live frame") { throw it } }.getOrNull()

    /** Takes [veils] off [luma]; the controls also leave [img], so nobody reads their words. */
    private fun lifted(veils: LiveVeils, img: ArgbImage, luma: Luma, bounds: Rect, dx: Float, dy: Float): List<Veil> {
        val sx = bounds.width().toFloat() / luma.width; val sy = bounds.height().toFloat() / luma.height
        fun box(l: Float, t: Float, r: Float, b: Float) = Box((l - bounds.left) / sx, (t - bounds.top) / sy, (r - bounds.left) / sx, (b - bounds.top) / sy)
        val out = veils.drawn.map { d ->
            Veil(d.rect.run { box(left - dx, top - dy, right - dx, bottom - dy) }, d.item.text.page, d.item.motion.then(Motion(1f, d.movedX / sx, d.movedY / sy)))
        } + veils.covers.map { c ->
            for (y in ((c.top - bounds.top) / sy * Luma.SCALE).toInt().coerceIn(0, img.height) until ((c.bottom - bounds.top) / sy * Luma.SCALE).roundToInt().coerceIn(0, img.height)) {
                val from = ((c.left - bounds.left) / sx * Luma.SCALE).toInt().coerceIn(0, img.width); val to = ((c.right - bounds.left) / sx * Luma.SCALE).roundToInt().coerceIn(from, img.width)
                img.pixels.fill(img.pixels[y * img.width + maxOf(0, from - 1)], y * img.width + from, y * img.width + to)
            }
            Veil(box(c.left.toFloat(), c.top.toFloat(), c.right.toFloat(), c.bottom.toFloat()), null, Motion.STILL)
        }
        luma.unveil(out)
        return out
    }

    private fun pixels(sw: Bitmap): ArgbImage {
        val f = minOf(1f, MAX_SIDE / maxOf(sw.width, sw.height).toFloat())
        val from = if (f >= 1f) sw else {
            val w = (sw.width * f).roundToInt().coerceAtLeast(1); val h = (sw.height * f).roundToInt().coerceAtLeast(1)
            val b = scaled?.takeIf { it.width == w && it.height == h }
                ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { scaled?.recycle(); scaled = it }
            canvas.setBitmap(b); canvas.drawBitmap(sw, null, Rect(0, 0, w, h), paint); b
        }
        val w = from.width; val h = from.height
        val px = synchronized(spare) { spare.indexOfFirst { it.size == w * h }.takeIf { it >= 0 }?.let(spare::removeAt) } ?: IntArray(w * h)
        from.getPixels(px, 0, w, 0, 0, w, h)
        return ArgbImage(w, h, px)
    }

    /** Nobody reads [frame]'s picture any more. */
    fun done(frame: LiveFrame) = synchronized(spare) { if (spare.size < 2) spare += frame.img.pixels }

    fun release() { scaled?.recycle(); scaled = null; canvas.setBitmap(null); synchronized(spare) { spare.clear() } }

    private companion object {
        /** Texts are read at this size at most; places are scaled back to the screen's. */
        const val MAX_SIDE = 1280f
    }
}
