package org.quesel.ml

import android.graphics.Bitmap
import android.graphics.Rect
import org.quesel.core.ocr.ArgbImage

/** Software ARGB pixels of (a region of) a possibly hardware-backed bitmap. */
fun Bitmap.argb(region: Rect? = null): ArgbImage {
    val r = region ?: Rect(0, 0, width, height)
    if (config != Bitmap.Config.HARDWARE) {
        // getPixels reads the region straight out of the bitmap: the old path built up to three
        // intermediate bitmaps first. Same ints, the pixels of the region.
        val px = IntArray(r.width() * r.height())
        getPixels(px, 0, r.width(), r.left, r.top, r.width(), r.height())
        return ArgbImage(r.width(), r.height(), px)
    }
    // A hardware bitmap cannot be read directly: one software copy of the region, then its pixels.
    val sub = if (r.width() == width && r.height() == height) this else Bitmap.createBitmap(this, r.left, r.top, r.width(), r.height())
    val sw = sub.copy(Bitmap.Config.ARGB_8888, false)
    if (sub !== this) sub.recycle()
    try {
        val px = IntArray(sw.width * sw.height)
        sw.getPixels(px, 0, sw.width, 0, 0, sw.width, sw.height)
        return ArgbImage(sw.width, sw.height, px)
    } finally { sw.recycle() }
}
