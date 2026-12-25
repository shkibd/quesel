package org.quesel.ui.lens

import android.view.View
import android.view.ViewGroup
import androidx.core.animation.doOnEnd
import org.quesel.Prefs
import org.quesel.R
import org.quesel.ui.Motion

/**
 * Lets this list row reach the height its new content needs over a moment instead of at once, so
 * the rows below slide along. [from] is the height it had, 0 for a row that was not there: that
 * one also fades in. [width] is the row's width, which a new row does not know yet.
 */
internal fun View.growRow(from: Int, width: Int) {
    (getTag(R.id.google_list) as? android.animation.Animator)?.cancel()
    val params = layoutParams
    params.height = ViewGroup.LayoutParams.WRAP_CONTENT
    if (width <= 0 || !Prefs.animations) return
    val to = heightAt(width)
    if (to == from) return
    if (from == 0) { alpha = 0f; animate().alpha(1f).setDuration(Motion.long2(context).toLong()).start() }
    params.height = from.coerceAtLeast(1) // a row without any height would not be laid out
    val growing = android.animation.ValueAnimator.ofInt(params.height, to)
    growing.duration = Motion.long2(context).toLong()
    growing.interpolator = Motion.standard(context) // the emphasized curve does most of the way at once
    growing.addUpdateListener { params.height = it.animatedValue as Int; requestLayout() }
    // Also when it is cut short: the content decides the height again.
    growing.doOnEnd { params.height = ViewGroup.LayoutParams.WRAP_CONTENT; requestLayout(); setTag(R.id.google_list, null) }
    setTag(R.id.google_list, growing)
    growing.start()
}

/** The height this view wants at [width]; its children are measured, too. */
internal fun View.heightAt(width: Int): Int {
    measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
    return measuredHeight
}

/** Lets this view fade out and in again and again, for something that is at work; off: it is fully there. */
internal fun View.pulse(on: Boolean) {
    (getTag(R.id.google_working) as? android.animation.Animator)?.cancel()
    setTag(R.id.google_working, null)
    alpha = 1f
    if (!on || !Prefs.animations) return
    val pulsing = android.animation.ObjectAnimator.ofFloat(this, View.ALPHA, 1f, PULSE_ALPHA)
    pulsing.duration = Motion.long2(context) * 2L
    pulsing.interpolator = Motion.standard(context)
    pulsing.repeatMode = android.animation.ValueAnimator.REVERSE
    pulsing.repeatCount = android.animation.ValueAnimator.INFINITE
    setTag(R.id.google_working, pulsing)
    pulsing.start()
}

private const val PULSE_ALPHA = 0.45f
