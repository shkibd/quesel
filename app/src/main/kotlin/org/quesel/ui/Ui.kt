package org.quesel.ui

import android.content.Context
import android.view.View
import androidx.annotation.AttrRes
import com.google.android.material.color.MaterialColors

/**
 * Shared view helpers. Use these instead of a local `dp()` or a hard-coded colour: sizes follow
 * the display density, colours follow the theme (light, dark, black and custom backgrounds).
 */

/** [v] density-independent pixels in pixels. */
fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

/** [v] density-independent pixels in pixels, as a float (stroke widths, radii). */
fun Context.dpF(v: Float): Float = v * resources.displayMetrics.density

fun View.dp(v: Int): Int = context.dp(v)

/** A colour role of the view's theme, e.g. `com.google.android.material.R.attr.colorOnSurface`. */
fun View.themeColor(@AttrRes role: Int): Int = MaterialColors.getColor(this, role)

/** A colour role of the context's theme. */
fun Context.themeColor(@AttrRes role: Int): Int = MaterialColors.getColor(this, role, javaClass.simpleName)
