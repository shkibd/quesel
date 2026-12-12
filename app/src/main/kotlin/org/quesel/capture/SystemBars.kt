package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.WindowInsets
import android.view.WindowManager

/**
 * The status bar (with the cutout) and navigation bar heights in screen pixels: fixed rows of a
 * captured frame, even when the clock or an icon in them changes. Call on the main thread.
 * Unknown insets read as 0, so a capture keeps the whole frame.
 */
internal fun systemBarInsets(svc: AccessibilityService): Pair<Int, Int> = logged("system bar insets") {
    val wm = svc.getSystemService(WindowManager::class.java) ?: return@logged 0 to 0
    val i = wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
    i.top to i.bottom
}.getOrDefault(0 to 0)

/** The whole display bounds in screen pixels: the fallback when no window's bounds are readable. */
internal fun displayBounds(svc: AccessibilityService): Rect =
    svc.resources.displayMetrics.let { Rect(0, 0, it.widthPixels, it.heightPixels) }
