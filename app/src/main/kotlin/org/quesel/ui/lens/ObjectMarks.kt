package org.quesel.ui.lens

import android.animation.ValueAnimator
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.SweepGradient
import android.view.animation.LinearInterpolator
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
 * until the outline prototype ([org.quesel.ml.ObjectOutlines]) returns the object's own edge:
 * then the glow traces in along that edge and slowly shifts between the theme's accent colours.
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

    /** Outline paths (frame pixels) per marker; markers without one keep the box. */
    private var outlines: Map<ScreenObjects.Marker, Path> = emptyMap()
    private var trace: ValueAnimator? = null
    private var shimmer: ValueAnimator? = null
    /** 0..1 share of each outline drawn; 0..1 turn of the colour sweep. */
    private var traced = 1f
    private var turn = 0f
    private val viewPath = Path()
    private val partPath = Path()
    private val sweepMatrix = Matrix()
    private val bounds = RectF()
    private val accents = intArrayOf(
        lens.themeColor(androidx.appcompat.R.attr.colorPrimary),
        lens.themeColor(com.google.android.material.R.attr.colorTertiary),
        lens.themeColor(com.google.android.material.R.attr.colorSecondary),
        lens.themeColor(androidx.appcompat.R.attr.colorPrimary),
    )
    private val edgeHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8 * d
        strokeJoin = Paint.Join.ROUND
        maskFilter = BlurMaskFilter(10 * d, BlurMaskFilter.Blur.NORMAL)
    }
    private val edgeLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * d
        strokeJoin = Paint.Join.ROUND
    }

    /** Replaces the markers and fades the glow in with the theme's long motion duration. */
    fun set(found: List<ScreenObjects.Marker>) {
        markers = found
        outlines = emptyMap()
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

    /**
     * Swaps the boxes of [found] (the markers [set] received) for their outlines, [loops] in the
     * same order (frame pixels, interleaved x, y), and traces the new edges in.
     */
    fun setOutlines(found: List<ScreenObjects.Marker>, loops: List<List<FloatArray>>) {
        if (found !== markers) return
        val paths = HashMap<ScreenObjects.Marker, Path>()
        found.forEachIndexed { i, m ->
            val parts = loops.getOrNull(i).orEmpty()
            if (parts.isEmpty()) return@forEachIndexed
            val p = Path()
            for (l in parts) {
                p.moveTo(l[0], l[1])
                for (k in 2 until l.size step 2) p.lineTo(l[k], l[k + 1])
                p.close()
            }
            paths[m] = p
        }
        outlines = paths
        trace?.cancel()
        shimmer?.cancel()
        if (!Prefs.animations) {
            traced = 1f
            lens.invalidate()
            return
        }
        traced = 0f
        trace = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = lens.context.motionDuration(com.google.android.material.R.attr.motionDurationExtraLong4, 1000)
            interpolator = lens.context.emphasizedEasing()
            addUpdateListener { traced = it.animatedValue as Float; lens.invalidate() }
            start()
        }
        // A slow colour drift while the marks are shown; stopped in release().
        shimmer = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SHIMMER_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { turn = it.animatedValue as Float; if (outlines.isNotEmpty()) lens.invalidate() }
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
            val edge = outlines[m]
            if (edge != null) {
                drawEdge(c, edge)
                continue
            }
            val b = m.box
            frameRect.set(b.left, b.top, b.right, b.bottom)
            lens.mapToView(frameRect, viewRect)
            val radius = min(12 * d, min(viewRect.width(), viewRect.height()) / 4f)
            c.drawRoundRect(viewRect, radius, radius, halo)
            c.drawRoundRect(viewRect, radius, radius, line)
        }
    }

    private fun drawEdge(c: Canvas, edge: Path) {
        lens.mapToView(edge, viewPath)
        viewPath.computeBounds(bounds, false)
        val shader = SweepGradient(bounds.centerX(), bounds.centerY(), accents, null)
        sweepMatrix.setRotate(360f * turn, bounds.centerX(), bounds.centerY())
        shader.setLocalMatrix(sweepMatrix)
        edgeHalo.shader = shader
        edgeLine.shader = shader
        edgeHalo.alpha = (200 * alpha).toInt()
        edgeLine.alpha = (255 * alpha).toInt()
        val shown = if (traced >= 1f) viewPath else partial(viewPath)
        c.drawPath(shown, edgeHalo)
        c.drawPath(shown, edgeLine)
    }

    /** The first [traced] share of every contour of [p], for the trace-in. */
    private fun partial(p: Path): Path {
        partPath.reset()
        val pm = PathMeasure(p, false)
        do {
            pm.getSegment(0f, pm.length * traced, partPath, true)
        } while (pm.nextContour())
        return partPath
    }

    /** Stops the fade and the colour drift when the lens goes away; the marks go with the view. */
    fun release() {
        fade?.cancel()
        fade = null
        trace?.cancel()
        trace = null
        shimmer?.cancel()
        shimmer = null
        markers = emptyList()
        outlines = emptyMap()
    }

    private companion object {
        const val SHIMMER_MS = 4000L
    }
}
