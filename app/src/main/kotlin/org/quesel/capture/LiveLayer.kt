package org.quesel.capture

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import org.quesel.ui.LensView
import org.quesel.ui.OverlayDraw

/**
 * A transparent, non-touchable layer that draws translated text over the live screen. The
 * texts are already in screen pixels (live translation scales them from the screenshot), so
 * this view needs no frame and no touch handling; the app underneath keeps all its input.
 */
class LiveLayer(c: Context) : View(c) {
    /** One text; only what is inside [shown] is drawn. */
    class Item(val overlay: LensView.Overlay, val shown: RectF?)

    private var items: List<Item> = emptyList()
    /** The content of this area went on by ([x], [y]) since the texts were placed. */
    private var area: RectF? = null
    private var x = 0f; private var y = 0f
    private var fromX = 0f; private var fromY = 0f
    private var movedAt = 0L

    /** The content of the area is moving, or nobody knows where it went: nothing is drawn over it. */
    var away = false
        set(v) { if (field == v) return; field = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val r = RectF()

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show(v: List<Item>, area: RectF?, x: Float, y: Float) {
        if (v.isEmpty() && items.isEmpty()) return
        items = v; this.area = area
        this.x = x; this.y = y; fromX = x; fromY = y
        invalidate()
    }

    /** Slides what is over [area] to where its content is now. */
    fun move(area: RectF, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis(); val t = part(now)
        fromX += (this.x - fromX) * t; fromY += (this.y - fromY) * t
        this.area = area; this.x = x; this.y = y; movedAt = now
        invalidate()
    }

    private fun part(now: Long) = ((now - movedAt) / SLIDE_MS).coerceIn(0f, 1f)

    override fun onDraw(canvas: Canvas) {
        val t = part(SystemClock.uptimeMillis())
        for (i in items) {
            r.set(i.overlay.rect)
            val within = area?.takeIf { it.contains(r.centerX(), r.centerY()) }
            if (within != null && away) continue
            canvas.save()
            if (within != null) { canvas.clipRect(within); canvas.translate(fromX + (x - fromX) * t, fromY + (y - fromY) * t) }
            i.shown?.let(canvas::clipRect)
            OverlayDraw.draw(canvas, i.overlay, r, d)
            canvas.restore()
        }
        if (t < 1f && (x != fromX || y != fromY)) postInvalidateOnAnimation()
    }

    private companion object {
        /** As long as the time between two reports of a scroll. */
        const val SLIDE_MS = 100f
    }
}
