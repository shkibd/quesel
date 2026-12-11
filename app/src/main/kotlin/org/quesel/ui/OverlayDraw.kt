package org.quesel.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.abs
import kotlin.math.max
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
        val text = ensureLayout(o, rect.width().toInt(), rect.height(), d) ?: return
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
        val top = o.textTop(text, rect.height(), d)
        canvas.translate(rect.left, rect.top + top)
        canvas.clipRect(0f, 0f, rect.width(), rect.height() + 4 * d)
        text.draw(canvas)
        canvas.restore()
        canvas.restore()
    }

    /**
     * The block's layout at [width] x [height] view pixels, cached on the overlay. Word bounds for
     * translated text selection come from the same layout the screen draws.
     */
    fun ensureLayout(o: LensView.Overlay, width: Int, height: Float, d: Float): StaticLayout? {
        var layout = o.layout
        // The two callers compute the height from the same rect, but in a different order: compare
        // with a tolerance or a last-bit difference would rebuild the layout on every draw.
        if (layout == null || o.layoutW != width || abs(o.layoutH - height) > 0.01f || o.layoutD != d) {
            val scale = height / max(1f, o.rect.height() + 4 * d)
            var size = (o.lineH * scale * TextMetrics.FONT_PER_LINE_HEIGHT).coerceIn(7 * d, 40 * d)
            val paint = TextPaint(textPaint)
            var built: StaticLayout? = null
            do {
                paint.textSize = size
                // The original's line spacing, so a paragraph does not pack tighter than the text it covers.
                val spacing = TextMetrics.spacing(o.pitch * scale, paint.fontSpacing)
                val candidate = StaticLayout.Builder.obtain(o.text, 0, o.text.length, paint, max(1, width))
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).setLineSpacing(0f, spacing).build()
                built = candidate
                size *= 0.92f
            } while (candidate.height > height && size > 7 * d)
            layout = built
            o.layout = layout; o.layoutW = width; o.layoutH = height; o.layoutD = d
            if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "overlay size: lineH ${o.lineH * scale} pitch ${o.pitch * scale} " +
                "text ${paint.textSize} lines ${layout?.lineCount} box ${height} used ${layout?.height}")
        }
        return layout
    }
}
