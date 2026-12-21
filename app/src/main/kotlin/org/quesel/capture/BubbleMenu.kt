package org.quesel.capture

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import org.quesel.R
import org.quesel.core.capture.TileAction
import org.quesel.runSafely
import org.quesel.ui.serviceTheme
import org.quesel.ui.dp

/**
 * The bubble's long-press menu: a Material menu card of the actions configured for the three
 * tiles, beside the bubble. Taps on a row choose the action; a tap outside closes it.
 */
internal class BubbleMenu(private val svc: EdgeService) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val context: Context = serviceTheme(svc)
    private var root: View? = null

    /** False once the menu closed itself (a row or a tap outside), not only after [dismiss]. */
    val isShowing get() = root != null

    /**
     * Shows the menu beside [anchor]; [onAction] runs after the menu is gone. False when the
     * window could not be added, so the caller does not believe a menu is open.
     */
    fun show(anchor: Rect, actions: List<TileAction>, onAction: (TileAction) -> Unit): Boolean {
        dismiss()
        val inflater = LayoutInflater.from(context)
        val frame = OutsideTouchFrame(context).apply { setBackgroundColor(Color.TRANSPARENT) }
        // Inflate against the window's own host so the row has layout parameters from a real parent.
        val card = inflater.inflate(R.layout.bubble_menu, frame, false) as MaterialCardView
        val rows = card.findViewById<LinearLayout>(R.id.bubble_menu_rows)
        for (action in actions) {
            val row = inflater.inflate(R.layout.bubble_menu_row, rows, false) as TextView
            row.text = TileActions.label(svc, action)
            row.setOnClickListener { dismiss(); onAction(action) }
            rows.addView(row)
        }
        val width = context.dp(240)
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val height = card.measuredHeight
        val area = OverlayWindow.area(wm)
        val gap = context.dp(8)
        val left = (if (anchor.centerX() < area.centerX()) anchor.right + gap else anchor.left - width - gap)
            .coerceIn(area.left, (area.right - width).coerceAtLeast(area.left))
        val top = anchor.top.coerceIn(area.top, (area.bottom - height).coerceAtLeast(area.top))
        frame.addView(card, FrameLayout.LayoutParams(width, height))
        val lp = OverlayWindow.params(width, height, watchOutsideTouch = true, title = "Quesel bubble menu").apply {
            x = left
            y = top
        }
        if (logged("bubble menu") { wm.addView(frame, lp) }.isFailure) return false
        root = frame
        return true
    }

    fun dismiss() {
        root?.let { runSafely { wm.removeViewImmediate(it) } } // already gone: harmless
        root = null
    }

    /** A touch outside the menu closes it and still reaches the app underneath. */
    private inner class OutsideTouchFrame(base: Context) : FrameLayout(base) {
        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { dismiss(); return true }
            return super.dispatchTouchEvent(e)
        }
    }
}
