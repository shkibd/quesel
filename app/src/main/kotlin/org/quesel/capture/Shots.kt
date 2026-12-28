package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.Display
import android.widget.Toast
import org.quesel.App
import org.quesel.R
import org.quesel.runSafely
import org.quesel.core.capture.CaptureMode

/** Result codes of [takeShot] that are not platform screenshot errors. */
object Shots {
    const val FAILED = -1
    const val EXCLUDED = -2
    /** The lock screen is up: nothing is captured over it. */
    const val LOCKED = -3
    /** The hidden overlays need a frame or two to leave the screen before it is captured. */
    const val HIDE_MS = 120L
    val QUICK_MS = if (android.os.Build.VERSION.SDK_INT >= 31) 350L else 1000L // for live translation: the platform refuses quicker ones
    const val TIMEOUT_MS = 5000L // a platform screenshot not answered by then is given up
}

/** This instance is the live service, or none is (the shared overlay state is then nobody's). */
private fun EdgeService.isCurrent() = EdgeService.instance.let { it == null || it === this }

/** One platform screenshot's single answer: its callback, or a failure after [Shots.TIMEOUT_MS] (a callback lost
 *  on a rebind kept the overlays hidden); a later callback only frees its picture. [restore]: show what was hidden. */
private fun EdgeService.answerOnce(token: Int, restore: Boolean, deliver: (Bitmap?, Int) -> Unit): (Bitmap?, Int) -> Unit {
    val tag = Any(); var answered = false
    val answer = fun(bmp: Bitmap?, code: Int) {
        if (answered) { bmp?.recycle(); return }
        answered = true; App.main.removeCallbacksAndMessages(tag)
        // A rebound service's watchdog must not show what the live instance hid for its own shot.
        if (endShot(token) && restore && isCurrent()) showAfterShot()
        deliver(bmp, code)
    }
    App.main.postDelayed({ answer(null, Shots.FAILED) }, tag, Shots.TIMEOUT_MS)
    return answer
}

/**
 * The screenshot as a hardware bitmap (no copy), or null when it cannot be wrapped. The buffer is
 * closed either way: the bitmap holds its own reference.
 */
private fun wrap(s: AccessibilityService.ScreenshotResult): Bitmap? =
    s.hardwareBuffer.use { hb -> runSafely { Bitmap.wrapHardwareBuffer(hb, s.colorSpace) }.getOrNull() }

/**
 * The full-screen screenshot path (live translation on Android 14+ uses [takeAppWindowShot]): rate-limited by elapsed real time, with the strips and any mode
 * overlays hidden for the shot, and the capture re-checked for excluded windows (with the
 * caller's [seen], see [excludedOnScreen]) right before the platform call. Without [hide] Quesel's
 * windows stay, and are in the picture: live translation knows where they are.
 */
fun EdgeService.takeShot(seen: MutableMap<Int, String>? = null, gap: Long = 1000, hide: Boolean = true, after: (Bitmap?, Int) -> Unit) {
    // A rebound service is the live one; the old instance's connection no longer exists.
    EdgeService.instance?.let { if (it !== this) { it.takeShot(seen, gap, hide, after); return } }
    // The service was disabled: no retry chain may keep the destroyed instance alive.
    if (EdgeService.instance == null) { after(null, Shots.FAILED); return }
    if (shotInFlight) { App.main.postDelayed({ takeShot(seen, gap, hide, after) }, 100); return }
    val wait = gap - (SystemClock.elapsedRealtime() - lastShot)
    if (wait > 0) { App.main.postDelayed({ takeShot(seen, gap, hide, after) }, wait); return }
    // Claimed from the start of the hide delay, so a second request cannot slip in while the first
    // one's overlays are leaving, nor shoot after they came back.
    shotInFlight = true
    val token = shotToken
    // Wait for hidden overlays to leave the display only when something was visible.
    val delay = if (hide && hideForShot()) Shots.HIDE_MS else 0L
    App.main.postDelayed({
        // Rebound or stopped while the overlays left: the new instance (or the teardown) owns them now.
        if (EdgeService.instance !== this) { endShot(token); after(null, Shots.FAILED); return@postDelayed }
        // Re-check right before the platform call: the screen may have changed while hidden.
        // A running mode can outlive an unlock (a lock without the screen going off).
        if (keyguardLocked()) { if (endShot(token) && hide) showAfterShot(); after(null, Shots.LOCKED); return@postDelayed }
        if (excludedOnScreen(seen)) { if (endShot(token) && hide) showAfterShot(); after(null, Shots.EXCLUDED); return@postDelayed }
        lastShot = SystemClock.elapsedRealtime()
        val answer = answerOnce(token, restore = hide, after)
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(s: AccessibilityService.ScreenshotResult) {
                val bmp = wrap(s)
                answer(bmp, if (bmp != null) 0 else Shots.FAILED)
            }

            override fun onFailure(code: Int) = answer(null, code) })
    }, delay)
}

/** The active app window, else the largest one (one half in split screen); from [windows] already read. */
internal fun activeAppWindow(windows: List<android.view.accessibility.AccessibilityWindowInfo>): android.view.accessibility.AccessibilityWindowInfo? {
    val apps = windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
    val r = android.graphics.Rect()
    return apps.firstOrNull { it.isActive } ?: apps.maxByOrNull { it.getBoundsInScreen(r); r.width().toLong() * r.height() }
}

/**
 * Android 14+: a screenshot of the active app's window alone, for live translation. Quesel's own
 * overlay windows are not part of it, so they need not leave the screen. [after] gets the picture
 * and the window's bounds on screen, or null and an error code (ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
 * for a window that blocks screenshots). Same exclusion checks and limit ([gap]) as [takeShot].
 */
@androidx.annotation.RequiresApi(34)
fun EdgeService.takeAppWindowShot(gap: Long, after: (Bitmap?, android.graphics.Rect?, Int) -> Unit) {
    EdgeService.instance?.let { if (it !== this) { it.takeAppWindowShot(gap, after); return } }
    if (EdgeService.instance == null) { after(null, null, Shots.FAILED); return }
    if (shotInFlight) { App.main.postDelayed({ takeAppWindowShot(gap, after) }, 100); return }
    val wait = gap - (SystemClock.elapsedRealtime() - lastShot)
    if (wait > 0) { App.main.postDelayed({ takeAppWindowShot(gap, after) }, wait); return }
    if (keyguardLocked()) { after(null, null, Shots.LOCKED); return }
    if (excludedOnScreen()) { after(null, null, Shots.EXCLUDED); return }
    // Unreadable while the service disconnects: then there is no window to shoot.
    val all = try { windows } catch (_: RuntimeException) { emptyList() }
    val bounds = android.graphics.Rect()
    val w = activeAppWindow(all)
    w?.getBoundsInScreen(bounds); val windowId = w?.id
    all.forEach(::recycle)
    if (windowId == null) { after(null, null, Shots.FAILED); return }
    lastShot = SystemClock.elapsedRealtime()
    shotInFlight = true
    val answer = answerOnce(shotToken, restore = false) { bmp, code -> after(bmp, if (bmp != null) bounds else null, code) }
    takeScreenshotOfWindow(windowId, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
        override fun onSuccess(s: AccessibilityService.ScreenshotResult) {
            val bmp = wrap(s)
            answer(bmp, if (bmp != null) 0 else Shots.FAILED)
        }

        override fun onFailure(code: Int) = answer(null, code)
    })
}

/**
 * Takes a screenshot straight into RAM (HardwareBuffer -> hardware Bitmap, no copy). [done] runs
 * when this capture is over, whatever the result; the system bubble uses it to come back only
 * after the frame is safe.
 */
fun EdgeService.capture(mode: CaptureMode?, done: (() -> Unit)? = null) = capture(mode, done, ++captureSeq, 0L)

/**
 * [id] identifies the request, so a hold cancelled while its capture waits for the rate limit
 * still drops it; [since] is when this request started waiting for the overlay to close.
 */
private fun EdgeService.capture(mode: CaptureMode?, done: (() -> Unit)?, id: Int, since: Long) {
    // The hold that asked for it was let go while it waited: no rate-limit wait, no shot.
    if (droppedCapture == id) { done?.invoke(); return }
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
    // The app on screen now, kept with the history entry; the windows' packages, for the checks at the shot.
    var source = appOnScreen(); val seen = HashMap<Int, String>()
    if (excludedOnScreen(seen)) { done?.invoke(); return }
    val window = activeWindowKey()
    Shot.t0 = SystemClock.elapsedRealtime()
    ScreenText.start(this)
    takeShot(seen) { bmp, code ->
        if (bmp == null) {
            if (code != Shots.EXCLUDED && code != Shots.LOCKED) Toast.makeText(this,
                if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) getString(R.string.ov_app_blocks_screenshots) else getString(R.string.ov_screenshot_failed, code),
                Toast.LENGTH_SHORT).show()
            // The screen's text (maybe of a window that blocks screenshots) is not kept; after a
            // rebind it belongs to the live instance's capture, which clears it itself.
            if (isCurrent()) ScreenText.clear()
            done?.invoke()
            return@takeShot
        }
        Shot.mark("screenshot")
        // A capture cancelled before it finished, or a service that stopped meanwhile, opens nothing.
        if (droppedCapture == id || EdgeService.instance !== this) { if (isCurrent()) ScreenText.clear(); bmp.recycle(); done?.invoke(); return@takeShot }
        // Another window came up while the overlays left the screen (the hide delay, a queued
        // shot): the app text and the source app were read for the one before. The text is
        // dropped, so OCR reads these pixels, and the source is taken again.
        val windowNow = activeWindowKey()
        val sourceNow = appOnScreen()
        if (excludedOnScreen(seen) || sourceNow in org.quesel.Prefs.excludedApps) { ScreenText.clear(); bmp.recycle(); done?.invoke(); return@takeShot }
        if ((window.isNotEmpty() && windowNow.isNotEmpty() && windowNow != window) || sourceNow != source) {
            source = sourceNow; if (!LauncherHold.settling()) ScreenText.clear() // settling: the app is back, and only then read
        }
        if (holding) { held = bmp; heldSource = source; heldMode = mode } else Shot.open(this, bmp, mode, source)
        done?.invoke()
    }
}

/** At least this long after the overlay was asked to close, so its exit animation is off screen. */
private const val OVERLAY_GONE_MS = 250L
/** An overlay that has not closed by then: the capture is given up. */
private const val OVERLAY_WAIT_MS = 4000L
