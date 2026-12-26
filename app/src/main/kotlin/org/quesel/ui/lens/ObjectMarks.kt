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
import android.os.SystemClock
import android.view.animation.LinearInterpolator
import org.quesel.Prefs
import org.quesel.core.geom.Box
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
 * own edge and for a while drifts between its colours, and the hit test a tap uses to select
 * exactly that object. The smaller objects in what was circled ([inside]) have theirs while that
 * selection lasts. With a time set in Appearance the glow leaves after it; a tap still finds them.
 */
internal class ObjectMarks(private val lens: LensView) {
    /** One mark with everything a frame needs, so that drawing allocates nothing. */
    private inner class Mark(val outline: ObjectOutline, val since: Long) {
        val path = outline.toPath()
        val measure = PathMeasure(path, false)
        val sweep = SweepGradient(outline.box.centerX, outline.box.centerY, accents, null)
    }

    private val look = LineLook.outlines()
    private val d = lens.resources.displayMetrics.density
    private val accents = look.colors(intArrayOf(
        lens.themeColor(androidx.appcompat.R.attr.colorPrimary),
        lens.themeColor(com.google.android.material.R.attr.colorTertiary),
        lens.themeColor(com.google.android.material.R.attr.colorSecondary),
        lens.themeColor(androidx.appcompat.R.attr.colorPrimary),
    ))
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    // White shows on any screenshot; a coloured line takes its colours from the shader.
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; color = -1 }
    private var scale = 0f

    private var marks: List<Mark> = emptyList()
    private var parts: List<Mark> = emptyList()
    /** What was circled, in frame pixels: [parts] are in it. */
    private var region: Box? = null
    private var trace: ValueAnimator? = null
    private var drift: ValueAnimator? = null
    private val traceMs = lens.context.motionDuration(com.google.android.material.R.attr.motionDurationExtraLong4, 1000)
    private val leaveMs = lens.context.motionDuration(com.google.android.material.R.attr.motionDurationLong2, 500)
    private val easing = lens.context.emphasizedEasing()
    /** 0..1 turn of the colours. */
    private var turn = 0f
    /** Which list is on the screen, and since when. */
    private var showing: List<Mark> = emptyList()
    private var shownAt = 0L
    private val partPath = Path()
    private val turnMatrix = Matrix()

    /** Shows [found]. Outlines that were not shown before trace in; the others go on as they were. */
    fun set(found: List<ObjectOutline>) { marks = marked(found, marks) }

    /** The smaller objects in the circled [region]; several calls add to what is known of the same one. */
    fun inside(region: Box, found: List<ObjectOutline>) {
        parts = marked(found, if (this.region == region) parts else emptyList())
        this.region = region
    }

    /** Something else is selected, or nothing. */
    fun clearInside() { if (region != null) { region = null; parts = emptyList(); lens.invalidate() } }

    private fun marked(found: List<ObjectOutline>, shown: List<Mark>): List<Mark> {
        val now = SystemClock.uptimeMillis()
        var fresh = false
        val list = found.map { o ->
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
        return list
    }

    /** 0..1 share of [mark]'s outline to draw now. */
    private fun traced(mark: Mark): Float =
        if (trace?.isRunning != true) 1f else easing.getInterpolation(((SystemClock.uptimeMillis() - mark.since).toFloat() / traceMs).coerceIn(0f, 1f))

    private fun animator(ms: Long, set: (Float) -> Unit) = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = ms
        addUpdateListener { set(it.animatedValue as Float); if (visible().isNotEmpty()) lens.invalidate() }
    }

    /** The smallest marked object containing the tapped point, in frame pixels; null outside all of them. */
    fun hit(x: Float, y: Float): ObjectOutline? = smallest(parts, x, y) ?: beside(x, y) ?: smallest(marks, x, y)

    /** One of the [parts] too small for a finger to meet: the nearest one it was put next to. */
    private fun beside(x: Float, y: Float): ObjectOutline? {
        val slop = 12 * d / scale.coerceAtLeast(0.01f)
        fun off(b: Box) = maxOf(b.left - x, x - b.right, b.top - y, y - b.bottom)
        return parts.filter { it.outline.box.run { minOf(width, height) < 4 * slop } && off(it.outline.box) < slop }.minByOrNull { off(it.outline.box) }?.outline
    }

    private fun smallest(of: List<Mark>, x: Float, y: Float) =
        of.filter { it.outline.contains(x, y) }.minByOrNull { it.outline.box.area }?.outline

    /** Whether [o] is one of the smaller objects in what was circled. */
    fun isPart(o: ObjectOutline) = parts.any { it.outline.loop === o.loop }

    /**
     * What glows now: everything while nothing is selected, and in a circled selection what is in
     * it. Nothing while the panel is fully up.
     */
    private fun visible(): List<Mark> {
        if (lens.panelExpanded || lens.modes.text || lens.modes.translate) return emptyList()
        val sel = lens.selection ?: return marks
        return if (region?.contains(sel.centerX(), sel.centerY()) == true) parts else emptyList()
    }

    /** How much of the glow is left, 0..1, of the time set for it. */
    private fun left(now: Long): Float {
        if (look.lastsMs <= 0) return 1f
        val over = now - shownAt - look.lastsMs
        if (over < 0) { lens.postInvalidateDelayed(-over); return 1f }
        if (over < leaveMs) { lens.postInvalidateOnAnimation(); return 1f - over.toFloat() / leaveMs }
        return 0f
    }

    /** Draws the glow with [m], the frame-to-view matrix, which scales by [scale]. */
    fun draw(c: Canvas, m: Matrix, scale: Float) {
        val now = SystemClock.uptimeMillis()
        val list = visible()
        if (list !== showing) { showing = list; shownAt = now }
        if (list.isEmpty()) return
        val left = left(now)
        if (left <= 0f) return
        if (scale != this.scale) {
            // The canvas scales the strokes with the frame; their widths are meant in dp on screen.
            this.scale = scale
            halo.strokeWidth = (look.width + 5.5f) * d / scale
            halo.maskFilter = BlurMaskFilter(10 * d / scale, BlurMaskFilter.Blur.NORMAL)
            line.strokeWidth = look.width * d / scale
        }
        val n = c.save()
        c.concat(m)
        halo.alpha = (255 * look.glow / 100 * left).toInt(); line.alpha = (255 * left).toInt()
        for (mark in list) {
            // The selected one has its own edge already.
            if (list === parts && lens.selection?.let { isSelected(mark.outline.box, it) } == true) continue
            turnMatrix.setRotate(360f * turn, mark.outline.box.centerX, mark.outline.box.centerY)
            mark.sweep.setLocalMatrix(turnMatrix)
            halo.shader = mark.sweep
            if (!look.white) line.shader = mark.sweep
            val part = traced(mark)
            val path = if (part < 1f) tracedPart(mark.measure, part) else mark.path
            if (look.glow > 0) c.drawPath(path, halo)
            c.drawPath(path, line)
        }
        c.restoreToCount(n)
    }

    private fun isSelected(b: Box, s: RectF) = b.iou(Box(s.left, s.top, s.right, s.bottom)) > SAME

    private fun tracedPart(measure: PathMeasure, part: Float): Path {
        partPath.rewind()
        measure.getSegment(0f, measure.length * part, partPath, true)
        return partPath
    }

    /** Stops the animations when the lens goes away. */
    fun release() {
        trace?.cancel()
        drift?.cancel()
        marks = emptyList(); parts = emptyList(); region = null
    }

    private companion object {
        /** Boxes overlapping this much are the same object found again. */
        const val SAME = 0.6f
        const val TURN_MS = 4000L
        const val TURNS = 5
    }
}
