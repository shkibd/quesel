package org.quesel.capture

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import org.quesel.runSafely
import org.quesel.ui.Motion
import org.quesel.ui.serviceTheme

/**
 * The short rise of a new pin: the selected crop starts exactly where the frozen screen showed
 * it, lifts a little and shrinks into the floating pin's window. It is an untouchable
 * accessibility overlay, so it sits above the LensActivity but is removed before the real pin.
 */
internal class PinReveal(
    private val service: EdgeService,
    private val bitmap: Bitmap,
    private val from: RectF,
    private val to: RectF,
    private val onDone: () -> Unit,
) {
    private val wm = service.wm
    private val d = service.resources.displayMetrics.density
    private val context = serviceTheme(service)
    private val view = Ghost(service)
    private var animator: ValueAnimator? = null
    private var closed = false

    /** Adds the overlay and starts the animation; false when the window could not be added. */
    fun start(): Boolean {
        val lp = OverlayWindow.params(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            touchable = false, title = "Quesel pin",
        )
        if (logged("pin reveal") { wm.addView(view, lp) }.isFailure) return false
        val a = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.medium2(context).toLong()
            interpolator = Motion.emphasized(context)
            addUpdateListener { view.progress = it.animatedValue as Float; view.invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = finish()
            })
        }
        animator = a
        a.start()
        return true
    }

    fun setVisible(on: Boolean) {
        if (!closed) view.visibility = if (on) View.VISIBLE else View.INVISIBLE
    }

    /** Stops without a pin; used when the service goes away or the screen rotates. */
    fun cancel() {
        if (closed) return
        closed = true
        animator?.cancel()
        animator = null
        runSafely { wm.removeViewImmediate(view) } // already gone: harmless
    }

    /** Jumps to the end, showing the pin. */
    fun finishNow() = finish()

    private fun finish() {
        if (closed) return
        closed = true
        animator = null
        runSafely { wm.removeViewImmediate(view) } // already gone: harmless
        onDone()
    }

    private inner class Ghost(c: Context) : View(c) {
        var progress = 0f
        private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // White over an arbitrary screenshot, where no theme role can be guaranteed to contrast.
            style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = 0xCCFFFFFF.toInt()
        }
        private val path = Path()
        private val rect = RectF()
        private val dest = RectF()
        private val shadowRect = RectF()

        override fun onDraw(c: Canvas) {
            val t = progress
            // The crop lifts slightly first, then shrinks into the final pin.
            val grow = if (t < 0.3f) 0.06f * t / 0.3f else 0.06f * (1f - (t - 0.3f) / 0.7f)
            val cx = from.centerX() + (to.centerX() - from.centerX()) * t
            val cy = from.centerY() + (to.centerY() - from.centerY()) * t
            val startW = from.width() * (1f + grow)
            val startH = from.height() * (1f + grow)
            val w = startW + (to.width() - startW) * t
            val h = startH + (to.height() - startH) * t
            if (w <= 0f || h <= 0f) return
            rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            val radius = pinRadius(rect, d)

            // A soft shadow under the lifted crop, gone by the time the pin lands.
            val fade = 1f - ((t - 0.75f) / 0.25f).coerceIn(0f, 1f)
            shadowRect.set(rect); shadowRect.offset(0f, 2 * d * (1f - t) + 1 * d)
            shadow.color = (0x55 * fade).toInt() shl 24
            c.drawRoundRect(shadowRect, radius, radius, shadow)

            drawPinCrop(c, bitmap, rect, path, radius, bmpPaint, border, dest)
        }
    }


}
