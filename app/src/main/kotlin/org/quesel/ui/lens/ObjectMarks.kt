package org.quesel.ui.lens

import android.animation.ValueAnimator
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.SweepGradient
import android.os.SystemClock
import android.view.animation.LinearInterpolator
import org.quesel.Prefs
import org.quesel.core.vision.ObjectOutline
import org.quesel.ui.LensView
import org.quesel.ui.emphasizedEasing
import org.quesel.ui.motionDuration
import org.quesel.ui.themeColor

/** The outline as a path in frame pixels. */
internal fun ObjectOutline.toPath() = Path().apply {
    moveTo(loop[0], loop[1])
    for (i in 2 until loop.size step 2) lineTo(loop[i], loop[i + 1])
    close()
}

/**
 * The objects [ObjectPass] found on the frozen screen: a glow that traces in along each object's
 * own edge and for a while drifts between the theme's accent colours, and the hit test a tap uses
 * to select exactly that object.
 */
internal class ObjectMarks(private val lens: LensView) {
    /** One mark with everything a frame needs, so that drawing allocates nothing. */
    private inner class Mark(val outline: ObjectOutline, val since: Long) {
        val path = outline.toPath()
        val measure = PathMeasure(path, false)
        val sweep = SweepGradient(outline.box.centerX, outline.box.centerY, accents, null)
    }

    private val d = lens.resources.displayMetrics.density
    private val accents = intArrayOf(
        lens.themeColor(androidx.appcompat.R.attr.colorPrimary),
        lens.themeColor(com.google.android.material.R.attr.colorTertiary),
        lens.themeColor(com.google.android.material.R.attr.colorSecondary),
        lens.themeColor(androidx.appcompat.R.attr.colorPrimary),
    )
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private var scale = 0f

    private var marks: List<Mark> = emptyList()
    private var trace: ValueAnimator? = null
    private var drift: ValueAnimator? = null
    private val traceMs = lens.context.motionDuration(com.google.android.material.R.attr.motionDurationExtraLong4, 1000)
    private val easing = lens.context.emphasizedEasing()
    /** 0..1 turn of the colours. */
    private var turn = 0f
    private val partPath = Path()
    private val turnMatrix = Matrix()

    /** Shows [found]. Outlines that were not shown before trace in; the others go on as they were. */
    fun set(found: List<ObjectOutline>) {
        val shown = marks
        val now = SystemClock.uptimeMillis()
        var fresh = false
        marks = found.map { o ->
            shown.firstOrNull { it.outline.loop === o.loop }
                ?: Mark(o, shown.firstOrNull { it.outline.box.iou(o.box) > SAME }?.since ?: now.also { fresh = true })
        }
        if (Prefs.animations && fresh) {
            // Only drives the redraws until the newest outline is complete: each keeps its own time.
            trace?.cancel()
            trace = animator(traceMs) { }.apply { start() }
            // It ends after a few turns: an overlay left open must not redraw the screen for ever.
            if (drift?.isRunning != true) drift = animator(TURN_MS) { turn = it }
                .apply { interpolator = LinearInterpolator(); repeatCount = TURNS - 1; start() }
        }
        lens.invalidate()
    }

    /** 0..1 share of [mark]'s outline to draw now. */
    private fun traced(mark: Mark): Float =
        if (trace?.isRunning != true) 1f else easing.getInterpolation(((SystemClock.uptimeMillis() - mark.since).toFloat() / traceMs).coerceIn(0f, 1f))

    private fun animator(ms: Long, set: (Float) -> Unit) = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = ms
        addUpdateListener { set(it.animatedValue as Float); if (visible()) lens.invalidate() }
    }

    /** The smallest marked object containing the tapped point, in frame pixels; null outside all of them. */
    fun hit(x: Float, y: Float): ObjectOutline? =
        marks.filter { it.outline.contains(x, y) }.minByOrNull { it.outline.box.area }?.outline

    /** Hidden while a selection is being made or shown and while the panel is fully up. */
    private fun visible() = marks.isNotEmpty() && lens.selection == null && !lens.panelExpanded &&
        !lens.modes.text && !lens.modes.translate

    /** Draws the glow with [m], the frame-to-view matrix, which scales by [scale]. */
    fun draw(c: Canvas, m: Matrix, scale: Float) {
        if (!visible()) return
        if (scale != this.scale) {
            // The canvas scales the strokes with the frame; their widths are meant in dp on screen.
            this.scale = scale
            halo.strokeWidth = 8 * d / scale
            halo.maskFilter = BlurMaskFilter(10 * d / scale, BlurMaskFilter.Blur.NORMAL)
            line.strokeWidth = 2.5f * d / scale
        }
        val n = c.save()
        c.concat(m)
        for (mark in marks) {
            turnMatrix.setRotate(360f * turn, mark.outline.box.centerX, mark.outline.box.centerY)
            mark.sweep.setLocalMatrix(turnMatrix)
            halo.shader = mark.sweep
            line.shader = mark.sweep
            halo.alpha = 200
            val part = traced(mark)
            val path = if (part < 1f) tracedPart(mark.measure, part) else mark.path
            c.drawPath(path, halo)
            c.drawPath(path, line)
        }
        c.restoreToCount(n)
    }

    private fun tracedPart(measure: PathMeasure, part: Float): Path {
        partPath.rewind()
        measure.getSegment(0f, measure.length * part, partPath, true)
        return partPath
    }

    /** Stops the animations when the lens goes away. */
    fun release() {
        trace?.cancel()
        drift?.cancel()
        marks = emptyList()
    }

    private companion object {
        /** Boxes overlapping this much are the same object found again. */
        const val SAME = 0.6f
        const val TURN_MS = 4000L
        const val TURNS = 5
    }
}
