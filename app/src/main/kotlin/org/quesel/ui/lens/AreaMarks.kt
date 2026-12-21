package org.quesel.ui.lens

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.quesel.core.vision.ObjectOutline

/** The object an area was snapped to, for drawing: its edge, and whether a search leaves out what is around it. */
internal class AreaShape(outline: ObjectOutline, val alone: Boolean) {
    val path = outline.toPath()
}

/** The selected areas on the canvas: the dim around them, the other areas' frames and the objects' edges. */
internal class AreaMarks(private val d: Float, accent: Int) {
    private val dim = Paint()
    // White over a screenshot, like the brackets of the active area.
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4 * d; color = -1 }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * d; strokeJoin = Paint.Join.ROUND; color = accent
    }
    private val box = RectF()
    private val path = Path()

    /**
     * Draws [areas] with [m], the frame-to-view matrix; [selection] is the [active] one in view
     * pixels. [shapes] has an entry per area, null where no object is known. [strength] fades the
     * dim in.
     */
    fun draw(c: Canvas, m: Matrix, areas: List<RectF>, shapes: List<AreaShape?>, active: Int, selection: RectF, strength: Float) {
        val n = c.save()
        if (areas.size <= 1) cut(c, m, shapes.firstOrNull(), selection)
        else areas.forEachIndexed { i, a -> cut(c, m, shapes.getOrNull(i), if (i == active) selection else view(m, a)) }
        // The dim is a fixed black: it darkens a screenshot, not a themed surface.
        dim.color = (0x66 * strength.coerceIn(0f, 1f)).toInt() shl 24
        c.drawRect(0f, 0f, c.width.toFloat(), c.height.toFloat(), dim)
        c.restoreToCount(n)
        if (areas.size > 1) for (i in areas.indices) if (i != active) c.drawRoundRect(view(m, areas[i]), 6 * d, 6 * d, frame)
        for (s in shapes) if (s != null) { s.path.transform(m, path); c.drawPath(path, edge) }
    }

    /** Keeps the area clear of the dim: what a search would send. */
    private fun cut(c: Canvas, m: Matrix, shape: AreaShape?, r: RectF) {
        if (shape?.alone == true) { shape.path.transform(m, path); c.clipOutPath(path) } else c.clipOutRect(r)
    }

    private fun view(m: Matrix, r: RectF): RectF { m.mapRect(box, r); return box }
}
