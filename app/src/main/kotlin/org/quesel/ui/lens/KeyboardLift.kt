package org.quesel.ui.lens

import android.view.View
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
 * does it open fully instead.
 */
internal class KeyboardLift(private val activity: LensActivity) {
    private var ime = 0
    private var lift = 0f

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
            val loc = IntArray(2).also { field.getLocationInWindow(it) }
            // Where the field's bottom would be without the current lift.
            val bottom = loc[1] + field.height - sheetView.translationY
            val over = bottom + activity.dp(8) - (root.height - ime)
            val room = (sheetView.top - sheet.expandedOffset).toFloat()
            if (over > room) { set(0f); sheet.state = BottomSheetBehavior.STATE_EXPANDED; return }
            want = over.coerceAtLeast(0f)
        }
        set(want)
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
