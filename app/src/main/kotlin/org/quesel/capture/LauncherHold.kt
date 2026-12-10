package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import org.quesel.App
import org.quesel.runSafely
import org.quesel.ui.dp
import org.quesel.ui.LensActivity

/**
 * The overlay and the launcher's own gesture on the bottom edge (COMPROMISES.md 2). With gesture
 * navigation the launcher starts its recents transition as soon as a finger touches the gesture
 * area. An overlay opened while that finger is still down opens inside the transition, and Android
 * then either takes it as a task switched to from recents, with Home right under it (closing it
 * lands on Home), or the launcher returns to its app over it (Dimensity, 2026-12-10, from the
 * shell's recents log). So before an overlay opens there under the finger, [endLauncherGesture]
 * ends the launcher's gesture, and [refront] keeps the overlay in front while the hold settles.
 */
object LauncherHold {
    const val REFRONT_DELAY_MS = 350L
    /** How long after the lift the overlay is brought back whenever it is covered. */
    const val REFRONT_FOR_MS = 1500L
    /** One frame after the window's first frame is committed, so input knows the window. */
    private const val FRAME_MS = 16L
    private const val GIVE_UP_MS = 1000L

    /**
     * Ends the launcher's gesture before an overlay opens at the threshold. A touch injected on a
     * window of ours makes Android cancel the finger's touch stream for every receiver, the
     * launcher's gesture monitors included, so the launcher returns to its app now instead of at
     * the lift. The window sits on the status bar, where a tap does nothing, and the touch waits
     * until the window's frame is on screen: otherwise it would reach whatever is under it.
     */
    fun endLauncherGesture(svc: EdgeService) {
        val v = View(svc)
        val lp = OverlayWindow.params(svc.dp(48), svc.dp(16), gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        if (runSafely { svc.wm.addView(v, lp) }.isFailure) return
        val remove = { if (v.isAttachedToWindow) runSafely { svc.wm.removeView(v) } }
        v.viewTreeObserver.registerFrameCommitCallback {
            v.postDelayed({
                if (!v.isAttachedToWindow || v.width == 0) return@postDelayed
                val at = IntArray(2).also(v::getLocationOnScreen)
                val path = Path().apply { moveTo(at[0] + v.width / 2f, at[1] + v.height / 2f) }
                val tap = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 1)).build()
                val done = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription?) { remove() }
                    override fun onCancelled(g: GestureDescription?) { remove() }
                }
                if (!svc.dispatchGesture(tap, done, null)) remove()
            }, FRAME_MS)
        }
        v.postDelayed({ remove() }, GIVE_UP_MS) // whatever happens, the window goes
    }

    /** Gesture navigation: no tappable navigation bar, and a gesture area along the bottom. */
    fun gestureNavigation(c: Context): Boolean {
        val insets = c.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.windowInsets ?: return false
        return insets.getInsets(WindowInsets.Type.tappableElement()).bottom == 0 &&
            insets.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom > 0
    }

    /**
     * Lists the overlay's task in recents while a hold settles, or takes it out again. Android
     * keeps a task excluded from recents only while it is the most recent one: an app coming over
     * the overlay would remove it at once, before [refront] could bring it back.
     */
    fun listTask(a: LensActivity, listed: Boolean) {
        if (a.listedInRecents == listed) return
        a.listedInRecents = listed
        val am = a.getSystemService(ActivityManager::class.java) ?: return
        runSafely { am.appTasks.firstOrNull { it.taskInfo?.taskId == a.taskId }?.setExcludeFromRecents(!listed) }
    }

    /**
     * After the lift, until [until]: brings the overlay back in front whenever it is covered, then
     * takes its task out of recents again. It never starts an overlay the user has closed.
     */
    fun refront(svc: Context, until: Long) {
        if (EdgeService.instance !== svc) return
        val lens = LensActivity.current
        if (lens != null && (lens.isFinishing || lens.closing)) return
        if (SystemClock.elapsedRealtime() > until) { lens?.let { listTask(it, false) }; return }
        if (lens != null && !LensActivity.resumedNow) svc.startActivity(Intent(svc, LensActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .putExtra("refront", true))
        // With no overlay yet (the finger lifted before the screenshot came back) it looks again.
        App.main.postDelayed({ refront(svc, until) }, REFRONT_DELAY_MS)
    }
}
