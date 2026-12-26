package org.quesel.ui.lens

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View

/** The stroke a finger circles with: all of it while it is drawn, or a trace that fades behind the finger. */
internal class Lasso(private val view: View, primary: Int, tertiary: Int) {
    private val look = LineLook.circling()
    private val d = view.resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = look.width * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = -1 // white shows on any screenshot
    }
    private val glow = Paint(stroke).apply { strokeWidth = (look.width + 7) * d; maskFilter = BlurMaskFilter(8 * d, BlurMaskFilter.Blur.NORMAL) }
    // One gradient moved by a matrix each frame: not a new shader per frame.
    private val matrix = Matrix()
    private val shader = look.colors(intArrayOf(primary, tertiary)).let { LinearGradient(0f, 0f, 1f, 1f, it[0], it[1], Shader.TileMode.CLAMP) }

    private val path = Path()
    val bounds = RectF()
    // The points with their times, for a trace that fades.
    private var xs = FloatArray(256); private var ys = FloatArray(256); private var at = LongArray(256)
    private var count = 0
    private val pieces = Array(STEPS) { Path() }

    init {
        glow.shader = shader
        if (!look.white) stroke.shader = shader
        // Round ends of see-through pieces would show where they overlap.
        if (look.lastsMs > 0) { glow.strokeCap = Paint.Cap.BUTT; stroke.strokeCap = Paint.Cap.BUTT }
    }

    fun start(x: Float, y: Float, time: Long) { clear(); path.moveTo(x, y); bounds.set(x, y, x, y); point(x, y, time) }

    fun add(x: Float, y: Float, time: Long) { path.lineTo(x, y); bounds.union(x, y); point(x, y, time) }

    /** Nothing was circled: what is left of the trace goes at once. */
    fun clear() { path.rewind(); count = 0 }

    private fun point(x: Float, y: Float, time: Long) {
        if (look.lastsMs <= 0) return
        if (count == xs.size) { xs = xs.copyOf(count * 2); ys = ys.copyOf(count * 2); at = at.copyOf(count * 2) }
        xs[count] = x; ys[count] = y; at[count++] = time
    }

    /** [held]: the finger is still down; a fading trace also ends in its own time after that. */
    fun draw(c: Canvas, held: Boolean) {
        matrix.setScale(bounds.width() + 1f, bounds.height() + 1f)
        matrix.postTranslate(bounds.left, bounds.top)
        shader.setLocalMatrix(matrix)
        if (look.lastsMs > 0) { if (count > 1) trace(c); return }
        if (!held) return
        if (look.glow > 0) { glow.alpha = 255 * look.glow / 100; c.drawPath(path, glow) }
        c.drawPath(path, stroke)
    }

    private fun trace(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        for (p in pieces) p.rewind()
        var last = -1
        for (i in 1 until count) {
            val left = 1f - (now - at[i]).toFloat() / look.lastsMs
            if (left <= 0f) continue
            val k = (left * STEPS).toInt().coerceIn(0, STEPS - 1)
            if (k != last) { pieces[k].moveTo(xs[i - 1], ys[i - 1]); last = k }
            pieces[k].lineTo(xs[i], ys[i])
        }
        if (last < 0) return
        for (k in 0 until STEPS) if (look.glow > 0 && !pieces[k].isEmpty) {
            glow.alpha = 255 * look.glow * (k + 1) / (100 * STEPS)
            c.drawPath(pieces[k], glow)
        }
        for (k in 0 until STEPS) if (!pieces[k].isEmpty) {
            stroke.alpha = 255 * (k + 1) / STEPS
            stroke.strokeWidth = look.width * d * (0.4f + 0.6f * (k + 1) / STEPS)
            c.drawPath(pieces[k], stroke)
        }
        view.postInvalidateOnAnimation()
    }

    private companion object {
        /** So many levels from the finger to the end of the trace. */
        const val STEPS = 16
    }
}
