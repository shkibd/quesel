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
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.google.android.material.color.MaterialColors
import org.quesel.App
import org.quesel.Prefs
import org.quesel.runSafely
import kotlin.math.abs
import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture

/**
 * Screen-edge triggers ([Triggers]): strips on any edge, opened by a long press, a double tap or
 * a swipe in.
 * - Reads window content only for a capture: the app's own text (with "Use the apps' own text"
 *   on, see [ScreenText]), the exclusion check, smart selection and the modes' scrolling.
 *   Subscribes to window events only while an exclusion list is set or a mode runs.
 * - Idle cost: only the overlay windows (strips and optionally the bubble), no threads or timers.
 * - A quick tap on the strip is re-injected underneath (dispatchGesture) so apps keep working.
 */
class EdgeService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {
    internal lateinit var wm: WindowManager
    private val handles = ArrayList<View>(); internal var bubble: Bubble? = null
    /** The hold that fired opens at the threshold (see [release]). */
    private var openOnHold = true
    internal var foreground = ""
    internal var lastShot = 0L
    private var shotHidden = false
    /** A platform screenshot is pending; bounded, as its callback can be lost (see answerOnce in Shots.kt). */
    private var shotInFlightSince = 0L
    internal var shotInFlight: Boolean
        get() = shotInFlightSince != 0L && SystemClock.elapsedRealtime() - shotInFlightSince < Shots.TIMEOUT_MS
        set(v) { shotInFlightSince = if (v) SystemClock.elapsedRealtime().coerceAtLeast(1) else 0L; if (v) shotToken++ }
    /** Which shot the in-flight flag belongs to: a callback that outlived the bound must not end a newer shot. */
    internal var shotToken = 0
    /** Ends shot [token] if it is still the current one; false for a late callback of an older shot. */
    internal fun endShot(token: Int): Boolean { if (token != shotToken) return false; shotInFlight = false; return true }
    internal var capturePending = false
    /** Callers waiting for the rate-limited capture that is already pending. */
    internal val pendingCaptureDone = ArrayList<() -> Unit>()
    /** Whether any strip is drawn (not just a touch area), so a screenshot must wait for it to hide. */
    private var stripsVisible = false
    // The launcher also sees the hold (COMPROMISES.md 2): "open on hold" opens at the threshold and
    // re-fronts the overlay after release; "open on release" opens only once the finger is up.
    internal var holding = false
    private var heldStrip: View? = null // the strip under a finger keeps its touch until the lift (applyHandles)
    private var suspended = false
    internal var held: Bitmap? = null
    internal var heldSource = ""
    internal var heldMode: CaptureMode? = null
    /** Every capture request gets the next id; a rate-limited retry carries the latest one. */
    internal var captureSeq = 0
    internal var pendingCaptureId = 0
    internal var pendingCaptureMode: CaptureMode? = null
    /** The id of a hold cancelled before its screenshot arrived: that screenshot is dropped. */
    internal var droppedCapture = 0

    override fun onServiceConnected() {
        instance = this
        wm = getSystemService(WindowManager::class.java); bubble = Bubble(this)
        orientation = resources.configuration.orientation
        Triggers.migrate() // before the listener: its synchronous commit would re-enter attach(), strips twice
        Prefs.sp.registerOnSharedPreferenceChangeListener(this)
        applyEventFilter()
        attach()
        lock.register()
    }

    /** Screen off and unlock: what leaves with the screen and comes back after unlocking. */
    internal val lock = LockWatch(this)

    /** Set in [onDestroy]: callbacks still queued for this instance's strips do nothing. */
    private var destroyed = false

    override fun onDestroy() {
        destroyed = true
        EdgeModes.stopAll(this)
        lock.unregister()
        // A rebind can connect the new instance before the old one is destroyed.
        if (instance === this) { instance = null; ScreenText.clear(); Shot.graceUntil = 0 }
        held?.recycle(); held = null; Pins.clear()
        shotInFlight = false
        pendingCaptureDone.clear()
        Prefs.sp.unregisterOnSharedPreferenceChangeListener(this)
        bubble?.detach(); bubble = null; detach()
        super.onDestroy()
    }

    /** The screen went off during a hold: its frame is not kept, and a screenshot still on its way is dropped. */
    internal fun dropHeld() { held?.recycle(); held = null; heldSource = ""; heldMode = null; droppedCapture = captureSeq }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        when (e?.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> e.packageName?.let {
                // Lockdown shows the lock screen with the screen on: no SCREEN_OFF arrives.
                if (!lock.locked && keyguardLocked()) lock.set(true)
                foreground = it.toString()
                bubble?.onForeground(foreground)
                EdgeModes.onForeground(own = it == packageName)
            }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> EdgeModes.onScroll(e)
            // Quesel's own windows (live translation's control and picker) change too: not news.
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> if (e.packageName != packageName) EdgeModes.onContentChanged()
        }
    }

    override fun onInterrupt() = Unit
    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        // Position-only keys are written when a drag settles; rebuilding the bubble for them
        // would remove the window from under its own spring animation.
        val bubbleShape = key == "bubble_on" || key == "bubble_style" || key == "bubble_size" || key == "bubble_opacity"
        // The excluded apps only change which events are wanted: the strips stay as they are.
        if (key == "edge_excluded") applyEventFilter()
        else if (key == null || key.startsWith("edge_") || key.startsWith("trig_") || key == "triggers" || bubbleShape) { applyEventFilter(); attach() }
        // The strips take the theme's accent colour.
        else if (key.startsWith("theme_")) attach()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation != orientation) { orientation = newConfig.orientation; EdgeModes.onRotated() }
        attach(); Pins.onConfigurationChanged()
    }
    private var orientation = Configuration.ORIENTATION_UNDEFINED
    override fun onUnbind(intent: Intent?): Boolean = run { Pins.clear(); super.onUnbind(intent) }

    internal fun applyEventFilter() {
        // Null once this instance's connection is gone (a rebind replaced it); setting null crashes.
        val info = serviceInfo ?: return
        serviceInfo = info.apply {
            // Window changes: exclusions, modes (which app is in front); live translation moves with scrolling.
            eventTypes = if (Prefs.excludedApps.isEmpty() && !EdgeModes.liveActive && !EdgeModes.longActive) 0
            else AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                (if (EdgeModes.liveActive) AccessibilityEvent.TYPE_VIEW_SCROLLED else 0) or
                // It shoots after a change, on Android 14+ also now and then without one.
                (if (EdgeModes.liveActive) AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED else 0)
            notificationTimeout = if (EdgeModes.liveActive) 0 else 200 // it needs every scroll event; others may be bundled
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
        }
    }

    /** Each strip's posted hold, warm-up and tap callbacks: a removed strip must not fire them. */
    private val unposts = ArrayList<() -> Unit>()
    private fun detach() { unposts.forEach { it() }; unposts.clear(); handles.forEach { runSafely { wm.removeViewImmediate(it) } }; handles.clear(); heldStrip = null; stripsVisible = false; holding = false
        if (Shot.graceUntil == Long.MAX_VALUE) Shot.graceUntil = SystemClock.elapsedRealtime() + LauncherHold.REFRONT_FOR_MS }

    private fun attach() {
        detach(); bubble?.attach()
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape && Prefs.edgeHideLandscape) return
        // The service has no theme of its own: the strips take the user's accent from the app's.
        val themed by lazy { org.quesel.ui.serviceTheme(this) }
        for (t in Triggers.all) if (t.enabled) runSafely { add(t, themed) }
        applyHandles()
    }

    /** One trigger's strip: a small touchable window on its edge. */
    @SuppressLint("ClickableViewAccessibility")
    private fun add(t: Trigger, themed: android.content.Context) {
        val bounds = wm.currentWindowMetrics.bounds
        val d = resources.displayMetrics.density
        val along = if (t.vertical) bounds.height() else bounds.width()
        val len = (along * t.lengthPct / 100f).toInt().coerceAtLeast((48 * d).toInt())
        val thick = (t.thicknessDp * d).toInt().coerceAtLeast((8 * d).toInt())
        val edge = t.edgeSide; val opensAtThreshold = t.opensAtThreshold
        val gesture = t.gestureOrNull // null: a gesture this build does not know, which never fires
        val lp = OverlayWindow.params(if (t.vertical) thick else len, if (t.vertical) len else thick, gravity = t.gravity).apply {
            val off = (along * t.offsetPct / 100f).toInt()
            if (t.vertical) y = off else x = off
        }
        val v = View(this)
        if (t.visible) {
            stripsVisible = true
            val color = MaterialColors.getColor(themed, androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4.toInt())
            v.background = GradientDrawable().apply { setColor((color and 0x00FFFFFF) or 0x40000000); cornerRadius = thick / 2f }
        }
        // A swipe in from a side edge is the system's back gesture: keep it for this strip.
        if (gesture == TriggerGesture.SWIPE && t.vertical) v.addOnLayoutChangeListener { view, l, tp, r, b, _, _, _, _ ->
            view.systemGestureExclusionRects = listOf(android.graphics.Rect(0, 0, r - l, b - tp))
        }
        val cfg = ViewConfiguration.get(this)
        val slop = cfg.scaledTouchSlop
        val swipeDist = 40 * d
        val doubleMs = ViewConfiguration.getDoubleTapTimeout().toLong()
        var downX = 0f; var downY = 0f; var downRawX = 0f; var downRawY = 0f; var fired = false; var moved = false
        var lastUp = 0L; var lastUpX = 0f; var lastUpY = 0f
        val warm = Runnable { if (!destroyed && v.parent != null) org.quesel.ml.LocalOcr.warm() }
        val mode = t.captureMode.takeIf { it != CaptureMode.DEFAULT }
        fun open() {
            if (t.haptic) v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            holding = false; Shot.graceUntil = 0; capture(mode)
        }
        // TalkBack: the strip is a button that captures, like the gesture it stands for.
        v.contentDescription = getString(org.quesel.R.string.ov_strip_desc)
        v.setOnClickListener { if (foreground !in Prefs.excludedApps) open() }
        val fire = Runnable {
            // A hold still pending when the strip was removed (settings changed, service gone).
            if (destroyed || v.parent == null) return@Runnable
            // On the launcher's own gesture area its gesture ends first: an overlay opened inside it
            // would close to Home (LauncherHold).
            val atThreshold = opensAtThreshold
            if (atThreshold && edge == TriggerEdge.BOTTOM && LauncherHold.gestureNavigation(this)) LauncherHold.endLauncherGesture(this)
            fired = true; openOnHold = atThreshold; holding = !atThreshold
            Shot.graceUntil = if (atThreshold) Long.MAX_VALUE else 0
            if (t.haptic) v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            capture(mode)
        }
        var pendingTap: Runnable? = null
        v.setOnTouchListener { _, e ->
            val excluded = foreground in Prefs.excludedApps
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y; downRawX = e.rawX; downRawY = e.rawY; fired = false; moved = false; heldStrip = v
                    if (!excluded) {
                        if (gesture == TriggerGesture.HOLD) v.postDelayed(fire, t.holdMs.toLong())
                        // Load the text models while the finger is still down (no-op when loaded).
                        if (Prefs.preRead) v.postDelayed(warm, minOf(150L, t.holdMs.toLong()))
                    }
                    if (gesture == TriggerGesture.DOUBLE && !excluded && e.eventTime - lastUp < doubleMs &&
                        abs(e.rawX - lastUpX) < 4 * slop && abs(e.rawY - lastUpY) < 4 * slop) {
                        pendingTap?.let { v.removeCallbacks(it) }; pendingTap = null
                        fired = true; open()
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) {
                        moved = true; v.removeCallbacks(fire)
                        // A move ends a hold or a tap (often a system swipe): no models for it.
                        if (gesture != TriggerGesture.SWIPE) v.removeCallbacks(warm)
                    }
                    if (gesture == TriggerGesture.SWIPE && !fired && !excluded) {
                        val inward = edge.inward(e.rawX - downRawX, e.rawY - downRawY)
                        val across = if (t.vertical) abs(e.rawY - downRawY) else abs(e.rawX - downRawX)
                        if (inward > swipeDist && inward > across) { fired = true; open() }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(fire)
                    if (!fired) v.removeCallbacks(warm)
                    letGo(v) // before a tap passes through, which makes the strip untouchable for it
                    val tap = !fired && !moved && e.eventTime - e.downTime < ViewConfiguration.getLongPressTimeout()
                    if (tap && gesture == TriggerGesture.DOUBLE && !excluded) {
                        // Wait for a second tap before passing a single one through.
                        lastUp = e.eventTime; lastUpX = e.rawX; lastUpY = e.rawY
                        val x = downRawX; val y = downRawY
                        if (t.passthrough) pendingTap = Runnable { pendingTap = null; passTap(v, x, y) }.also { v.postDelayed(it, doubleMs) }
                    } else if (!fired && !moved && t.passthrough) passTap(v, downRawX, downRawY)
                    if (fired && gesture == TriggerGesture.HOLD) release(open = true)
                }
                MotionEvent.ACTION_CANCEL -> { // a system gesture took over (the launcher may pilfer a hold)
                    v.removeCallbacks(fire)
                    if (!fired) v.removeCallbacks(warm)
                    letGo(v)
                    if (fired && gesture == TriggerGesture.HOLD) release(open = openOnHold)
                }
            }
            true
        }
        wm.addView(v, lp); handles += v
        unposts += { v.removeCallbacks(fire); v.removeCallbacks(warm); pendingTap?.let { v.removeCallbacks(it) }; pendingTap = null }
    }

    private fun release(open: Boolean) {
        holding = false
        if (openOnHold) {
            // Already open (or opening). The launcher may return to its app over it on release:
            // until the grace ends, bring it back whenever it is covered (LauncherHold).
            val until = SystemClock.elapsedRealtime() + LauncherHold.REFRONT_FOR_MS; Shot.graceUntil = until
            App.main.postDelayed({ if (!destroyed) LauncherHold.refront(this, until) }, LauncherHold.REFRONT_DELAY_MS)
            return
        }
        // Screenshot not back yet: its callback opens it, unless this release cancelled the capture.
        val b = held ?: run { if (!open) droppedCapture = captureSeq; return }
        held = null
        val source = heldSource; val mode = heldMode
        heldSource = ""; heldMode = null
        if (open) App.main.postDelayed({ if (instance === this) Shot.open(this, b, mode, source) else b.recycle() }, RELEASE_DELAY_MS)
        else { b.recycle(); ScreenText.clear() } // its app text must not join a later capture
    }


    /** Hides the strips and the bubble while the overlay is showing, so touches reach the overlay. */
    fun suspend(on: Boolean) {
        // Pins stay movable over the overlay; only the strips and the bubble step aside.
        suspended = on; bubble?.suspend(on)
        applyHandles()
    }

    /** Strips and modes' overlays are invisible and untouchable while a screenshot is taken. */
    private fun applyHandles() {
        val hidden = suspended || shotHidden
        for (v in handles) {
            val lp = v.layoutParams as WindowManager.LayoutParams
            // Under a finger the strip stays, transparent: hidden, it loses the hold before the lift.
            val off = hidden && v !== heldStrip
            lp.flags = if (off) lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            else lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            v.visibility = if (off) View.INVISIBLE else View.VISIBLE; v.alpha = if (hidden) 0f else 1f
            // A strip removed meanwhile (settings rebuilt them) has no layout left to update.
            runSafely { wm.updateViewLayout(v, lp) }
        }
    }

    /**
     * Hides everything Quesel draws over other apps (strips, bubble, pins, the modes' overlays)
     * for a screenshot. Returns whether any of it was visible, so the caller waits for the
     * windows to leave the display only then.
     */
    internal fun hideForShot(): Boolean {
        val wasVisible = (stripsVisible && !suspended) || EdgeModes.modeActive || Pins.any()
        shotHidden = true
        applyHandles()
        EdgeModes.hideForShot()
        Pins.hideForShot()
        val bubbleWasShown = bubble?.hideForCapture() == true
        return wasVisible || bubbleWasShown
    }

    internal fun showAfterShot() {
        shotHidden = false
        applyHandles()
        EdgeModes.showAfterShot()
        Pins.showAfterShot()
        bubble?.restoreAfterCapture()
    }

    /** The finger left [v]: a hidden strip it kept touchable (applyHandles) goes untouchable. */
    private fun letGo(v: View) { if (heldStrip === v) { heldStrip = null; if (suspended || shotHidden) applyHandles() } }

    /** Re-dispatches a tap at the same point with the strip made untouchable for its duration. */
    private fun passTap(v: View, x: Float, y: Float) {
        if (destroyed || v.parent == null) return
        val lp = v.layoutParams as WindowManager.LayoutParams
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        // The window manager can refuse a window that is on its way out: no tap to pass then.
        if (runSafely { wm.updateViewLayout(v, lp) }.isFailure) return
        val path = Path().apply { moveTo(x, y) }
        val restore = {
            App.main.postDelayed({
                if (v.parent != null && !suspended && !shotHidden) (v.layoutParams as WindowManager.LayoutParams).let { p ->
                    p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv(); runSafely { wm.updateViewLayout(v, p) } }
            }, 50)
        }
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 40)).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { restore() }
                override fun onCancelled(g: GestureDescription?) { restore() }
            }, null)
        if (!ok) restore()
    }

    internal fun refreshEventFilter() = applyEventFilter()
    companion object {
        private const val RELEASE_DELAY_MS = 120L
        @Volatile var instance: EdgeService? = null
            private set
    }
}
