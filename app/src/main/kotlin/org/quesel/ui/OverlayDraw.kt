package org.quesel.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.max
import kotlin.math.min
import org.quesel.core.ui.TextMetrics

/** Draws one translated block, shared by the frozen overlay and the live translation layer. */
object OverlayDraw {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    /** Scratch: [draw] runs once per overlay per frame and must not allocate. */
    private val rect = RectF()

    /** [r] is the block in the view's coordinates; [o] keeps its image-space rectangle and text. */
    fun draw(canvas: Canvas, o: LensView.Overlay, r: RectF, d: Float) {
        rect.set(r); rect.inset(-3 * d, -2 * d)
        // Start near the original glyph size and shrink until the translation fits; cached per width.
        var layout = o.layout
        if (layout == null || o.layoutW != rect.width().toInt()) {
            val scale = rect.height() / max(1f, o.rect.height() + 4 * d)
            var size = (o.lineH * scale * TextMetrics.FONT_PER_LINE_HEIGHT).coerceIn(7 * d, 40 * d)
            val paint = TextPaint(textPaint)
            var built: StaticLayout? = null
            do {
                paint.textSize = size
                // The original's line spacing, so a paragraph does not pack tighter than the text it covers.
                val spacing = TextMetrics.spacing(o.pitch * scale, paint.fontSpacing)
                val candidate = StaticLayout.Builder.obtain(o.text, 0, o.text.length, paint, max(1, rect.width().toInt()))
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setLineSpacing(0f, spacing).build()
                built = candidate
                size *= 0.92f
            } while (candidate.height > rect.height() && size > 7 * d)
            layout = built
            o.layout = layout; o.layoutW = rect.width().toInt()
            if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "overlay size: lineH ${o.lineH * scale} pitch ${o.pitch * scale} " +
                "text ${paint.textSize} lines ${layout?.lineCount} box ${rect.height()} used ${layout?.height}")
        }
        val text = layout ?: return
        canvas.save()
        if (o.angle != 0f) canvas.rotate(o.angle, rect.centerX(), rect.centerY())
        bgPaint.color = o.bg
        canvas.drawRoundRect(rect, 4 * d, 4 * d, bgPaint)
        // The layout keeps the copy of the paint it was built with: its colour is set here, on that
        // copy, or the text would keep the colour of whichever block was drawn before it was built.
        text.paint.color = o.fg
        canvas.save()
        // A one-line block is centred on its line. A paragraph starts where the original's first line
        // did: a shorter translation centred in the paragraph's box would float below it.
        val gap = max(0f, rect.height() - text.height)
        val scale = rect.height() / max(1f, o.rect.height() + 4 * d)
        val top = if (o.rect.height() > 1.6f * o.lineH) min(gap / 2, max(0f, (o.lineH * scale - text.getLineBottom(0)) / 2)) else gap / 2
        canvas.translate(rect.left, rect.top + top)
        canvas.clipRect(0f, 0f, rect.width(), rect.height() + 4 * d)
        text.draw(canvas)
        canvas.restore()
        canvas.restore()
    }
}
