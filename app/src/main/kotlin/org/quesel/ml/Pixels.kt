package org.quesel.ml

import android.graphics.Bitmap
import android.graphics.Rect
import org.quesel.core.ocr.ArgbImage

/** Software ARGB pixels of (a region of) a possibly hardware-backed bitmap. */
fun Bitmap.argb(region: Rect? = null): ArgbImage {
    val r = region ?: Rect(0, 0, width, height)
    val sw = if (config == Bitmap.Config.HARDWARE || r.width() != width || r.height() != height) {
        val sub = if (r.width() == width && r.height() == height) this else Bitmap.createBitmap(this, r.left, r.top, r.width(), r.height())
        sub.copy(Bitmap.Config.ARGB_8888, false).also { if (sub !== this) sub.recycle() }
    } else this
    val px = IntArray(sw.width * sw.height)
    sw.getPixels(px, 0, sw.width, 0, 0, sw.width, sw.height)
    val img = ArgbImage(sw.width, sw.height, px)
    if (sw !== this) sw.recycle()
    return img
}
