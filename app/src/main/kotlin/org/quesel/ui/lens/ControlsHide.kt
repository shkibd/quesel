package org.quesel.ui.lens

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.button.MaterialButton
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.settings.PullAction
import org.quesel.ui.LensActivity
import org.quesel.ui.dp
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
    private val controls = ArrayList<View>(4)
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
        // The bar's parts fade, never the bar itself: its own show and hide animation belongs to
        // [PanelController], and cancelling that would leave a bar that never finishes hiding.
        if (activity.findViewById<View>(R.id.float_bar).visibility == View.VISIBLE) {
            add(activity.findViewById(R.id.float_row))
            // With the bottom arrow set to hide the controls, the arrow itself stays reachable (and
            // points up) so a tap on it, or anywhere else, can bring the rest back.
            if (Prefs.pullAction != PullAction.HIDE_CONTROLS) add(activity.findViewById(R.id.float_pull))
        }
        // The expanded panel is the user's main surface; only its collapsed strip covers text.
        if (activity.sheet.state == BottomSheetBehavior.STATE_COLLAPSED) add(activity.findViewById(R.id.sheet))
        for (v in controls) {
            v.animate().cancel()
            ViewCompat.setImportantForAccessibility(v, ViewCompat.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        }
        fade(0f)
        installGuard()
        activity.syncPullArrow(hidden = true, animate = true)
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
        activity.syncPullArrow(hidden = false, animate = true)
        if (announce && !activity.isFinishing && !activity.isDestroyed) {
            root.announceForAccessibility(activity.getString(R.string.ov_controls_shown))
        }
    }

    /** The bottom arrow's own click: hide, or restore the controls through TalkBack while hidden. */
    fun toggle() { if (hidden) show(true) else hide() }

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
                if (dragging) replay(e) // the frozen screen saw it start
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
internal fun LensActivity.hideControls() = controlsHide().hide()

/** The bottom arrow's click: hide the controls, or show them when TalkBack activates it while hidden. */
internal fun LensActivity.toggleControls() = controlsHide().toggle()

private fun LensActivity.controlsHide(): ControlsHide {
    val root = findViewById<ViewGroup>(R.id.root)
    return root.getTag(R.id.controls_hide) as? ControlsHide
        ?: ControlsHide(this).also { root.setTag(R.id.controls_hide, it) }
}

/**
 * Gives the bottom arrow's touch area its [height]. What is seen of the button is a flat strip just
 * under the bar, with the arrow in the middle of it.
 */
internal fun LensActivity.placePullArrow(height: Int) {
    val top = dp(4); val flat = dp(20)
    findViewById<MaterialButton>(R.id.float_pull).apply {
        updateLayoutParams { this.height = height }
        insetTop = top; insetBottom = height - top - flat
        // The icon is centred between the paddings.
        updatePadding(top = 0, bottom = height - 2 * top - flat)
    }
}

/**
 * The bottom arrow's icon and description. It points up for the panel action (as before) and
 * points down to hide the controls; while they are hidden it points up again to say so.
 */
internal fun LensActivity.syncPullArrow(hidden: Boolean = false, animate: Boolean = false) {
    if (!Prefs.floatingBar) return
    val hideMode = Prefs.pullAction == PullAction.HIDE_CONTROLS
    findViewById<MaterialButton>(R.id.float_pull).apply {
        // ic_pull_toggle turns with its level: 0 points up, 10000 down.
        val target = if (hideMode && !hidden) 10_000 else 0
        (getTag(R.id.pull_flip) as? android.animation.ValueAnimator)?.cancel()
        val icon = icon
        val duration = if (animate && Prefs.animations) motionDuration(com.google.android.material.R.attr.motionDurationMedium2, 300) else 0L
        if (icon == null || duration == 0L) icon?.level = target
        else setTag(R.id.pull_flip, android.animation.ValueAnimator.ofInt(icon.level, target).apply {
            this.duration = duration
            interpolator = emphasizedEasing()
            addUpdateListener { icon.level = it.animatedValue as Int }
            start()
        })
        contentDescription = getString(when {
            hideMode && hidden -> R.string.ov_show_controls
            hideMode -> R.string.ov_hide_controls
            else -> R.string.ov_open_panel
        })
    }
}
