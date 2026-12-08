package org.quesel.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The small floating toolbar just above the selected region, like the system's text-selection
 * bar: a compact rounded surface with an icon and a short label per action. It is a child of the
 * canvas host, so it follows the region when the screen slides up for the results panel; it
 * flips below the region when there is no room above and stays inside the visible screen.
 */
class SelectionMenu(private val activity: Activity, private val host: ViewGroup) {
    class Item(val label: String, val icon: Int, val enabled: Boolean = true, val run: () -> Unit)

    private val row = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(2), dp(4), dp(2))
    }
    private val card = MaterialCardView(activity).apply {
        radius = dp(12).toFloat()
        cardElevation = dp(6).toFloat()
        strokeWidth = 0
        setCardBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh))
        addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private var anchor: RectF? = null
    /** The current items were measured and given their layout size. */
    private var measured = false

    /** Shows [items] above [region] (canvas-host coordinates), replacing the previous toolbar. */
    fun show(region: RectF, items: List<Item>) {
        anchor = RectF(region)
        row.removeAllViews()
        for (item in items) row.addView(itemView(item))
        measured = false
        if (card.parent == null) host.addView(card, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.post { place() }
    }

    /** Places the toolbar again after the canvas host moved for the results panel. */
    fun reposition() {
        if (card.parent != null) place()
    }

    fun hide() {
        anchor = null
        if (card.parent != null) host.removeView(card)
    }

    private fun itemView(item: Item): View {
        val label = TextView(activity).apply {
            val out = android.util.TypedValue()
            activity.theme.resolveAttribute(com.google.android.material.R.attr.textAppearanceLabelMedium, out, true)
            if (out.resourceId != 0) setTextAppearance(out.resourceId)
            text = item.label
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
            setPadding(dp(6), 0, 0, 0)
            isSingleLine = true
        }
        val icon = ImageView(activity).apply {
            setImageResource(item.icon)
            imageTintList = ColorStateList.valueOf(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(12), dp(8))
            addView(icon)
            addView(label)
            alpha = if (item.enabled) 1f else 0.38f
            isClickable = item.enabled
            isFocusable = item.enabled
            if (item.enabled) {
                background = pillRipple(8)
                setOnClickListener { item.run() }
            }
        }
    }

    private fun place() {
        val region = anchor ?: return
        if (host.width == 0 || host.height == 0) return
        val margin = dp(8)
        if (!measured) {
            val maxWidth = (host.width - 2 * margin).coerceAtLeast(dp(96))
            card.measure(
                View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val params = card.layoutParams as FrameLayout.LayoutParams
            if (params.width != card.measuredWidth || params.height != card.measuredHeight) {
                params.width = card.measuredWidth
                params.height = card.measuredHeight
                card.layoutParams = params
            }
            measured = true
        }
        val w = card.measuredWidth
        val h = card.measuredHeight
        val gap = dp(8)
        val x = (region.centerX() - w / 2f).roundToInt().coerceIn(margin, max(margin, host.width - w - margin))
        // The canvas host slides up for the panel: its visible top is -translationY.
        val visibleTop = (-host.translationY).toInt() + margin
        val visibleBottom = host.height - margin
        var y = (region.top - h - gap).roundToInt()
        if (y < visibleTop) y = (region.bottom + gap).roundToInt()
        y = y.coerceIn(visibleTop, max(visibleTop, visibleBottom - h))
        // Moving by translation only: a slide of the panel must not request another layout.
        card.translationX = x.toFloat()
        card.translationY = y.toFloat()
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
}
