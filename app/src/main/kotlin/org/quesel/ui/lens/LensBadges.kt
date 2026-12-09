package org.quesel.ui.lens

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import org.quesel.ui.LensView

/** The numbered dots in the top-left corner of each selected area. */
internal object LensBadges {
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labels = arrayOf("1", "2", "3", "4")
    private val tmp = RectF()

    /** [text] is the view's canvas text paint: the view owns its size because a screenshot
     *  annotation needs a literal size, which the M3 type scale cannot express. */
    fun draw(
        c: Canvas,
        areas: List<RectF>,
        active: Int,
        selection: RectF?,
        m: Matrix,
        d: Float,
        primary: Int,
        text: Paint,
        fm: Paint.FontMetrics,
    ) {
        val rad = 11 * d
        text.getFontMetrics(fm)
        areas.forEachIndexed { i, a ->
            m.mapRect(tmp, if (i == active) selection ?: a else a)
            val r = tmp
            val x = (r.left + 4 * d).coerceAtLeast(rad); val y = (r.top + 4 * d).coerceAtLeast(rad)
            // Canvas drawing over the screenshot: a dark disc keeps the number readable on any page.
            badgePaint.color = if (i == active) primary else 0xB3000000.toInt()
            c.drawCircle(x, y, rad, badgePaint)
            val label = if (i < labels.size) labels[i] else (i + 1).toString()
            c.drawText(label, x, y - (fm.ascent + fm.descent) / 2, text)
        }
    }
}
