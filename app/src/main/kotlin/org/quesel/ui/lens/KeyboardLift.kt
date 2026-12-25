package org.quesel.ui.lens

import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.R
import org.quesel.ui.LensActivity
import org.quesel.ui.dp
import org.quesel.ui.emphasizedEasing
import org.quesel.ui.motionDuration

/**
 * Keeps the panel's search field above the keyboard. The overlay window does not resize for the
 * keyboard, so the panel is lifted by just the part the keyboard would cover, and settles back
 * when the keyboard closes. Only if lifting would push the panel past where the full panel stops
 * does it open fully instead. Pulling the panel down puts the keyboard away.
 */
internal class KeyboardLift(private val activity: LensActivity) {
    private var ime = 0
    private var lift = 0f
    /** The panel's top when the user started dragging it (-1: not dragging). */
    private var dragTop = -1

    init {
        // The sheet's behavior slides the sheet with the keyboard's animation and leaves it at
        // translation 0 when that ends, which undid the lift whenever the keyboard opened on a
        // settled panel. It is installed on the sheet's first layout; the window never resizes
        // for the keyboard, so that animation has nothing to follow here.
        activity.sheetView.doOnLayout { ViewCompat.setWindowInsetsAnimationCallback(it, null) }
    }

    /** The keyboard's height from the window insets (0 when it is closed). */
    fun onIme(bottom: Int) {
        if (bottom == ime) return
        ime = bottom
        activity.findViewById<View>(R.id.root).post { fit() }
    }

    /** Recomputes the lift, e.g. after the panel settled at another height. */
    fun fit() {
        if (!activity.sheetReady || activity.closing) return
        val sheet = activity.sheet
        if (sheet.state == BottomSheetBehavior.STATE_DRAGGING || sheet.state == BottomSheetBehavior.STATE_SETTLING) return
        val sheetView = activity.sheetView
        val field = activity.queryField
        var want = 0f
        if (ime > 0 && field.hasFocus() && sheet.state != BottomSheetBehavior.STATE_HIDDEN) {
            val root = activity.findViewById<View>(R.id.root)
            val hint = activity.findViewById<View>(R.id.query_hint)?.takeIf { it.isVisible }
            val layout = hint ?: activity.findViewById<View>(R.id.query_layout) ?: field
            val loc = IntArray(2).also { layout.getLocationInWindow(it) }
            val height = if (layout.height > 0) layout.height else field.height
            // Where the field, or its hint below it, would end without the current lift.
            val bottom = loc[1] + height - sheetView.translationY
            val over = bottom + activity.dp(8) - (root.height - ime)
            val room = (sheetView.top - sheet.expandedOffset).toFloat()
            if (over > room) { set(0f); sheet.state = BottomSheetBehavior.STATE_EXPANDED; return }
            want = over.coerceAtLeast(0f)
        }
        set(want)
    }

    /** The sheet's state changed: a drag remembers where it started. */
    fun onState(state: Int) {
        dragTop = if (state == BottomSheetBehavior.STATE_DRAGGING) activity.sheetView.top else -1
    }

    /** The sheet moved: a drag that pulls it down closes the keyboard. */
    fun onSlide() {
        if (dragTop < 0 || ime == 0 || !activity.sheetReady) return
        if (activity.sheetView.top - dragTop <= ViewConfiguration.get(activity).scaledTouchSlop) return
        dragTop = -1
        val field = activity.queryField
        activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
    }

    private fun set(want: Float) {
        if (want == lift) return
        lift = want
        val v = activity.sheetView
        v.animate().cancel()
        v.animate().translationY(-want)
            .setDuration(activity.motionDuration(com.google.android.material.R.attr.motionDurationMedium2, 300))
            .setInterpolator(activity.emphasizedEasing())
            .withEndAction { if (activity.selection.hasReveal()) activity.selection.follow() }
            .start()
    }
}
