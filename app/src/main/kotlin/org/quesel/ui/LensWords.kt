package org.quesel.ui

import android.graphics.Matrix
import android.graphics.RectF
import android.text.Layout
import kotlin.math.max
import kotlin.math.min

/**
 * The translation's selectable words: each overlay's own [android.text.StaticLayout] gives the
 * line and character offsets, and the word boxes are mapped from the view back to frame pixels.
 * Building reuses the layout the screen draws, so selection always covers the text the user sees.
 */
internal fun buildTranslatedWords(
    overlays: List<LensView.Overlay>, m: Matrix, inv: Matrix, d: Float, width: Int, height: Int,
): List<Pair<RectF, List<LensView.Word>>> {
    if (overlays.isEmpty() || width == 0 || height == 0) return emptyList()
    val out = ArrayList<Pair<RectF, List<LensView.Word>>>()
    val viewRect = RectF()
    var lineNo = 0
    for (o in overlays) {
        val block = ArrayList<LensView.Word>()
        m.mapRect(viewRect, o.rect)
        val layout = OverlayDraw.ensureLayout(o, (viewRect.width() + 6 * d).toInt().coerceAtLeast(1),
            viewRect.height() + 4 * d, d) ?: continue
        val topOffset = o.textTop(layout, viewRect.height() + 4 * d, d)
        val text = o.text
        for (line in 0 until layout.lineCount) {
            val start = layout.getLineStart(line)
            val end = layout.getLineEnd(line)
            var i = start
            while (i < end) {
                while (i < end && text[i].isWhitespace()) i++
                var j = i
                while (j < end && !text[j].isWhitespace()) j++
                if (j > i) {
                    val from = layout.getPrimaryHorizontal(i)
                    // The position after a line's last character belongs to the next line: a line
                    // broken inside a run without spaces (Chinese, Thai) ends at its own edge.
                    val to = when {
                        j < end -> layout.getPrimaryHorizontal(j)
                        layout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT -> layout.getLineLeft(line)
                        else -> layout.getLineRight(line)
                    }
                    val left = min(from, to)
                    val right = max(from, to)
                    val top = layout.getLineTop(line).toFloat()
                    val bottom = layout.getLineBottom(line).toFloat()
                    val r = RectF(viewRect.left - 3 * d + left, viewRect.top - 2 * d + topOffset + top,
                        viewRect.left - 3 * d + right, viewRect.top - 2 * d + topOffset + bottom)
                    if (o.angle != 0f) rotate(r, viewRect.centerX(), viewRect.centerY(), o.angle)
                    val img = RectF()
                    inv.mapRect(img, r) // the corner bounds of a turned box
                    block += LensView.Word(img, text.substring(i, j), lineNo)
                }
                i = j
            }
            lineNo++
        }
        if (block.isNotEmpty()) out += RectF(o.rect) to block
    }
    return out
}

/** [r] turned by [deg] degrees about ([cx], [cy]), then replaced by its bounds. */
private fun rotate(r: RectF, cx: Float, cy: Float, deg: Float) {
    val a = Math.toRadians(deg.toDouble())
    val cos = kotlin.math.cos(a).toFloat()
    val sin = kotlin.math.sin(a).toFloat()
    val l = r.left - cx
    val t = r.top - cy
    val rr = r.right - cx
    val b = r.bottom - cy
    val x0 = l * cos - t * sin
    val y0 = l * sin + t * cos
    val x1 = rr * cos - t * sin
    val y1 = rr * sin + t * cos
    val x2 = rr * cos - b * sin
    val y2 = rr * sin + b * cos
    val x3 = l * cos - b * sin
    val y3 = l * sin + b * cos
    r.set(min(min(x0, x1), min(x2, x3)) + cx, min(min(y0, y1), min(y2, y3)) + cy,
        max(max(x0, x1), max(x2, x3)) + cx, max(max(y0, y1), max(y2, y3)) + cy)
}
