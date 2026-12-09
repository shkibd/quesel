package org.quesel.ui

import android.app.Activity
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import org.quesel.R
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The small floating toolbar just above the selected region, like the system's text-selection
 * bar: a compact rounded surface with an icon and a short label per action. It is a child of the
 * canvas host, so it follows the region when the screen slides up for the results panel; it
 * flips below the region when there is no room above and stays inside the band not covered by the
 * top controls and the panel.
 */
class SelectionMenu(private val activity: Activity, private val host: ViewGroup) {
    class Item(val label: String, val icon: Int, val enabled: Boolean = true, val run: () -> Unit)

    private val card = activity.layoutInflater.inflate(R.layout.menu_selection, host, false) as MaterialCardView
    private val row = card.findViewById<LinearLayout>(R.id.selection_menu_row)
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

    private fun itemView(item: Item): View =
        (activity.layoutInflater.inflate(R.layout.item_selection_action, row, false) as MaterialButton).apply {
            text = item.label
            setIconResource(item.icon)
            // A disabled action still reads as unavailable without changing the rows above/below it.
            alpha = if (item.enabled) 1f else 0.38f
            isEnabled = item.enabled
            if (item.enabled) setOnClickListener { item.run() }
        }

    private fun place() {
        val region = anchor ?: return
        if (host.width == 0 || host.height == 0) return
        val margin = activity.dp(8)
        if (!measured) {
            val maxWidth = (host.width - 2 * margin).coerceAtLeast(activity.dp(96))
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
        val gap = activity.dp(8)
        val x = (region.centerX() - w / 2f).roundToInt().coerceIn(margin, max(margin, host.width - w - margin))
        val (visibleTop, visibleBottom) = visibleBand(margin)
        var y = (region.top - h - gap).roundToInt()
        if (y < visibleTop) y = (region.bottom + gap).roundToInt()
        y = y.coerceIn(visibleTop, max(visibleTop, visibleBottom - h))
        // Moving by translation only: a slide of the panel must not request another layout.
        card.translationX = x.toFloat()
        card.translationY = y.toFloat()
    }

    /**
     * The host-local top and bottom a floating card may use: below the top controls, above the
     * panel and the keyboard. Both siblings draw over the canvas host, so the helpers cannot
     * place a card there from the region alone.
     */
    private fun visibleBand(margin: Int): Pair<Int, Int> {
        val root = host.parent as? ViewGroup ?: return margin to host.height - margin
        val hostLoc = IntArray(2).also { host.getLocationOnScreen(it) }
        var top = -hostLoc[1] // the screen's top edge in host coordinates
        root.findViewById<View>(R.id.top)?.takeIf { it.visibility == View.VISIBLE && it.alpha > 0f }?.let { bar ->
            val loc = IntArray(2).also { bar.getLocationOnScreen(it) }
            top = max(top, loc[1] - hostLoc[1] + bar.height)
        }
        var bottom = host.height
        root.findViewById<View>(R.id.sheet)?.takeIf { it.visibility == View.VISIBLE && it.alpha > 0f }?.let { sheet ->
            val loc = IntArray(2).also { sheet.getLocationOnScreen(it) }
            if (loc[1] < hostLoc[1] + host.height) bottom = minOf(bottom, loc[1] - hostLoc[1])
        }
        ViewCompat.getRootWindowInsets(root)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom?.let { ime ->
            if (ime > 0) bottom = minOf(bottom, root.height - ime - hostLoc[1])
        }
        return (top + margin) to (bottom - margin)
    }
}
