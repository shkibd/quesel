package org.quesel.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import kotlin.math.max
import kotlin.math.roundToInt
import org.quesel.Prefs

/**
 * A compact floating row of actions just above the selected region, over the frozen screen.
 * It is a child of the canvas host, so it follows the region when the screen slides up for the
 * results panel. Long rows scroll sideways instead of running off the screen.
 */
class SelectionMenu(private val activity: Activity, private val host: ViewGroup) {
    class Item(val label: String, val icon: Int, val run: () -> Unit)

    private val row = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), 0, dp(4), 0)
    }
    private val scroller = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private val card = MaterialCardView(activity).apply {
        radius = dp(24).toFloat()
        cardElevation = dp(4).toFloat()
        strokeWidth = 0
        setCardBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh))
        addView(scroller, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private var anchor: RectF? = null

    /** Shows [items] above [region] (canvas-host coordinates), replacing the previous row. */
    fun show(region: RectF, items: List<Item>) {
        anchor = RectF(region)
        row.removeAllViews()
        if (Prefs.compactOptions) {
            for ((i, item) in items.withIndex()) {
                if (i > 0) row.addView(text("|", com.google.android.material.R.attr.colorOutline).apply {
                    isClickable = false
                    setPadding(0, dp(10), 0, dp(10))
                })
                row.addView(text(item.label, com.google.android.material.R.attr.colorOnSurface).apply {
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    setOnClickListener { item.run() }
                })
            }
        } else {
            for (item in items) row.addView(Chip(activity, null, com.google.android.material.R.attr.chipStyle).apply {
                text = item.label
                setChipIconResource(item.icon)
                isChipIconVisible = true
                chipIconTint = ColorStateList.valueOf(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
                setEnsureMinTouchTargetSize(false)
                setOnClickListener { item.run() }
            })
        }
        if (card.parent == null) host.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.post { place() }
    }

    private fun text(label: String, colorAttr: Int): TextView {
        val tv = TextView(activity)
        val out = android.util.TypedValue()
        activity.theme.resolveAttribute(com.google.android.material.R.attr.textAppearanceLabelLarge, out, true)
        if (out.resourceId != 0) tv.setTextAppearance(out.resourceId)
        tv.text = label
        tv.setTextColor(MaterialColors.getColor(tv, colorAttr))
        tv.isClickable = true
        return tv
    }

    fun hide() {
        anchor = null
        if (card.parent != null) host.removeView(card)
    }

    private fun place() {
        val region = anchor ?: return
        if (host.width == 0 || host.height == 0) return
        val margin = dp(8)
        val maxWidth = (host.width - 2 * margin).coerceAtLeast(dp(96))
        card.measure(
            View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val w = card.measuredWidth
        val h = card.measuredHeight
        card.layoutParams = (card.layoutParams as FrameLayout.LayoutParams).apply { width = w; height = h }
        val gap = dp(8)
        val x = (region.centerX() - w / 2f).roundToInt().coerceIn(margin, max(margin, host.width - w - margin))
        // The canvas host slides up to keep the selection above the panel: its visible top is -translationY.
        val visibleTop = (-host.translationY).toInt() + margin
        var y = (region.top - h - gap).roundToInt()
        if (y < visibleTop) y = (region.bottom + gap).roundToInt()
        y = y.coerceIn(visibleTop, max(visibleTop, host.height - h - margin))
        card.x = x.toFloat()
        card.y = y.toFloat()
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()
}
