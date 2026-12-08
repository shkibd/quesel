package org.quesel.ui

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import com.google.android.material.color.MaterialColors

/**
 * The shared press feedback of the option rows: a ripple clipped to a rounded pill, so it stays
 * under a short word or label instead of spilling far around it.
 */
internal fun View.pillRipple(radiusDp: Int): RippleDrawable {
    val mask = GradientDrawable().apply {
        cornerRadius = radiusDp * resources.displayMetrics.density
        setColor(0xFFFFFFFF.toInt())
    }
    return RippleDrawable(
        ColorStateList.valueOf(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorControlHighlight, 0x1F000000)),
        null,
        mask,
    )
}
