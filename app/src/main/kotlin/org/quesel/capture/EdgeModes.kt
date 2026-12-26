package org.quesel.capture

import org.quesel.runSafely

/**
 * The screen modes that run on the accessibility service: scrolling capture, live translation
 * and the sound search bar ([LiveSound]). Kept out of [EdgeService] so the service stays the small trigger and screenshot
 * host; at most one of the modes runs at a time.
 */
object EdgeModes {
    private var longShot: LongCapture? = null
    private var live: LiveTranslate? = null

    val liveActive: Boolean get() = live != null
    val longActive: Boolean get() = longShot != null
    val modeActive: Boolean get() = live != null || longShot != null || LiveSound.active

    /** Starts a long capture; false when one is already running. */
    fun startLongShot(svc: EdgeService): Boolean {
        if (longShot != null) return false
        live?.stop(reason = null); LiveSound.close()
        LongCapture(svc).also { longShot = it; svc.refreshEventFilter(); it.start() }
        return true
    }

    /** Starts live translation; false while a long capture runs, or when its windows could not be shown. */
    fun startLiveTranslate(svc: EdgeService, from: LiveControl.Origin? = null): Boolean {
        if (longShot != null) { from?.picture?.recycle(); return false }
        if (live != null) { from?.picture?.recycle(); from?.shown?.invoke(); return true }
        LiveSound.close()
        val mode = LiveTranslate(svc, from)
        if (!mode.start()) return false
        live = mode
        svc.refreshEventFilter()
        return true
    }

    /**
     * One capture at a time: an explicit capture ends the running mode before its own screenshot.
     * The modes remove their own overlay windows synchronously in stop/cancel.
     */
    fun stopAllForCapture(svc: EdgeService) {
        live?.stop(reason = null)
        live = null
        longShot?.cancel()
        longShot = null; LiveSound.close()
        svc.refreshEventFilter()
    }

    /** Clears the long capture reference; an old session cannot clear a newer one. */
    fun longFinished(capture: LongCapture? = null) {
        if (capture == null || longShot === capture) longShot = null
        EdgeService.instance?.let { runSafely { it.refreshEventFilter() } } // gone: harmless
    }

    fun liveFinished(svc: EdgeService, mode: LiveTranslate? = null) {
        if (mode == null || live === mode) live = null
        runSafely { svc.refreshEventFilter() } // the old service may already be gone
    }

    fun onForeground(own: Boolean) { live?.checkExcluded(own); LiveSound.onForeground() }

    fun onScroll(e: android.view.accessibility.AccessibilityEvent) { live?.onScroll(e) }

    /** A lock or screen-off: a long capture, running or being composed, opens nothing, and sound search ends. */
    fun onLocked() { longShot?.screenLocked(); LiveSound.onLocked() }

    /** A long capture cannot stitch frames of two orientations; live translation's boxes are stale. */
    fun onRotated() {
        longShot?.rotated()
        live?.onRotated(); LiveSound.onRotated()
    }

    /** The app's content changed (live translation on Android 13 and older takes shots only then). */
    fun onContentChanged() { live?.onChanged(settled = false) }

    /** The modes hide their overlay windows and Stop pills for a screenshot. */
    fun hideForShot() {
        live?.hideForShot()
        longShot?.hideForShot(); LiveSound.hideForShot(true)
    }

    fun showAfterShot() {
        live?.showAfterShot()
        longShot?.showAfterShot(); LiveSound.hideForShot(false)
    }

    fun stopAll(svc: EdgeService) {
        live?.stop(reason = null); live = null
        longShot?.cancel(); longShot = null; LiveSound.close()
    }
}
