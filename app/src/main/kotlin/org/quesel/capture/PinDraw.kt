package org.quesel.capture

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.min

/** The rounded corner radius shared by the pin window and its reveal animation. */
internal fun pinRadius(rect: RectF, density: Float) =
    min(12 * density, min(rect.width(), rect.height()) / 5f)

/**
 * Draws a pinned crop clipped to [rect] with its thin white border, letterboxed into the card
 * when the crop's aspect ratio differs from it. The reveal and the real pin call this, so the
 * hand-over at the end of the animation does not jump.
 */
internal fun drawPinCrop(
    c: Canvas,
    bitmap: Bitmap,
    rect: RectF,
    path: Path,
    radius: Float,
    paint: Paint,
    border: Paint,
    dest: RectF,
) {
    val scale = min(rect.width() / bitmap.width, rect.height() / bitmap.height)
    val w = bitmap.width * scale
    val h = bitmap.height * scale
    dest.set(rect.centerX() - w / 2f, rect.centerY() - h / 2f, rect.centerX() + w / 2f, rect.centerY() + h / 2f)
    path.reset()
    path.addRoundRect(rect, radius, radius, Path.Direction.CW)
    c.save(); c.clipPath(path); c.drawBitmap(bitmap, null, dest, paint); c.restore()
    c.drawRoundRect(rect, radius, radius, border)
}
