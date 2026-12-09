package org.quesel.capture

import android.graphics.PixelFormat
import android.graphics.Rect
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager

/**
 * The one recipe for Quesel's accessibility-overlay windows: above the app, not focusable unless
 * asked, above the status bar and cutout, and sized here rather than by the system bars.
 * Keeping it in one place stops the strip, bubble, pins and mode controls from drifting apart.
 */
internal object OverlayWindow {
    fun params(
        width: Int,
        height: Int,
        touchable: Boolean = true,
        focusable: Boolean = false,
        watchOutsideTouch: Boolean = false,
        gravity: Int = Gravity.TOP or Gravity.LEFT,
        title: String? = null,
    ): WindowManager.LayoutParams = WindowManager.LayoutParams(
        width, height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) or
            (if (watchOutsideTouch) WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0),
        PixelFormat.TRANSLUCENT,
    ).apply {
        this.gravity = gravity
        this.title = title
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        setFitInsetsTypes(0)
    }

    /** The display area not covered by the status/navigation bars or a display cutout. */
    fun area(wm: WindowManager): Rect {
        val m = wm.currentWindowMetrics
        val i = m.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        return Rect(i.left, i.top, m.bounds.width() - i.right, m.bounds.height() - i.bottom)
    }

    /** How much of the bottom edge the navigation bar or gesture handle covers. */
    fun bottomInset(wm: WindowManager): Int =
        wm.currentWindowMetrics.bounds.height() - area(wm).bottom
}
