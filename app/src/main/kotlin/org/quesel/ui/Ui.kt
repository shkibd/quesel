package org.quesel.ui

import android.content.Context
import android.view.View
import androidx.annotation.AttrRes
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar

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

/** How long a Snackbar without a button shows [text]: a whole sentence needs more than the short 1.5 s. */
internal fun snackTime(text: CharSequence): Int = if (text.length <= 30) Snackbar.LENGTH_SHORT else Snackbar.LENGTH_LONG

/**
 * With "Use Android's text classifier" off, selecting text in this view must not hand it to the
 * platform classifier either (Android's smart selection asks it on every selection).
 */
internal fun <T : android.widget.TextView> T.keepText(): T = apply {
    if (org.quesel.Prefs.textClassifier) return@apply
    setTextClassifier(android.view.textclassifier.TextClassifier.NO_OP)
}
