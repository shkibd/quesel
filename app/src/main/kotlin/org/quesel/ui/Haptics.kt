package org.quesel.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import org.quesel.Prefs

/**
 * Short ticks for the overlay, in the spirit of the system's circle to search. The platform
 * already honours the user's touch-feedback setting and any app-level override; the overlay's
 * own "Haptic feedback" switch only decides whether it asks for feedback at all.
 */
object Haptics {
    fun tick(view: View, type: Int) {
        if (!Prefs.haptics || !view.isAttachedToWindow) return
        view.performHapticFeedback(type)
    }

    /** A text handle or a dragging selection crossing a word boundary. */
    fun segment(view: View) = tick(view,
        if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
        else HapticFeedbackConstants.TEXT_HANDLE_MOVE)
}
