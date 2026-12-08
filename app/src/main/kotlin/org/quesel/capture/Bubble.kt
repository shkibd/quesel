package org.quesel.capture

import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.color.MaterialColors
import org.quesel.App
import org.quesel.Prefs
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The floating bubble: a small round button drawn by [EdgeService] as an accessibility overlay
 * window (never as a system alert window), off by default.
 *
 * - Drag it anywhere; on release it snaps to the nearest side and the side and height are saved.
 * - A tap captures the screen and opens the overlay in the configured start mode.
 * - A long press opens a small menu with the actions configured for the Quick Settings tiles.
 * - It hides while the overlay is open, in excluded apps, and in landscape when the triggers'
 *   "Hide in landscape" switch is on.
 *
 * Every window here is TYPE_ACCESSIBILITY_OVERLAY; no permission beyond the accessibility
 * service is involved. The bubble is removed before Quesel's own captures and while an assistant
 * session is shown. An OS-supplied assistant screenshot can still contain it if the system took
 * the frame before the session was shown; there is no way to remove it from an already-taken
 * bitmap.
 */
class Bubble(private val svc: EdgeService) {
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val d = svc.resources.displayMetrics.density
    private var button: TextView? = null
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
        if (svc.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
            Prefs.edgeHideLandscape) return
        inExcludedApp = svc.foreground in Prefs.excludedApps
        addButton()
    }

    fun detach() {
        cancelTasks()
        dismissMenu()
        button?.let { runCatching { wm.removeViewImmediate(it) } }
        button = null
        hiddenForShot = false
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
        val wasShown = button != null
        cancelTasks()
        hiddenForShot = true
        dismissMenu()
        button?.let { runCatching { wm.removeViewImmediate(it) } }
        button = null
        return wasShown
    }

    /** Brings the bubble back shortly after a capture, unless the overlay is still covering it. */
    fun restoreAfterCapture() {
        restoreTask?.let { App.main.removeCallbacks(it) }
        val task = Runnable {
            restoreTask = null
            if (EdgeService.instance !== svc) return@Runnable
            hiddenForShot = false
            if (button == null) attach() else updateVisibility()
        }
        restoreTask = task
        App.main.postDelayed(task, RESTORE_MS)
    }

    /** The overlay opened or closed: keep the bubble out of its way. */
    fun suspend(on: Boolean) {
        inOverlay = on
        updateVisibility()
    }

    /** The app on screen changed; the bubble is hidden in excluded apps. */
    fun onForeground(pkg: String) {
        inExcludedApp = pkg in Prefs.excludedApps
        if (inExcludedApp) dismissMenu()
        updateVisibility()
    }

    /** The display area not covered by the status/navigation bars or a display cutout. */
    private fun area(): Rect {
        val m = wm.currentWindowMetrics
        val i = m.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        return Rect(i.left, i.top, m.bounds.width() - i.right, m.bounds.height() - i.bottom)
    }

    private fun addButton() {
        val a = area()
        val size = (Prefs.bubbleSizeDp.coerceIn(40, 80) * d).toInt()
        val v = TextView(svc).apply {
            text = "Q"
            setTextColor(MaterialColors.getColor(svc, com.google.android.material.R.attr.colorOnPrimary, Color.WHITE))
            setTypeface(Typeface.DEFAULT_BOLD)
            textSize = 20f * size / (56 * d)
            gravity = Gravity.CENTER
            contentDescription = "Quesel"
            isClickable = true
            isLongClickable = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                val rgb = MaterialColors.getColor(svc, androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4.toInt()) and 0x00FFFFFF
                val alpha = (Prefs.bubbleOpacity.coerceIn(20, 100) * 255 / 100) shl 24
                setColor(rgb or alpha)
                setStroke((1.5f * d).toInt().coerceAtLeast(1), 0x40FFFFFF)
            }
            elevation = 4 * d
        }
        val lp = WindowManager.LayoutParams(size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            android.graphics.PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = if (Prefs.bubbleSide == "left") a.left else a.right - size
            y = a.top + (Prefs.bubblePos.coerceIn(0, 100) / 100f * (a.height() - size)).toInt()
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
        // Keep the system back gesture from stealing drags that start on the bubble.
        v.addOnLayoutChangeListener { view, l, t, r, b, _, _, _, _ ->
            view.systemGestureExclusionRects = listOf(Rect(0, 0, r - l, b - t))
        }

        val slop = ViewConfiguration.get(svc).scaledTouchSlop
        val longTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var moved = false; var longFired = false; var dragArea = a
        val longPress = Runnable {
            if (!moved) {
                longFired = true
                v.performLongClick()
            }
        }
        v.setOnClickListener { tap() }
        v.setOnLongClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showMenu()
            true
        }
        v.setOnTouchListener { _, e ->
            val p = v.layoutParams as WindowManager.LayoutParams
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y
                    moved = false; longFired = false; dragArea = area()
                    v.postDelayed(longPress, longTimeout)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true; v.removeCallbacks(longPress)
                    }
                    if (moved) {
                        p.x = (startX + dx).roundToInt().coerceIn(dragArea.left, (dragArea.right - p.width).coerceAtLeast(dragArea.left))
                        p.y = (startY + dy).roundToInt().coerceIn(dragArea.top, (dragArea.bottom - p.height).coerceAtLeast(dragArea.top))
                        runCatching { wm.updateViewLayout(v, p) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(longPress)
                    if (moved) snap(v, p) else if (!longFired && e.eventTime - e.downTime < longTimeout) v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> v.removeCallbacks(longPress)
            }
            true
        }
        runCatching { wm.addView(v, lp) }
        button = v
        updateVisibility()
    }

    /** Snaps to the nearest side and remembers the place as a percentage of the free height. */
    private fun snap(v: View, p: WindowManager.LayoutParams) {
        val a = area()
        val left = p.x + p.width / 2f < (a.left + a.right) / 2f
        p.x = if (left) a.left else (a.right - p.width).coerceAtLeast(a.left)
        p.y = p.y.coerceIn(a.top, (a.bottom - p.height).coerceAtLeast(a.top))
        runCatching { wm.updateViewLayout(v, p) }
        Prefs.put("bubble_side", if (left) "left" else "right")
        Prefs.put("bubble_pos", ((p.y - a.top) * 100f / (a.height() - p.height).coerceAtLeast(1)).roundToInt().coerceIn(0, 100))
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
        val anchor = button ?: return
        if (menu != null) return
        val actions = (1..3).map { Prefs.tileAction(it) }.distinct().filter { TileActions.mode(it) != null }
        if (actions.isEmpty()) return
        val a = area()
        val width = (240 * d).toInt()
        val rowH = (46 * d).toInt()
        val pad = (6 * d).toInt()
        val height = rowH * actions.size + pad * 2
        val ap = anchor.layoutParams as WindowManager.LayoutParams
        val gap = (8 * d).toInt()
        val left = (if (ap.x + ap.width / 2f < (a.left + a.right) / 2f) ap.x + ap.width + gap else ap.x - width - gap)
            .coerceIn(a.left, (a.right - width).coerceAtLeast(a.left))
        val top = ap.y.coerceIn(a.top, (a.bottom - height).coerceAtLeast(a.top))
        val card = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = 16 * d
                setColor(MaterialColors.getColor(svc, com.google.android.material.R.attr.colorSurface, Color.WHITE))
            }
            elevation = 8 * d
        }
        for (action in actions) {
            card.addView(TextView(svc).apply {
                text = TileActions.label(svc, action)
                setTextColor(MaterialColors.getColor(svc, com.google.android.material.R.attr.colorOnSurface, Color.BLACK))
                textSize = 15f
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
                isClickable = true
                setOnClickListener { dismissMenu(); act(action) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowH))
        }
        val root = FrameLayout(svc).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { dismissMenu() }
            addView(card, FrameLayout.LayoutParams(width, height).apply { leftMargin = left; topMargin = top })
        }
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            android.graphics.PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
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

    private fun updateVisibility() {
        val v = button ?: return
        val p = v.layoutParams as? WindowManager.LayoutParams ?: return
        val hidden = hiddenForShot || inOverlay || inExcludedApp || svc.foreground in Prefs.excludedApps
        p.flags = if (hidden) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        v.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        runCatching { wm.updateViewLayout(v, p) }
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
