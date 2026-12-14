package org.quesel.ui.lens

import android.animation.ValueAnimator
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import org.quesel.Prefs
import org.quesel.core.vision.ScreenObjects
import org.quesel.ui.LensView
import org.quesel.ui.emphasizedEasing
import org.quesel.ui.motionDuration
import org.quesel.ui.themeColor
import kotlin.math.min

/**
 * The objects suggested on the frozen screen: a soft glow around each detected box, drawn on the
 * lens canvas, and the hit test a tap uses to select exactly one. The shape is a rounded rectangle
 * for now; a later detector may return real outlines, so the drawing stays here and not in
 * [LensView].
 */
internal class ObjectMarks(private val lens: LensView) {
    private val d = lens.resources.displayMetrics.density
    private var markers: List<ScreenObjects.Marker> = emptyList()
    private var fade: ValueAnimator? = null
    /** 0..1 glow opacity; 1 when the opening fade ended or animations are off. */
    private var alpha = 0f
    private val frameRect = RectF()
    private val viewRect = RectF()

    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10 * d
        maskFilter = BlurMaskFilter(8 * d, BlurMaskFilter.Blur.NORMAL)
        color = lens.themeColor(androidx.appcompat.R.attr.colorPrimary)
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * d
        color = lens.themeColor(androidx.appcompat.R.attr.colorPrimary)
    }

    /** Replaces the markers and fades the glow in with the theme's long motion duration. */
    fun set(found: List<ScreenObjects.Marker>) {
        markers = found
        fade?.cancel()
        fade = null
        alpha = 0f
        if (!Prefs.animations) {
            alpha = 1f
            lens.invalidate()
            return
        }
        fade = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = lens.context.motionDuration(com.google.android.material.R.attr.motionDurationLong2, 500)
            interpolator = lens.context.emphasizedEasing()
            addUpdateListener { alpha = it.animatedValue as Float; lens.invalidate() }
            start()
        }
    }

    /** The smallest marker containing the tapped point, in frame pixels; null outside all of them. */
    fun hit(x: Float, y: Float): RectF? {
        val found = ScreenObjects.hit(markers, x, y) ?: return null
        return RectF(found.box.left, found.box.top, found.box.right, found.box.bottom)
    }

    /** Draws the glow; hidden while a selection is being made or shown and while the panel is fully up. */
    fun draw(c: Canvas) {
        if (markers.isEmpty() || alpha <= 0f) return
        if (lens.selection != null || lens.panelExpanded || lens.modes.text || lens.modes.translate) return
        halo.alpha = (70 * alpha).toInt()
        line.alpha = (150 * alpha).toInt()
        for (m in markers) {
            val b = m.box
            frameRect.set(b.left, b.top, b.right, b.bottom)
            lens.mapToView(frameRect, viewRect)
            val radius = min(12 * d, min(viewRect.width(), viewRect.height()) / 4f)
            c.drawRoundRect(viewRect, radius, radius, halo)
            c.drawRoundRect(viewRect, radius, radius, line)
        }
    }

    /** Stops the fade when the lens goes away; the boxes go with the view. */
    fun release() {
        fade?.cancel()
        fade = null
        markers = emptyList()
    }
}
