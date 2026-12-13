package org.quesel.history

import android.graphics.Bitmap
import android.graphics.Rect
import org.quesel.runSafely

/**
 * A software copy of [frame]'s [rect], at most [side] px on the long side; null for a recycled,
 * already gone frame or a failed copy (no thumbnail then, the entry is still saved).
 */
internal fun historyThumbnail(frame: Bitmap, rect: Rect?, side: Int): Bitmap? = runSafely {
    if (frame.isRecycled) return@runSafely null
    val r = Rect(rect ?: Rect(0, 0, frame.width, frame.height))
    if (!r.intersect(0, 0, frame.width, frame.height)) return@runSafely null
    val scale = minOf(1f, side / maxOf(r.width(), r.height()).toFloat())
    val m = android.graphics.Matrix().apply { setScale(scale, scale) }
    // From a hardware frame this is a hardware bitmap: copy it to one the encoder can read.
    val cut = Bitmap.createBitmap(frame, r.left, r.top, r.width(), r.height(), m, true)
    when {
        cut === frame -> cut.copy(Bitmap.Config.ARGB_8888, false)
        cut.config == Bitmap.Config.HARDWARE -> cut.copy(Bitmap.Config.ARGB_8888, false).also { cut.recycle() }
        else -> cut
    }
}.getOrNull()
