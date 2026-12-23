package org.quesel.ui.lens

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.withRotation
import org.quesel.ui.LensView

/**
 * A selectable word on the canvas: its rounded wash, its share of the clip and the corners the
 * handles hang from, turned with the text when its line is slanted. [d] is the display density.
 */
internal class WordShape(private val d: Float) {
    private val rect = RectF()
    private val corners = FloatArray(8)

    fun draw(c: Canvas, w: LensView.Word, m: Matrix, paint: Paint) {
        val t = w.turned
        if (t == null) {
            m.mapRect(rect, w.rect)
            c.drawRoundRect(rect, 4 * d, 4 * d, paint)
            return
        }
        // The frame is only scaled and moved on its way to the view, so the angle stays.
        corners[0] = t.cx; corners[1] = t.cy
        m.mapPoints(corners, 0, corners, 0, 1)
        val x = corners[0]; val y = corners[1]
        val halfW = m.mapRadius(t.width / 2); val halfH = m.mapRadius(t.height / 2)
        rect.set(x - halfW, y - halfH, x + halfW, y + halfH)
        c.withRotation(Math.toDegrees(t.angle.toDouble()).toFloat(), x, y) { drawRoundRect(rect, 4 * d, 4 * d, paint) }
    }

    fun addTo(path: Path, w: LensView.Word, m: Matrix) {
        val t = w.turned
        if (t == null) {
            m.mapRect(rect, w.rect)
            path.addRect(rect.left, rect.top, rect.right, rect.bottom, Path.Direction.CW)
            return
        }
        m.mapPoints(t.corners(corners))
        path.moveTo(corners[0], corners[1])
        for (i in 1 until 4) path.lineTo(corners[2 * i], corners[2 * i + 1])
        path.close()
    }

    /** The view position of the bottom corner where the word starts, or ends, into [out]. */
    fun bottomCorner(w: LensView.Word, m: Matrix, start: Boolean, out: FloatArray) {
        val t = w.turned
        if (t == null) { out[0] = if (start) w.rect.left else w.rect.right; out[1] = w.rect.bottom }
        else { t.corners(corners); val i = if (start) 6 else 4; out[0] = corners[i]; out[1] = corners[i + 1] }
        m.mapPoints(out)
    }
}
