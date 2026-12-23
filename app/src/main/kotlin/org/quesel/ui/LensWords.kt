package org.quesel.ui

import android.graphics.Matrix
import android.graphics.RectF
import android.text.Layout
import org.quesel.core.geom.TurnedBox
import org.quesel.core.ui.BlockOrder
import org.quesel.core.ui.BoxIndex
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
                    val turned = if (o.angle != 0f) turned(r, viewRect.centerX(), viewRect.centerY(), o.angle, inv) else null
                    val img = RectF()
                    if (turned == null) inv.mapRect(img, r) else turned.bounds().let { img.set(it.left, it.top, it.right, it.bottom) }
                    block += LensView.Word(img, text.substring(i, j), lineNo, turned)
                }
                i = j
            }
            lineNo++
        }
        if (block.isNotEmpty()) out += RectF(o.rect) to block
    }
    return out
}

/**
 * Translated blocks and the screen's lines outside them, as one list in reading order (a
 * selection range follows it), each line numbered anew.
 */
internal fun mixWords(
    translated: List<Pair<RectF, List<LensView.Word>>>, original: List<LensView.Word>, cell: Float,
): List<LensView.Word> {
    // Index the translated boxes by screen row once, so a word is tested only against boxes
    // that can contain it instead of every box. The filter keeps the words' order; its result
    // and the merged list are the same as the full scan's ([BoxIndex] answers identically).
    val index = BoxIndex(translated.map { (r, _) -> floatArrayOf(r.left, r.top, r.right, r.bottom) }, cell)
    val units = ArrayList(translated)
    original.filter { w -> !index.contains(w.rect.centerX(), w.rect.centerY()) }
        .groupBy { it.line }.values.forEach { ws -> units += RectF(ws[0].rect).apply { ws.forEach { union(it.rect) } } to ws }
    val out = ArrayList<LensView.Word>()
    var line = 0
    for (i in BlockOrder.order(units.map { (r, _) -> floatArrayOf(r.left, r.top, r.right, r.bottom) })) {
        var last = units[i].second.firstOrNull()?.line
        for (w in units[i].second) { if (w.line != last) { line++; last = w.line }; out += w.onLine(line) }
        line++
    }
    return out
}

/** The view box [r] turned by [deg] degrees about ([cx], [cy]), in frame pixels. */
private fun turned(r: RectF, cx: Float, cy: Float, deg: Float, inv: Matrix): TurnedBox {
    val centre = floatArrayOf(r.centerX(), r.centerY())
    Matrix().apply { setRotate(deg, cx, cy); postConcat(inv) }.mapPoints(centre)
    val scale = inv.mapRadius(1f)
    return TurnedBox(centre[0], centre[1], r.width() * scale, r.height() * scale, Math.toRadians(deg.toDouble()).toFloat())
}
