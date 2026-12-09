package org.quesel.ui.lens

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import org.quesel.Prefs
import org.quesel.ui.Theming
import org.quesel.ui.emphasizedEasing
import org.quesel.ui.motionDuration

/**
 * The animated layers over the frozen frame: the opening sweep, the reading glow or scan, the
 * busy shimmer and the capture appearance overlay. All painters and shaders are reused; only the
 * animators change their state.
 */
internal class LensEffects(private val view: View, private val primary: Int, private val tertiary: Int) {
    private val d = view.resources.displayMetrics.density

    /** 0..1 opening progress (1 = settled). */
    var introT = 1f
        private set
    private var effect: Theming.Overlay? = null

    var reading = false
        set(v) {
            if (field == v) return
            field = v
            readFade?.cancel()
            if (v && readStyle == "glow" && !readSpin.isStarted) readSpin.start()
            if (v && readStyle == "scan" && !shimmer.isStarted) shimmer.start()
            readFade = ValueAnimator.ofFloat(readT, if (v) 1f else 0f).apply {
                duration = if (v) 360 else 520
                addUpdateListener { readT = it.animatedValue as Float; view.invalidate() }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: Animator) {
                        if (!reading) { readSpin.cancel(); if (!busy) shimmer.cancel() }
                    }
                })
                start()
            }
        }
    var busy = false
        set(v) {
            field = v
            if (v) shimmer.start() else if (!reading || readStyle != "scan") shimmer.cancel()
            view.invalidate()
        }

    private var readT = 0f
    private val readStyle = Prefs.readingAnim
    private var readAngle = 0f
    private var readFade: ValueAnimator? = null
    private val readSpin = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 2600; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        addUpdateListener { readAngle = it.animatedValue as Float; view.invalidate() }
    }
    private val readPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val readMatrix = Matrix()
    private var readShader: SweepGradient? = null
    private val readBlur = BlurMaskFilter(8 * d, BlurMaskFilter.Blur.NORMAL)

    // Canvas shaders: literal white with alpha is the light band itself; theme roles are the accents.
    private var shimmerT = 0f
    private val shimmerPaint = Paint()
    private val shimmerMatrix = Matrix()
    private val shimmerShader = LinearGradient(0f, -60 * d, 0f, 0f, 0x00FFFFFF, 0x55FFFFFF, Shader.TileMode.CLAMP)
    private val screenShader = LinearGradient(0f, -120 * d, 0f, 0f, 0x00FFFFFF, -1, Shader.TileMode.CLAMP)
    private val sweepShader = LinearGradient(0f, -1f, 0f, 1f, intArrayOf(0, tertiary, primary, 0),
        floatArrayOf(0f, 0.45f, 0.6f, 1f), Shader.TileMode.CLAMP)
    private val shimmer = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1100; repeatCount = ValueAnimator.INFINITE
        addUpdateListener { shimmerT = it.animatedValue as Float; view.invalidate() }
    }

    /** Runs a 0..1 animation calling [set] on every frame (nothing with animations off). */
    fun fade(ms: Long = 340, interp: TimeInterpolator = DecelerateInterpolator(), set: (Float) -> Unit) {
        if (!Prefs.animations) return
        set(0f)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms; interpolator = interp
            addUpdateListener { set(it.animatedValue as Float); view.invalidate() }
        }.start()
    }

    /**
     * Opening animation: the filter and glow fade in over the unchanged screen while a soft
     * band in the accent colours sweeps up from the bottom edge, where the overlay was opened.
     */
    fun intro() = fade(view.context.motionDuration(com.google.android.material.R.attr.motionDurationLong2, 950), view.context.emphasizedEasing()) { introT = it }

    fun onSizeChanged(w: Int, h: Int) {
        effect?.release() // a rotation or IME resize replaces the bitmaps: free the old ones now
        effect = if (w > 0 && h > 0) Theming.Overlay(w, h).takeIf { !it.empty } else null
        readShader = null
    }

    /** Stops every animation and frees the effect bitmaps; called when the view goes away. */
    fun release() {
        readSpin.cancel(); readFade?.cancel(); shimmer.cancel()
        effect?.release(); effect = null
    }

    fun drawIntro(c: Canvas) {
        effect?.draw(c, introT)
        if (introT < 1f) drawSweep(c)
    }

    fun drawReading(c: Canvas) {
        if (readT <= 0f) return
        when (readStyle) {
            "glow" -> drawReadingGlow(c)
            "scan" -> drawScreenShimmer(c, readT)
        }
    }

    /** The shimmer band over the selected region while it is being read. */
    fun drawBusyBand(c: Canvas, r: RectF) {
        val y = r.top + r.height() * shimmerT
        shimmerMatrix.setTranslate(0f, y); shimmerShader.setLocalMatrix(shimmerMatrix)
        shimmerPaint.alpha = 255; shimmerPaint.shader = shimmerShader
        c.save(); c.clipRect(r); c.drawRect(r.left, y - 60 * d, r.right, y, shimmerPaint); c.restore()
    }

    /** The scan that runs down the whole screen while a read is in progress. */
    fun drawBusyScan(c: Canvas) = drawScreenShimmer(c)

    private fun drawScreenShimmer(c: Canvas, alpha: Float = 1f) {
        val y = view.height * shimmerT
        shimmerMatrix.setTranslate(0f, y); screenShader.setLocalMatrix(shimmerMatrix)
        shimmerPaint.alpha = (0x33 * alpha).toInt()
        shimmerPaint.shader = screenShader
        c.drawRect(0f, y - 120 * d, view.width.toFloat(), y, shimmerPaint)
    }

    private fun drawReadingGlow(c: Canvas) {
        val w = view.width.toFloat(); val h = view.height.toFloat()
        val sh = readShader ?: SweepGradient(w / 2, h / 2,
            intArrayOf(primary, tertiary, tertiary and 0x00FFFFFF, primary and 0x00FFFFFF, primary),
            floatArrayOf(0f, 0.22f, 0.5f, 0.78f, 1f)).also { readShader = it }
        readMatrix.setRotate(readAngle, w / 2, h / 2); sh.setLocalMatrix(readMatrix)
        readPaint.shader = sh
        val inset = 2 * d; val rad = 28 * d
        // A faint wide glow, then a thin line on top.
        readPaint.strokeWidth = 6 * d; readPaint.maskFilter = readBlur
        readPaint.alpha = (70 * readT).toInt()
        c.drawRoundRect(inset, inset, w - inset, h - inset, rad, rad, readPaint)
        readPaint.strokeWidth = 1.5f * d; readPaint.maskFilter = null
        readPaint.alpha = (150 * readT).toInt()
        c.drawRoundRect(inset, inset, w - inset, h - inset, rad, rad, readPaint)
    }

    private fun drawSweep(c: Canvas) {
        val band = view.height * 0.35f
        val y = view.height + band - (view.height + 2 * band) * introT // band centre, bottom to top
        val a = (kotlin.math.sin(Math.PI * introT) * 0x70).toInt().coerceIn(0, 255)
        shimmerMatrix.setScale(1f, band); shimmerMatrix.postTranslate(0f, y)
        sweepShader.setLocalMatrix(shimmerMatrix)
        shimmerPaint.alpha = a; shimmerPaint.shader = sweepShader
        c.drawRect(0f, y - band, view.width.toFloat(), y + band, shimmerPaint)
    }
}
