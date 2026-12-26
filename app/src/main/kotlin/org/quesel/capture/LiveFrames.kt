package org.quesel.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import org.quesel.core.live.Luma
import org.quesel.core.live.Motion
import org.quesel.core.live.Sight
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.ImageBlock
import org.quesel.runSafely
import org.quesel.ui.LensView
import kotlin.math.roundToInt

/**
 * One picture of the screen for live translation, at the size it is read at. [bounds] is where it
 * is on the screen, [window] whether it shows one app's window alone, and ([dx], [dy]) moves
 * screen places into the overlay's view.
 */
internal class LiveFrame(val img: ArgbImage, val sight: Sight, val bounds: Rect, val window: Boolean, dx: Float, dy: Float, val at: Long) {
    private val sx = bounds.width().toFloat() / img.width
    private val sy = bounds.height().toFloat() / img.height
    private val left = bounds.left + dx
    private val top = bounds.top + dy

    /** Places on the screen as places of [img], and back. */
    fun x(screen: Float) = (screen - bounds.left) / sx
    fun y(screen: Float) = (screen - bounds.top) / sy

    /** [o], in the pixels of the picture it was read in, on the overlay after the content moved by [m] (in [Luma]'s pixels). */
    fun place(o: LensView.Overlay, text: String, m: Motion): LensView.Overlay {
        val p = ImageBlock(o.rect.left, o.rect.top, o.rect.right, o.rect.bottom, o.lineH, o.pitch)
            .place(m.dx * Luma.SCALE * sx + left, m.dy * Luma.SCALE * sy + top, m.scale * sx, m.scale * sy)
        return LensView.Overlay(android.graphics.RectF(p.left, p.top, p.right, p.bottom), text, o.bg, o.fg, p.lineH, o.angle, p.pitch)
    }

    /** A place in [Luma]'s pixels on the overlay. */
    fun place(b: org.quesel.core.geom.Box) = android.graphics.RectF(b.left * Luma.SCALE * sx + left, b.top * Luma.SCALE * sy + top,
        b.right * Luma.SCALE * sx + left, b.bottom * Luma.SCALE * sy + top)
}

/** Turns screenshots into [LiveFrame]s; one task at a time uses it. The large buffers are used again. */
internal class LiveFrames {
    private var scaled: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val canvas = Canvas()
    /** Pixels of frames nobody reads any more. */
    private val spare = ArrayList<IntArray>(2)

    /** [bmp] is recycled here. Null when it cannot be read; the next shot may work. [skipTop]: rows of the screen that are never news (the status bar's clock). */
    fun of(bmp: Bitmap, bounds: Rect, window: Boolean, dx: Float, dy: Float, skipTop: Int, at: Long): LiveFrame? = runSafely {
        val sw = if (bmp.config == Bitmap.Config.HARDWARE) bmp.copy(Bitmap.Config.ARGB_8888, false).also { bmp.recycle() } else bmp
        val img = try { pixels(sw) } finally { sw.recycle() }
        val luma = Luma.of(img)
        val rows = (skipTop.toLong() * luma.height / bounds.height()).toInt().coerceIn(0, luma.height)
        luma.px.fill(0, 0, rows * luma.width)
        LiveFrame(img, Sight(luma), bounds, window, dx, dy, at)
    }.onFailure { logged("live frame") { throw it } }.getOrNull()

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
