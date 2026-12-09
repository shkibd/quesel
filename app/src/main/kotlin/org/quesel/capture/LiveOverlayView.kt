package org.quesel.capture

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.view.View
import org.quesel.ui.LensView
import org.quesel.ui.OverlayDraw

/**
 * A transparent, non-touchable layer that draws translated text over the live screen. The
 * blocks are already in screen pixels (live translation scales them from the screenshot), so
 * this view needs no frame and no touch handling; the app underneath keeps all its input.
 */
class LiveOverlayView(c: Context) : View(c) {
    var blocks: List<LensView.Overlay> = emptyList()
        set(v) { field = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val r = RectF()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        for (o in blocks) { r.set(o.rect); OverlayDraw.draw(canvas, o, r, d) }
    }
}
