package org.quesel.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.View
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel

/**
 * The shared press feedback of the option rows: a ripple clipped to a rounded pill, so it stays
 * under a short word or label instead of spilling far around it.
 */
internal fun View.pillRipple(radiusDp: Int): RippleDrawable {
    val mask = MaterialShapeDrawable(ShapeAppearanceModel.builder()
        .setAllCornerSizes(context.dpF(radiusDp.toFloat()))
        .build()).apply {
        // A mask only needs an opaque shape; its colour is never drawn.
        fillColor = ColorStateList.valueOf(Color.WHITE)
    }
    return RippleDrawable(ColorStateList.valueOf(themeColor(androidx.appcompat.R.attr.colorControlHighlight)), null, mask)
}
