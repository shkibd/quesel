package org.quesel.ui

import android.content.Context
import android.view.animation.DecelerateInterpolator
import androidx.annotation.AttrRes
import android.view.animation.PathInterpolator
import com.google.android.material.motion.MotionUtils

/**
 * Theme motion for service overlays. They have no activity transition to inherit from, so the
 * durations and easing come from the Material theme attributes the rest of the app uses.
 */
object Motion {
    fun short1(c: Context): Int = MotionUtils.resolveThemeDuration(c,
        com.google.android.material.R.attr.motionDurationShort1, 50)

    fun short2(c: Context): Int = MotionUtils.resolveThemeDuration(c,
        com.google.android.material.R.attr.motionDurationShort2, 100)

    fun short4(c: Context): Int = MotionUtils.resolveThemeDuration(c,
        com.google.android.material.R.attr.motionDurationShort4, 200)

    fun medium2(c: Context): Int = MotionUtils.resolveThemeDuration(c,
        com.google.android.material.R.attr.motionDurationMedium2, 300)

    fun long2(c: Context): Int = MotionUtils.resolveThemeDuration(c,
        com.google.android.material.R.attr.motionDurationLong2, 400)

    fun emphasized(c: Context) = MotionUtils.resolveThemeInterpolator(c,
        com.google.android.material.R.attr.motionEasingEmphasizedInterpolator, PathInterpolator(0.2f, 0f, 0f, 1f))

    /** For what answers a touch: it moves at once and settles slowly. */
    fun emphasizedDecelerate(c: Context) = MotionUtils.resolveThemeInterpolator(c,
        com.google.android.material.R.attr.motionEasingEmphasizedDecelerateInterpolator, PathInterpolator(0.05f, 0.7f, 0.1f, 1f))

    fun standard(c: Context) = MotionUtils.resolveThemeInterpolator(c,
        com.google.android.material.R.attr.motionEasingStandardInterpolator, PathInterpolator(0.2f, 0f, 0f, 1f))
}

/**
 * Theme motion for the overlay, in one place. A duration or easing in overlay code comes from
 * here (the same Material attributes the service overlays use) instead of a magic number.
 */
internal fun Context.motionDuration(@AttrRes role: Int, fallback: Int): Long =
    MotionUtils.resolveThemeDuration(this, role, fallback).toLong()

internal fun Context.motionEasing(@AttrRes role: Int, fallback: android.animation.TimeInterpolator): android.animation.TimeInterpolator =
    MotionUtils.resolveThemeInterpolator(this, role, fallback)

/** The M3 emphasized curve, used as the fallback when the theme does not resolve one. */
internal val EmphasizedFallback = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

/** Material's standard decelerate curve, for content entering. */
internal val DecelerateFallback = DecelerateInterpolator()

internal fun Context.emphasizedEasing(): android.animation.TimeInterpolator =
    motionEasing(com.google.android.material.R.attr.motionEasingEmphasizedInterpolator, EmphasizedFallback)
