package org.quesel.capture

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.color.MaterialColors
import org.quesel.App
import org.quesel.Prefs

/**
 * The floating button: either a chat-head-like overlay bubble drawn by [EdgeService] (never as a
 * system alert window, no extra permission) or, when the Bubble style setting says so, a platform
 * bubble notification (see [SystemBubble]). Off by default.
 *
 * - Drag it anywhere; on release it flings or snaps to a side and the side and height are saved.
 * - A tap captures the screen and opens the overlay in the configured start mode.
 * - A long press opens a small menu with the actions configured for the Quick Settings tiles.
 * - While dragging, the dismiss target at the bottom turns the bubble off when it is dropped on.
 * - It hides while the overlay is open, in excluded apps, and in landscape when the triggers'
 *   "Hide in landscape" switch is on.
 *
 * The overlay bubble is removed before Quesel's own captures and while an assistant session is
 * shown. An OS-supplied assistant screenshot can still contain it if the system took the frame
 * before the session was shown; there is no way to remove it from an already-taken bitmap.
 */
class Bubble(private val svc: EdgeService) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private var window: BubbleWindow? = null
    private var menu: View? = null
    private var inOverlay = false
    private var inExcludedApp = false
    private var hiddenForShot = false
    private var shotTask: Runnable? = null
    private var reshowTask: Runnable? = null
    private var restoreTask: Runnable? = null

    /** (Re)builds the bubble from the current settings; safe to call repeatedly. */
    fun attach() {
        if (EdgeService.instance !== svc) return
        detach()
        if (!Prefs.bubbleOn) return
        if (svc.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            Prefs.edgeHideLandscape) return
        inExcludedApp = svc.foreground in Prefs.excludedApps
        if (Prefs.bubbleStyle == SystemBubble.STYLE) { updateVisibility(); return }
        addButton()
    }

    fun detach() {
        cancelTasks()
        dismissMenu()
        window?.detach(); window = null
        hiddenForShot = false
        SystemBubble.hide(svc)
    }

    private fun cancelTasks() {
        listOfNotNull(shotTask, reshowTask, restoreTask).forEach { App.main.removeCallbacks(it) }
        shotTask = null; reshowTask = null; restoreTask = null
    }

    /**
     * Removes the bubble before a capture; called for every capture path. Returns whether it was on
     * screen, so the caller waits for the window to leave the display only then.
     */
    fun hideForCapture(): Boolean {
        cancelTasks()
        hiddenForShot = true
        dismissMenu()
        if (Prefs.bubbleStyle == SystemBubble.STYLE) {
            val was = SystemBubble.shown()
            SystemBubble.hide(svc)
            return was
        }
        val was = window != null
        window?.detach(); window = null
        return was
    }

    /** Brings the bubble back shortly after a capture, unless the overlay is still covering it. */
    fun restoreAfterCapture() {
        restoreTask?.let { App.main.removeCallbacks(it) }
        val task = Runnable {
            restoreTask = null
            if (EdgeService.instance !== svc) return@Runnable
            hiddenForShot = false
            if (window == null) attach() else updateVisibility()
        }
        restoreTask = task
        App.main.postDelayed(task, RESTORE_MS)
    }

    private var hiddenForLock = false

    /** Hidden from screen-off until the user unlocks: it would float over the lock screen. */
    fun setLocked(locked: Boolean) {
        hiddenForLock = locked
        if (locked) dismissMenu()
        updateVisibility()
    }

    /** The overlay opened or closed: keep the bubble out of its way. */
    fun suspend(on: Boolean) {
        inOverlay = on
        if (on) dismissMenu()
        updateVisibility()
    }

    /** The app on screen changed; the bubble is hidden in excluded apps and the menu closed. */
    fun onForeground(pkg: String) {
        inExcludedApp = pkg in Prefs.excludedApps
        // Quesel's own windows (the menu itself) are not an app switch.
        if (pkg != svc.packageName) dismissMenu()
        updateVisibility()
    }

    private fun addButton() {
        val w = BubbleWindow(svc,
            onTap = { tap() },
            onLongPress = { showMenu() },
            onDismiss = { dismissed() },
        )
        w.show().let { if (it) window = w else w.detach() }
        updateVisibility()
    }

    /** The bubble was dropped on the dismiss target: turn the setting off and say how to undo. */
    private fun dismissed() {
        window?.detach(); window = null
        Prefs.put("bubble_on", false)
        Toast.makeText(svc, SystemBubble.OFF_MESSAGE, Toast.LENGTH_LONG).show()
    }

    /** A tap: capture in the configured start mode, with the bubble out of the frame. */
    private fun tap() = act(null)

    /** Captures with [action] (a tile action; null = the overlay's start mode). */
    private fun act(action: String?) {
        dismissMenu()
        shotTask?.let { App.main.removeCallbacks(it) }
        reshowTask?.let { App.main.removeCallbacks(it) }
        hiddenForShot = true
        updateVisibility()
        // Let one frame without the bubble reach the screen before the screenshot.
        val shot = Runnable {
            shotTask = null
            val service = EdgeService.instance
            if (service == null || service !== svc) {
                hiddenForShot = false; updateVisibility()
            } else {
                service.capture(action?.let { TileActions.mode(it) })
            }
            val reshow = Runnable { reshowTask = null; hiddenForShot = false; updateVisibility() }
            reshowTask = reshow
            App.main.postDelayed(reshow, RESHOW_MS)
        }
        shotTask = shot
        App.main.postDelayed(shot, HIDE_MS)
    }

    /** The long-press menu: the distinct actions configured for the three tiles. */
    private fun showMenu() {
        if (menu != null) return
        val anchor = window?.anchor() ?: return
        val actions = (1..3).map { Prefs.tileAction(it) }.distinct().filter { TileActions.mode(it) != null }
        if (actions.isEmpty()) return
        val a = BubbleWindow.area(wm)
        val width = (240 * density()).toInt()
        val rowH = (46 * density()).toInt()
        val pad = (6 * density()).toInt()
        val height = rowH * actions.size + pad * 2
        val gap = (8 * density()).toInt()
        val left = (if (anchor.centerX() < a.centerX()) anchor.right + gap else anchor.left - width - gap)
            .coerceIn(a.left, (a.right - width).coerceAtLeast(a.left))
        val top = anchor.top.coerceIn(a.top, (a.bottom - height).coerceAtLeast(a.top))
        val card = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = 16 * density()
                setColor(MaterialColors.getColor(svc, com.google.android.material.R.attr.colorSurface, Color.WHITE))
            }
            elevation = 8 * density()
        }
        for (action in actions) {
            card.addView(TextView(svc).apply {
                text = TileActions.label(svc, action)
                setTextColor(MaterialColors.getColor(svc, com.google.android.material.R.attr.colorOnSurface, Color.BLACK))
                textSize = 15f
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * density()).toInt(), 0, (14 * density()).toInt(), 0)
                isClickable = true
                setOnClickListener { dismissMenu(); act(action) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowH))
        }
        // Only the card is touchable: an outside tap dismisses the menu and still reaches the app.
        val root = object : FrameLayout(svc) {
            override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { dismissMenu(); return true }
                return super.dispatchTouchEvent(e)
            }
        }.apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { dismissMenu() }
            addView(card, FrameLayout.LayoutParams(width, height))
        }
        val lp = WindowManager.LayoutParams(width, height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            android.graphics.PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = left
            y = top
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
        runCatching { wm.addView(root, lp) }
        menu = root
    }

    private fun dismissMenu() {
        menu?.let { runCatching { wm.removeViewImmediate(it) } }
        menu = null
    }

    private fun density() = svc.resources.displayMetrics.density

    private fun updateVisibility() {
        val hidden = hiddenForShot || inOverlay || inExcludedApp || svc.foreground in Prefs.excludedApps ||
            (svc.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && Prefs.edgeHideLandscape)
        // Android's own bubbles stay off the lock screen by themselves.
        if (Prefs.bubbleStyle == SystemBubble.STYLE) {
            if (hidden || !Prefs.bubbleOn) SystemBubble.hide(svc) else SystemBubble.show(svc)
            return
        }
        window?.setHidden(hidden || hiddenForLock)
    }

    companion object {
        /** Wait for the frame after hiding the bubble; keep it out of the capture. */
        private const val HIDE_MS = 80L
        /** Show the bubble again even if the capture never opened the overlay. */
        private const val RESHOW_MS = 1500L
        /** After a capture from elsewhere: enough for the overlay to cover the bubble. */
        private const val RESTORE_MS = 400L
    }
}
