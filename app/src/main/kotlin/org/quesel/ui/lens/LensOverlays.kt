package org.quesel.ui.lens

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import org.quesel.ui.LensView
import org.quesel.ui.OverlayDraw

/** Draws the translated blocks over the frozen frame. */
internal object LensOverlays {
    private val tmp = RectF()

    fun draw(c: Canvas, overlays: List<LensView.Overlay>, m: Matrix, d: Float) {
        for (o in overlays) { m.mapRect(tmp, o.rect); OverlayDraw.draw(c, o, tmp, d) }
    }
}
