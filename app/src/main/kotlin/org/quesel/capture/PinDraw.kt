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
 * Draws a pinned crop clipped to [rect] with its thin white border. The reveal and the real pin
 * call this, so the hand-over at the end of the animation does not jump.
 */
internal fun drawPinCrop(
    c: Canvas,
    bitmap: Bitmap,
    rect: RectF,
    path: Path,
    radius: Float,
    paint: Paint,
    border: Paint,
) {
    path.reset()
    path.addRoundRect(rect, radius, radius, Path.Direction.CW)
    c.save(); c.clipPath(path); c.drawBitmap(bitmap, null, rect, paint); c.restore()
    c.drawRoundRect(rect, radius, radius, border)
}
