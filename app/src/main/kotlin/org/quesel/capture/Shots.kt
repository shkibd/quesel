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
    /** The hidden overlays need a frame or two to leave the screen before it is captured. */
    const val HIDE_MS = 120L
}

/**
 * Whether an excluded app is visible anywhere on screen right now: in the focused window, in
 * the other half of split screen, or under a dialog or panel of another app. Every capture
 * path (triggers, bubble, tiles, long screenshots, live translation) checks this just before
 * taking the screenshot.
 */
fun EdgeService.excludedOnScreen(): Boolean {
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

/** The app in the focused window, or the last package reported by a window change. */
fun EdgeService.appOnScreen(): String =
    rootInActiveWindow?.packageName?.toString().orEmpty().ifEmpty { foreground }

/**
 * The one screenshot path for triggers and the two modes: rate-limited by elapsed real time,
 * with the strips and any mode overlays hidden for the shot, and the capture re-checked for
 * excluded windows immediately before the platform call.
 */
fun EdgeService.takeShot(after: (Bitmap?, Int) -> Unit) {
    // A rebound service is the live one; the old instance's connection no longer exists.
    EdgeService.instance?.let { if (it !== this) { it.takeShot(after); return } }
    if (shotInFlight) { App.main.postDelayed({ takeShot(after) }, 100); return }
    val wait = 1000 - (SystemClock.elapsedRealtime() - lastShot)
    if (wait > 0) { App.main.postDelayed({ takeShot(after) }, wait); return }
    // Wait for hidden overlays to leave the display only when something was visible.
    val delay = if (hideForShot()) Shots.HIDE_MS else 0L
    App.main.postDelayed({
        if (EdgeService.instance !== this) { showAfterShot(); after(null, Shots.FAILED); return@postDelayed }
        // Re-check right before the platform call: the screen may have changed while hidden.
        if (excludedOnScreen()) { showAfterShot(); after(null, Shots.EXCLUDED); return@postDelayed }
        lastShot = SystemClock.elapsedRealtime()
        shotInFlight = true
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(s: AccessibilityService.ScreenshotResult) {
                val hb = s.hardwareBuffer
                val bmp = Bitmap.wrapHardwareBuffer(hb, s.colorSpace)
                hb.close()
                shotInFlight = false
                showAfterShot()
                after(bmp, 0)
            }

            override fun onFailure(code: Int) {
                shotInFlight = false
                showAfterShot()
                after(null, code)
            }
        })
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
    if (shotInFlight) { App.main.postDelayed({ takeAppWindowShot(after) }, 100); return }
    val wait = 1000 - (SystemClock.elapsedRealtime() - lastShot)
    if (wait > 0) { App.main.postDelayed({ takeAppWindowShot(after) }, wait); return }
    if (excludedOnScreen()) { after(null, null, Shots.EXCLUDED); return }
    val apps = runCatching { windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION } }.getOrDefault(emptyList())
    val bounds = android.graphics.Rect()
    fun area(w: android.view.accessibility.AccessibilityWindowInfo) = bounds.also { w.getBoundsInScreen(it) }.let { it.width().toLong() * it.height() }
    val w = apps.firstOrNull { it.isActive } ?: apps.maxByOrNull { area(it) }
    if (w == null) { after(null, null, Shots.FAILED); return }
    w.getBoundsInScreen(bounds)
    lastShot = SystemClock.elapsedRealtime()
    shotInFlight = true
    takeScreenshotOfWindow(w.id, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
        override fun onSuccess(s: AccessibilityService.ScreenshotResult) {
            val hb = s.hardwareBuffer
            val bmp = Bitmap.wrapHardwareBuffer(hb, s.colorSpace)
            hb.close()
            shotInFlight = false
            after(bmp, bounds, 0)
        }

        override fun onFailure(code: Int) {
            shotInFlight = false
            after(null, null, code)
        }
    })
}

/**
 * Takes a screenshot straight into RAM (HardwareBuffer -> hardware Bitmap, no copy). [done] runs
 * when this capture is over, whatever the result; the system bubble uses it to come back only
 * after the frame is safe.
 */
fun EdgeService.capture(mode: String?, done: (() -> Unit)? = null) {
    // One capture at a time: a trigger ends live translation or a long capture first.
    EdgeModes.stopAllForCapture(this)
    val wait = 1000 - (SystemClock.elapsedRealtime() - lastShot)
    if (wait > 0) {
        done?.let { pendingCaptureDone += it }
        if (capturePending) return
        capturePending = true
        App.main.postDelayed({
            capturePending = false
            val queued = pendingCaptureDone.toList()
            pendingCaptureDone.clear()
            capture(mode) { queued.forEach { it() } }
        }, wait)
        return
    }
    dropPending = false
    // The app on screen now: kept with the history entry, and checked against the exclusions.
    val source = appOnScreen()
    if (excludedOnScreen()) { done?.invoke(); return }
    Shot.t0 = SystemClock.elapsedRealtime()
    ScreenText.start(this)
    takeShot { bmp, code ->
        if (bmp == null) {
            if (code != Shots.EXCLUDED) Toast.makeText(this,
                if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) "This app blocks screenshots" else "Screenshot failed ($code)",
                Toast.LENGTH_SHORT).show()
            done?.invoke()
            return@takeShot
        }
        Shot.mark("screenshot")
        // A capture cancelled before it finished, or a service that stopped meanwhile, opens nothing.
        if (dropPending || EdgeService.instance !== this) { dropPending = false; bmp.recycle(); done?.invoke(); return@takeShot }
        if (holding) { held = bmp; heldSource = source; heldMode = mode } else Shot.open(this, bmp, mode, source)
        done?.invoke()
    }
}
