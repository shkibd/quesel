package org.quesel.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.max
import kotlin.math.min

/** Draws one translated block, shared by the frozen overlay and the live translation layer. */
object OverlayDraw {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    /** Scratch: [draw] runs once per overlay per frame and must not allocate. */
    private val rect = RectF()

    /** [r] is the block in the view's coordinates; [o] keeps its image-space rectangle and text. */
    fun draw(canvas: Canvas, o: LensView.Overlay, r: RectF, d: Float) {
        rect.set(r); rect.inset(-3 * d, -2 * d)
        canvas.save()
        if (o.angle != 0f) canvas.rotate(o.angle, rect.centerX(), rect.centerY())
        bgPaint.color = o.bg
        canvas.drawRoundRect(rect, 4 * d, 4 * d, bgPaint)
        textPaint.color = o.fg
        // Start near the original glyph size and shrink until the translation fits; cached per width.
        var layout = o.layout
        if (layout == null || o.layoutW != rect.width().toInt()) {
            val scale = rect.height() / max(1f, o.rect.height() + 4 * d)
            var size = (o.lineH * scale * 0.72f).coerceIn(7 * d, 40 * d)
            val paint = TextPaint(textPaint)
            do {
                paint.textSize = size
                layout = StaticLayout.Builder.obtain(o.text, 0, o.text.length, paint, max(1, rect.width().toInt()))
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setLineSpacing(0f, 1f).build()
                size *= 0.92f
            } while (layout!!.height > rect.height() && size > 7 * d)
            o.layout = layout; o.layoutW = rect.width().toInt()
        }
        canvas.save()
        // A one-line block is centred on its line. A paragraph starts where the original's first line
        // did: a shorter translation centred in the paragraph's box would float below it.
        val gap = max(0f, rect.height() - layout!!.height)
        val scale = rect.height() / max(1f, o.rect.height() + 4 * d)
        val top = if (o.rect.height() > 1.6f * o.lineH) min(gap / 2, max(0f, (o.lineH * scale - layout.getLineBottom(0)) / 2)) else gap / 2
        canvas.translate(rect.left, rect.top + top)
        canvas.clipRect(0f, 0f, rect.width(), rect.height() + 4 * d)
        layout!!.draw(canvas)
        canvas.restore()
        canvas.restore()
    }
}
