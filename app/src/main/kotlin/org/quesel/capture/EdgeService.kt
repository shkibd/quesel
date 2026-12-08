package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import com.google.android.material.color.MaterialColors
import org.quesel.App
import org.quesel.Prefs
import kotlin.math.abs

/**
 * Screen-edge triggers ([Triggers]): strips on any edge, opened by a long press, a double tap or
 * a swipe in.
 * - Reads window content only at the moment of a capture, and only with "Use the apps' own text"
 *   on (see [ScreenText]); subscribes to window-change events only while an app exclusion list
 *   is configured.
 * - Idle cost: only the overlay windows (strips and optionally the bubble), no threads or timers.
 * - A quick tap on the strip is re-injected underneath (dispatchGesture) so apps keep working.
 */
class EdgeService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {
    internal lateinit var wm: WindowManager
    private val handles = ArrayList<View>(); internal var bubble: Bubble? = null
    /** The hold that fired opens at the threshold (see [release]). */
    private var openOnHold = true
    internal var foreground = ""
    private var lastShot = 0L
    // The launcher's own bottom-edge gesture handling also sees the hold and, on release, may bring
    // the previous app back on top of the overlay. "Open on hold" opens at the threshold and, after
    // release, brings the overlay back to the front if that happened; "open on release" captures at
    // the threshold but opens only after the finger is lifted.
    private var holding = false
    private var suspended = false
    private var held: Bitmap? = null
    private var heldSource = ""
    private var heldMode: String? = null
    /** Set when a hold is cancelled before its screenshot arrives: that screenshot is dropped. */
    private var dropPending = false

    override fun onServiceConnected() {
        instance = this
        wm = getSystemService(WindowManager::class.java); bubble = Bubble(this)
        Prefs.sp.registerOnSharedPreferenceChangeListener(this)
        applyEventFilter()
        attach()
    }

    override fun onDestroy() {
        instance = null
        held?.recycle(); held = null; Pins.clear()
        Prefs.sp.unregisterOnSharedPreferenceChangeListener(this)
        bubble?.detach(); bubble = null; detach()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) e.packageName?.let { foreground = it.toString(); bubble?.onForeground(foreground) }
    }

    override fun onInterrupt() = Unit

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        if (key == null || key.startsWith("edge_") || key.startsWith("trig_") || key == "triggers" || key.startsWith("bubble_")) { applyEventFilter(); attach() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig); attach(); Pins.onConfigurationChanged()
    }
    override fun onUnbind(intent: Intent?): Boolean = run { Pins.clear(); super.onUnbind(intent) }

    private fun applyEventFilter() {
        serviceInfo = serviceInfo?.apply {
            eventTypes = if (Prefs.excludedApps.isEmpty()) 0 else AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        }
    }

    private fun detach() { handles.forEach { runCatching { wm.removeViewImmediate(it) } }; handles.clear() }

    private fun attach() {
        detach(); bubble?.attach()
        Triggers.migrate()
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape && Prefs.edgeHideLandscape) return
        for (t in Triggers.all) if (t.enabled) runCatching { add(t) }
        if (suspended) suspend(true)
    }

    /** One trigger's strip: a small touchable window on its edge. */
    @SuppressLint("ClickableViewAccessibility")
    private fun add(t: Trigger) {
        val bounds = wm.currentWindowMetrics.bounds
        val d = resources.displayMetrics.density
        val along = if (t.vertical) bounds.height() else bounds.width()
        val len = (along * t.lengthPct / 100f).toInt().coerceAtLeast((48 * d).toInt())
        val thick = (t.thicknessDp * d).toInt().coerceAtLeast((8 * d).toInt())
        val lp = WindowManager.LayoutParams(if (t.vertical) thick else len, if (t.vertical) len else thick,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = when (t.edge) {
                "top" -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                "left" -> Gravity.LEFT or Gravity.CENTER_VERTICAL
                "right" -> Gravity.RIGHT or Gravity.CENTER_VERTICAL
                else -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }
            val off = (along * t.offsetPct / 100f).toInt()
            if (t.vertical) y = off else x = off
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setFitInsetsTypes(0)
        }
        val v = View(this)
        if (t.visible) {
            val color = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4.toInt())
            v.background = GradientDrawable().apply { setColor((color and 0x00FFFFFF) or 0x40000000); cornerRadius = thick / 2f }
        }
        // A swipe in from a side edge is the system's back gesture: keep it for this strip.
        if (t.gesture == "swipe" && t.vertical) v.addOnLayoutChangeListener { view, l, tp, r, b, _, _, _, _ ->
            view.systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, r - l, b - tp))
        }
        val cfg = ViewConfiguration.get(this)
        val slop = cfg.scaledTouchSlop
        val swipeDist = 40 * d
        val doubleMs = ViewConfiguration.getDoubleTapTimeout().toLong()
        var downX = 0f; var downY = 0f; var downRawX = 0f; var downRawY = 0f; var fired = false; var moved = false
        var lastUp = 0L; var lastUpX = 0f; var lastUpY = 0f
        val warm = Runnable { org.quesel.ml.LocalOcr.warm() }
        val mode = t.mode.takeIf { it != "default" }
        fun open() {
            if (t.haptic) v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            holding = false; Shot.graceUntil = 0; capture(mode)
        }
        val fire = Runnable {
            fired = true; openOnHold = t.openOnHold; holding = !t.openOnHold
            Shot.graceUntil = if (t.openOnHold) Long.MAX_VALUE else 0
            if (t.haptic) v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            capture(mode)
        }
        var pendingTap: Runnable? = null
        v.setOnTouchListener { _, e ->
            val excluded = foreground in Prefs.excludedApps
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; downRawX = e.rawX; downRawY = e.rawY; fired = false; moved = false
                    if (!excluded) {
                        if (t.gesture == "hold") v.postDelayed(fire, t.holdMs.toLong())
                        // Load the text models while the finger is still down (no-op when loaded).
                        if (Prefs.preRead) v.postDelayed(warm, minOf(150L, t.holdMs.toLong()))
                    }
                    if (t.gesture == "double" && !excluded && e.eventTime - lastUp < doubleMs &&
                        abs(e.rawX - lastUpX) < 4 * slop && abs(e.rawY - lastUpY) < 4 * slop) {
                        pendingTap?.let { v.removeCallbacks(it) }; pendingTap = null
                        fired = true; open()
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) {
                        moved = true; v.removeCallbacks(fire)
                    }
                    if (t.gesture == "swipe" && !fired && !excluded) {
                        val inward = when (t.edge) { "top" -> e.rawY - downRawY; "left" -> e.rawX - downRawX
                            "right" -> downRawX - e.rawX; else -> downRawY - e.rawY }
                        val across = if (t.vertical) abs(e.rawY - downRawY) else abs(e.rawX - downRawX)
                        if (inward > swipeDist && inward > across) { fired = true; open() }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(fire)
                    if (!fired) v.removeCallbacks(warm)
                    val tap = !fired && !moved && e.eventTime - e.downTime < ViewConfiguration.getLongPressTimeout()
                    if (tap && t.gesture == "double" && !excluded) {
                        // Wait for a second tap before passing a single one through.
                        lastUp = e.eventTime; lastUpX = e.rawX; lastUpY = e.rawY
                        val x = downRawX; val y = downRawY
                        if (t.passthrough) pendingTap = Runnable { pendingTap = null; passTap(v, x, y) }.also { v.postDelayed(it, doubleMs) }
                    } else if (!fired && !moved && t.passthrough) passTap(v, downRawX, downRawY)
                    if (fired && t.gesture == "hold") release(open = true)
                }
                MotionEvent.ACTION_CANCEL -> { // a system gesture took over (the launcher may pilfer a hold)
                    v.removeCallbacks(fire)
                    if (fired && t.gesture == "hold") release(open = t.openOnHold)
                }
            }
            true
        }
        wm.addView(v, lp); handles += v
    }

    private fun release(open: Boolean) {
        holding = false
        if (openOnHold) {
            // Already open. Give the launcher's release animation time to finish, then make sure
            // the overlay is in front; if it still is not, let it close normally.
            Shot.graceUntil = android.os.SystemClock.elapsedRealtime() + 1200
            App.main.postDelayed({ refront() }, REFRONT_DELAY_MS)
            return
        }
        // Screenshot not back yet: its callback opens it, unless this release cancelled the capture.
        val b = held ?: run { if (!open) dropPending = true; return }
        held = null
        val source = heldSource; val mode = heldMode
        heldSource = ""; heldMode = null
        if (open) App.main.postDelayed({ if (instance === this) Shot.open(this, b, mode, source) else b.recycle() }, RELEASE_DELAY_MS)
        else b.recycle()
    }

    private fun refront() {
        val lens = org.quesel.ui.LensActivity.current ?: return
        if (org.quesel.ui.LensActivity.resumedNow) return
        startActivity(Intent(this, org.quesel.ui.LensActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .putExtra("refront", true))
        App.main.postDelayed({ if (!org.quesel.ui.LensActivity.resumedNow && org.quesel.ui.LensActivity.current === lens) lens.finish() }, 1500)
    }

    /** Hides the strips and the bubble while the overlay is showing, so touches reach the overlay. */
    fun suspend(on: Boolean) {
        suspended = on; bubble?.suspend(on); Pins.setVisible(!on)
        for (v in handles) {
            val lp = v.layoutParams as WindowManager.LayoutParams
            lp.flags = if (on) lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            v.visibility = if (on) View.INVISIBLE else View.VISIBLE
            runCatching { wm.updateViewLayout(v, lp) }
        }
    }

    /** Re-dispatches a tap at the same point with the strip made untouchable for its duration. */
    private fun passTap(v: View, x: Float, y: Float) {
        if (v.parent == null) return
        val lp = v.layoutParams as WindowManager.LayoutParams
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        wm.updateViewLayout(v, lp)
        val path = Path().apply { moveTo(x, y) }
        val restore = {
            App.main.postDelayed({
                if (v.parent != null && !suspended) (v.layoutParams as WindowManager.LayoutParams).let { p ->
                    p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv(); runCatching { wm.updateViewLayout(v, p) } }
            }, 50)
        }
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 40)).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { restore() }
                override fun onCancelled(g: GestureDescription?) { restore() }
            }, null)
        if (!ok) restore()
    }

    /**
     * Whether an excluded app is visible anywhere on screen right now: in the focused window, in
     * the other half of split screen, or under a dialog or panel of another app. Every capture
     * path (triggers, bubble, tiles, long screenshots, live translation) checks this just before
     * taking the screenshot.
     */
    fun excludedOnScreen(): Boolean {
        val excluded = Prefs.excludedApps
        if (excluded.isEmpty()) return false
        // The focused app; the cached package from window events only when the window is unknown.
        if ((rootInActiveWindow?.packageName?.toString() ?: foreground) in excluded) return true
        return runCatching {
            windows.any { w ->
                w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                    w.root?.packageName?.toString() in excluded
            }
        }.getOrDefault(true) // unknown window state: do not capture
    }

    /** Takes a screenshot straight into RAM (HardwareBuffer -> hardware Bitmap, no copy). */
    fun capture(mode: String?) {
        val now = System.currentTimeMillis()
        if (now - lastShot < 1000) return // platform rate limit: ~1 screenshot per second
        lastShot = now
        dropPending = false
        // The app on screen now: kept with the history entry; the exclusions are checked again
        // immediately before the screenshot, after the bubble has left the display.
        val source = rootInActiveWindow?.packageName?.toString().orEmpty().ifEmpty { foreground }
        Shot.t0 = android.os.SystemClock.elapsedRealtime(); ScreenText.start(this); bubble?.hideForCapture()
        App.main.postDelayed({
            if (excludedOnScreen()) { bubble?.restoreAfterCapture(); return@postDelayed }
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(s: ScreenshotResult) {
                    val hb = s.hardwareBuffer
                    val bmp = Bitmap.wrapHardwareBuffer(hb, s.colorSpace)
                    hb.close(); bubble?.restoreAfterCapture()
                    Shot.mark("screenshot")
                    if (bmp == null) return
                    // A capture cancelled before it finished, or a service that stopped meanwhile, opens nothing.
                    if (dropPending || instance !== this@EdgeService) { dropPending = false; bmp.recycle(); return }
                    if (holding) { held = bmp; heldSource = source; heldMode = mode } else Shot.open(this@EdgeService, bmp, mode, source)
                }
                override fun onFailure(code: Int) {
                    bubble?.restoreAfterCapture(); Toast.makeText(this@EdgeService,
                        if (code == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) "This app blocks screenshots" else "Screenshot failed ($code)",
                        Toast.LENGTH_SHORT).show()
                }
            })
        }, 80)
    }

    companion object {
        private const val RELEASE_DELAY_MS = 120L
        private const val REFRONT_DELAY_MS = 350L
        @Volatile var instance: EdgeService? = null
            private set
    }
}
