package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.Display
import android.widget.Toast
import org.quesel.App
import org.quesel.Prefs

/** Result codes of [takeShot] that are not platform screenshot errors. */
object Shots {
    const val FAILED = -1
    const val EXCLUDED = -2
    /** The lock screen is up: nothing is captured over it. */
    const val LOCKED = -3
    /** The hidden overlays need a frame or two to leave the screen before it is captured. */
    const val HIDE_MS = 120L
    const val TIMEOUT_MS = 5000L // a platform screenshot not answered by then is given up
}

/** One platform screenshot's single answer: its callback, or a failure after [Shots.TIMEOUT_MS] (a callback lost
 *  on a rebind kept the overlays hidden); a later callback only frees its picture. [restore]: show what was hidden. */
private fun EdgeService.answerOnce(token: Int, restore: Boolean, deliver: (Bitmap?, Int) -> Unit): (Bitmap?, Int) -> Unit {
    val tag = Any(); var answered = false
    val answer = fun(bmp: Bitmap?, code: Int) {
        if (answered) { bmp?.recycle(); return }
        answered = true; App.main.removeCallbacksAndMessages(tag)
        if (endShot(token) && restore) showAfterShot()
        deliver(bmp, code)
    }
    App.main.postDelayed({ answer(null, Shots.FAILED) }, tag, Shots.TIMEOUT_MS)
    return answer
}

/**
 * Whether an excluded app is visible anywhere on screen right now: in the focused window, in
 * the other half of split screen, or under a dialog or panel of another app. Every capture
 * path (triggers, bubble, tiles, long screenshots, live translation) checks this just before
 * taking the screenshot.
 */
fun EdgeService.keyguardLocked(): Boolean =
    getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true

fun EdgeService.excludedOnScreen(): Boolean {
    val excluded = Prefs.excludedApps
    if (excluded.isEmpty()) return false
    // The focused app; the cached package from window events only when the window is unknown.
    if ((rootInActiveWindow?.packageName?.toString() ?: foreground) in excluded) return true
    return runCatching {
        windows.any { w ->
            // An app window whose tree is not available (starting, redrawing, not responding) is
            // unknown, and so treated as excluded.
            w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                (w.root?.packageName?.toString() ?: return@any true) in excluded
        }
    }.getOrDefault(true) // unknown window state: do not capture
}

/**
 * The app in the focused window, or the last package reported by a window change. Quesel's own
 * windows (the assistant session, a closing overlay) are never the source: empty means unknown.
 */
fun EdgeService.appOnScreen(): String =
    rootInActiveWindow?.packageName?.toString().orEmpty().takeIf { it != packageName }.orEmpty()
        .ifEmpty { foreground.takeIf { it != packageName }.orEmpty() }

/**
 * The one screenshot path for triggers and the two modes: rate-limited by elapsed real time,
 * with the strips and any mode overlays hidden for the shot, and the capture re-checked for
 * excluded windows immediately before the platform call.
 */
fun EdgeService.takeShot(after: (Bitmap?, Int) -> Unit) {
    // A rebound service is the live one; the old instance's connection no longer exists.
    EdgeService.instance?.let { if (it !== this) { it.takeShot(after); return } }
    // The service was disabled: no retry chain may keep the destroyed instance alive.
    if (EdgeService.instance == null) { after(null, Shots.FAILED); return }
    if (shotInFlight) { App.main.postDelayed({ takeShot(after) }, 100); return }
    val wait = 1000 - (SystemClock.elapsedRealtime() - lastShot)
    if (wait > 0) { App.main.postDelayed({ takeShot(after) }, wait); return }
    // Claimed from the start of the hide delay, so a second request cannot slip in while the first
    // one's overlays are leaving, nor shoot after they came back.
    shotInFlight = true
    val token = shotToken
    // Wait for hidden overlays to leave the display only when something was visible.
    val delay = if (hideForShot()) Shots.HIDE_MS else 0L
    App.main.postDelayed({
        if (EdgeService.instance !== this) { if (endShot(token)) showAfterShot(); after(null, Shots.FAILED); return@postDelayed }
        // Re-check right before the platform call: the screen may have changed while hidden.
        // A running mode can outlive an unlock (a lock without the screen going off).
        if (keyguardLocked()) { if (endShot(token)) showAfterShot(); after(null, Shots.LOCKED); return@postDelayed }
        if (excludedOnScreen()) { if (endShot(token)) showAfterShot(); after(null, Shots.EXCLUDED); return@postDelayed }
        lastShot = SystemClock.elapsedRealtime()
        val answer = answerOnce(token, restore = true, after)
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(s: AccessibilityService.ScreenshotResult) {
                val hb = s.hardwareBuffer
                val bmp = Bitmap.wrapHardwareBuffer(hb, s.colorSpace)
                hb.close()
                answer(bmp, 0)
            }

            override fun onFailure(code: Int) = answer(null, code) })
    }, delay)
}

/**
 * Android 14+: a screenshot of the active app's window alone, for live translation. Quesel's own
 * overlay windows are not part of it, so they stay on screen instead of blinking for every frame.
 * [after] gets the picture and the window's bounds on screen, or null and an error code. Same rate
 * limit and exclusion checks as [takeShot]; a window that blocks screenshots fails with
 * ERROR_TAKE_SCREENSHOT_SECURE_WINDOW.
 */
@androidx.annotation.RequiresApi(34)
fun EdgeService.takeAppWindowShot(after: (Bitmap?, android.graphics.Rect?, Int) -> Unit) {
    EdgeService.instance?.let { if (it !== this) { it.takeAppWindowShot(after); return } }
    if (EdgeService.instance == null) { after(null, null, Shots.FAILED); return }
    if (shotInFlight) { App.main.postDelayed({ takeAppWindowShot(after) }, 100); return }
    val wait = 1000 - (SystemClock.elapsedRealtime() - lastShot)
    if (wait > 0) { App.main.postDelayed({ takeAppWindowShot(after) }, wait); return }
    if (keyguardLocked()) { after(null, null, Shots.LOCKED); return }
    if (excludedOnScreen()) { after(null, null, Shots.EXCLUDED); return }
    val apps = runCatching { windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION } }.getOrDefault(emptyList())
    val bounds = android.graphics.Rect()
    fun area(w: android.view.accessibility.AccessibilityWindowInfo) = bounds.also { w.getBoundsInScreen(it) }.let { it.width().toLong() * it.height() }
    val w = apps.firstOrNull { it.isActive } ?: apps.maxByOrNull { area(it) }
    if (w == null) { after(null, null, Shots.FAILED); return }
    w.getBoundsInScreen(bounds)
    lastShot = SystemClock.elapsedRealtime()
    shotInFlight = true
    val answer = answerOnce(shotToken, restore = false) { bmp, code -> after(bmp, if (bmp != null) bounds else null, code) }
    takeScreenshotOfWindow(w.id, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
        override fun onSuccess(s: AccessibilityService.ScreenshotResult) {
            val hb = s.hardwareBuffer
            val bmp = Bitmap.wrapHardwareBuffer(hb, s.colorSpace)
            hb.close()
            answer(bmp, 0)
        }

        override fun onFailure(code: Int) = answer(null, code)
    })
}

/**
 * Takes a screenshot straight into RAM (HardwareBuffer -> hardware Bitmap, no copy). [done] runs
 * when this capture is over, whatever the result; the system bubble uses it to come back only
 * after the frame is safe.
 */
fun EdgeService.capture(mode: String?, done: (() -> Unit)? = null) = capture(mode, done, ++captureSeq, 0L)

/**
 * [id] identifies the request, so a hold cancelled while its capture waits for the rate limit
 * still drops it; [since] is when this request started waiting for the overlay to close.
 */
private fun EdgeService.capture(mode: String?, done: (() -> Unit)?, id: Int, since: Long) {
    // One capture at a time: a trigger ends live translation or a long capture first.
    EdgeModes.stopAllForCapture(this)
    // Nothing is captured over the lock screen (an edge strip held there); tiles unlock first.
    if (keyguardLocked()) { done?.invoke(); return }
    // The overlay itself must not be captured (a tile pulled down over it, the assistant gesture):
    // close it and capture the app beneath once it has left the screen.
    val now = SystemClock.elapsedRealtime()
    val lens = org.quesel.ui.LensActivity.current
    if (lens != null || (since > 0 && now - since < OVERLAY_GONE_MS)) {
        if (since == 0L) lens?.dismiss()
        if (since > 0 && now - since > OVERLAY_WAIT_MS) { done?.invoke(); return }
        App.main.postDelayed({ capture(mode, done, id, if (since == 0L) now else since) }, 80)
        return
    }
    val wait = 1000 - (now - lastShot)
    if (wait > 0) {
        done?.let { pendingCaptureDone += it }
        // The latest request decides the mode, and a cancel of it drops the shot.
        pendingCaptureId = id; pendingCaptureMode = mode
        if (capturePending) return
        capturePending = true
        App.main.postDelayed({
            capturePending = false
            val queued = pendingCaptureDone.toList()
            pendingCaptureDone.clear()
            capture(pendingCaptureMode, { queued.forEach { it() } }, pendingCaptureId, 0L)
        }, wait)
        return
    }
    // The app on screen now: kept with the history entry, and checked against the exclusions.
    val source = appOnScreen()
    if (excludedOnScreen()) { done?.invoke(); return }
    Shot.t0 = SystemClock.elapsedRealtime()
    ScreenText.start(this)
    takeShot { bmp, code ->
        if (bmp == null) {
            if (code != Shots.EXCLUDED && code != Shots.LOCKED) Toast.makeText(this,
                if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) "This app blocks screenshots" else "Screenshot failed ($code)",
                Toast.LENGTH_SHORT).show()
            // The screen's text (maybe of a window that blocks screenshots) is not kept.
            ScreenText.clear()
            done?.invoke()
            return@takeShot
        }
        Shot.mark("screenshot")
        // A capture cancelled before it finished, or a service that stopped meanwhile, opens nothing.
        if (droppedCapture == id || EdgeService.instance !== this) { ScreenText.clear(); bmp.recycle(); done?.invoke(); return@takeShot }
        if (holding) { held = bmp; heldSource = source; heldMode = mode } else Shot.open(this, bmp, mode, source)
        done?.invoke()
    }
}

/** At least this long after the overlay was asked to close, so its exit animation is off screen. */
private const val OVERLAY_GONE_MS = 250L
/** An overlay that has not closed by then: the capture is given up. */
private const val OVERLAY_WAIT_MS = 4000L
