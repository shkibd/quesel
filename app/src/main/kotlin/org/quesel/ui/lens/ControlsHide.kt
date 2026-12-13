package org.quesel.ui.lens

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.Prefs
import org.quesel.R
import org.quesel.ui.LensActivity
import org.quesel.ui.emphasizedEasing
import org.quesel.ui.motionDuration
import kotlin.math.hypot

/**
 * Lets the user see the frozen screen without the overlay's controls. The next tap brings them
 * back and only that; a selection gesture stays usable and brings them back when it ends.
 * TalkBack reaches the same through an action on the root; both changes are announced.
 */
class ControlsHide(private val activity: LensActivity) {
    private val root = activity.findViewById<ViewGroup>(R.id.root)
    private val controls = ArrayList<View>(3)
    private var hidden = false
    private var guard: View? = null
    private var down: MotionEvent? = null
    private var dragging = false

    private val showAction = AccessibilityNodeInfoCompat.AccessibilityActionCompat(
        R.id.controls_hide, activity.getString(R.string.ov_show_controls),
    )

    fun hide() {
        if (hidden || activity.isFinishing) return
        hidden = true
        controls.clear()
        add(activity.findViewById(R.id.top))
        add(activity.findViewById(R.id.float_bar))
        // The expanded panel is the user's main surface; only its collapsed strip covers text.
        if (activity.sheet.state == BottomSheetBehavior.STATE_COLLAPSED) add(activity.findViewById(R.id.sheet))
        for (v in controls) {
            v.animate().cancel()
            ViewCompat.setImportantForAccessibility(v, ViewCompat.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        }
        fade(0f)
        installGuard()
        val label = activity.getString(R.string.ov_show_controls)
        ViewCompat.replaceAccessibilityAction(root, showAction, label) { _, _ -> show(true); true }
        root.announceForAccessibility(activity.getString(R.string.ov_controls_hidden))
    }

    fun show(announce: Boolean) {
        if (!hidden) return
        hidden = false
        down?.recycle(); down = null; dragging = false
        guard?.let { root.removeView(it) }; guard = null
        ViewCompat.removeAccessibilityAction(root, R.id.controls_hide)
        for (v in controls) ViewCompat.setImportantForAccessibility(v, ViewCompat.IMPORTANT_FOR_ACCESSIBILITY_AUTO)
        fade(1f)
        controls.clear()
        if (announce && !activity.isFinishing && !activity.isDestroyed) {
            root.announceForAccessibility(activity.getString(R.string.ov_controls_shown))
        }
    }

    private fun add(v: View?) {
        if (v != null && v.visibility == View.VISIBLE) controls.add(v)
    }

    /** The controls fade with the theme's medium duration and emphasized easing; no jump without animations. */
    private fun fade(to: Float) {
        val duration = if (Prefs.animations) activity.motionDuration(com.google.android.material.R.attr.motionDurationMedium2, 300) else 0L
        for (v in controls) {
            v.animate().cancel()
            if (duration == 0L) v.alpha = to
            else v.animate().alpha(to).setDuration(duration).setInterpolator(activity.emphasizedEasing()).start()
        }
    }

    /**
     * A full-screen touch catcher above the (now transparent) controls. A tap is swallowed and
     * only brings them back; a drag is replayed to the frozen screen, so selecting still works.
     */
    private fun installGuard() {
        if (guard != null) return
        val g = View(activity)
        g.isClickable = true
        ViewCompat.setImportantForAccessibility(g, ViewCompat.IMPORTANT_FOR_ACCESSIBILITY_NO)
        g.setOnTouchListener { _, e -> touch(e) }
        root.addView(g, CoordinatorLayout.LayoutParams(-1, -1))
        guard = g
    }

    private fun touch(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down?.recycle()
                down = MotionEvent.obtain(e)
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val start = down ?: return true
                if (!dragging && hypot(e.x - start.x, e.y - start.y) > android.view.ViewConfiguration.get(activity).scaledTouchSlop) {
                    dragging = true
                    replay(start)
                }
                if (dragging) replay(e)
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) replay(e)
                down?.recycle(); down = null; dragging = false
                // The selection's panel work started in the replay; show the controls afterwards.
                root.post { show(true) }
            }
            MotionEvent.ACTION_CANCEL -> {
                down?.recycle(); down = null; dragging = false
                show(false)
            }
        }
        return true
    }

    private fun replay(e: MotionEvent) {
        val copy = MotionEvent.obtain(e)
        activity.lens.dispatchTouchEvent(copy)
        copy.recycle()
    }
}

/** Hides the overlay's controls; the same instance restores them on the next tap. */
internal fun LensActivity.hideControls() {
    val root = findViewById<ViewGroup>(R.id.root)
    val control = (root.getTag(R.id.controls_hide) as? ControlsHide)
        ?: ControlsHide(this).also { root.setTag(R.id.controls_hide, it) }
    control.hide()
}
