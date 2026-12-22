package org.quesel.capture

import org.quesel.App
import org.quesel.R
import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture

/** The edge's name on its own, as a list entry or a summary part ("Bottom"). */
internal val TriggerEdge.nameRes: Int get() = when (this) {
    TriggerEdge.BOTTOM -> R.string.ov_edge_bottom
    TriggerEdge.TOP -> R.string.ov_edge_top
    TriggerEdge.LEFT -> R.string.ov_edge_left
    TriggerEdge.RIGHT -> R.string.ov_edge_right
}

/** The trigger's one-line summary on the Activation page ("Long press · Bottom edge · 45%"). */
fun Trigger.describe(): String {
    val ctx = App.instance
    val g = ctx.getString(when (gestureKind) {
        TriggerGesture.DOUBLE -> R.string.ov_gesture_double; TriggerGesture.SWIPE -> R.string.ov_gesture_swipe; TriggerGesture.HOLD -> R.string.ov_gesture_hold
    })
    val edge = ctx.getString(edgeSide.nameRes)
    val m = when (captureMode) { CaptureMode.SELECT -> R.string.ov_mode_select; CaptureMode.TEXT -> R.string.ov_mode_text
        CaptureMode.TRANSLATE -> R.string.ov_mode_translate; CaptureMode.DEFAULT -> null }?.let(ctx::getString)
    return when {
        m != null && !enabled -> ctx.getString(R.string.ov_trigger_summary_mode_off, g, edge, lengthPct, m)
        m != null -> ctx.getString(R.string.ov_trigger_summary_mode, g, edge, lengthPct, m)
        !enabled -> ctx.getString(R.string.ov_trigger_summary_off, g, edge, lengthPct)
        else -> ctx.getString(R.string.ov_trigger_summary, g, edge, lengthPct)
    }
}
