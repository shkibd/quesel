package org.quesel.ui

import android.content.Context
import android.view.animation.PathInterpolator
import com.google.android.material.motion.MotionUtils

/**
 * Theme motion for service overlays. They have no activity transition to inherit from, so the
 * durations and easing come from the Material theme attributes the rest of the app uses.
 */
object Motion {
    fun short2(c: Context): Int = MotionUtils.resolveThemeDuration(c,
        com.google.android.material.R.attr.motionDurationShort2, 100)

    fun medium2(c: Context): Int = MotionUtils.resolveThemeDuration(c,
        com.google.android.material.R.attr.motionDurationMedium2, 300)

    fun long2(c: Context): Int = MotionUtils.resolveThemeDuration(c,
        com.google.android.material.R.attr.motionDurationLong2, 400)

    fun emphasized(c: Context) = MotionUtils.resolveThemeInterpolator(c,
        com.google.android.material.R.attr.motionEasingEmphasizedInterpolator, PathInterpolator(0.2f, 0f, 0f, 1f))

    fun standard(c: Context) = MotionUtils.resolveThemeInterpolator(c,
        com.google.android.material.R.attr.motionEasingStandardInterpolator, PathInterpolator(0.2f, 0f, 0f, 1f))
}
