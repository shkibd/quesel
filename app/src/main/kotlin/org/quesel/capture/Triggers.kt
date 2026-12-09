package org.quesel.capture

import android.view.Gravity
import org.quesel.Prefs
import org.quesel.core.capture.CaptureMode
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture
import org.quesel.core.capture.TriggerOpen
import org.quesel.core.capture.TriggerIds

/**
 * Screen-edge triggers. Each one is a strip on one edge of the screen with its own gesture, size,
 * position and start mode; its settings are ordinary preferences under `trig_<id>_…` so the
 * settings screens bind to them directly. The ids in use are listed in `triggers`.
 */
class Trigger(val id: String) {
    fun key(name: String) = "trig_${id}_$name"
    private fun b(n: String, d: Boolean) = Prefs.sp.getBoolean(key(n), d)
    private fun s(n: String, d: String) = Prefs.sp.getString(key(n), d)?.takeIf { it.isNotBlank() } ?: d
    // A setting imported from an older build can have another type; its string form is used then.
    private fun i(n: String, d: Int) = runCatching { Prefs.sp.getInt(key(n), d) }.getOrElse { Prefs.sp.getString(key(n), null)?.toIntOrNull() ?: d }

    val enabled get() = b("enabled", true)
    /** bottom | top | left | right; an unknown stored value is the bottom edge. */
    val edgeSide get() = TriggerEdge.of(s("edge", TriggerEdge.BOTTOM.wire)) ?: TriggerEdge.BOTTOM
    /** The stored gesture; null for a value this build does not know (such a strip never fires). */
    val gestureOrNull get() = TriggerGesture.of(s("gesture", TriggerGesture.HOLD.wire))
    /** The settings screen's gesture; an unknown value shows the long-press controls. */
    val gestureKind get() = gestureOrNull ?: TriggerGesture.HOLD
    /** Length along the edge, % of that edge. */
    val lengthPct get() = i("length", 45)
    /** Thickness across the edge, dp. */
    val thicknessDp get() = i("thickness", 20)
    /** Offset along the edge from its centre, % of the edge (right / down positive). */
    val offsetPct get() = i("offset", 0)
    val holdMs get() = i("hold", 450)
    val visible get() = b("visible", true)
    val passthrough get() = b("passthrough", true)
    val haptic get() = b("haptic", true)
    /** Hold gesture: open at the threshold ("hold") or when the finger is lifted ("release"); unknown opens on release. */
    val openMode get() = TriggerOpen.of(s("open", TriggerOpen.HOLD.wire)) ?: TriggerOpen.RELEASE
    /** default (the overlay setting) | select | text | translate; an unknown value opens in Select. */
    val captureMode get() = CaptureMode.of(s("mode", CaptureMode.DEFAULT.pref)) ?: CaptureMode.SELECT

    val vertical get() = edgeSide.vertical
    /** The strip window's gravity: centred on its edge (the offset moves it from there). */
    val gravity get() = when (edgeSide) {
        TriggerEdge.TOP -> Gravity.TOP or Gravity.CENTER_HORIZONTAL; TriggerEdge.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        TriggerEdge.LEFT -> Gravity.LEFT or Gravity.CENTER_VERTICAL; TriggerEdge.RIGHT -> Gravity.RIGHT or Gravity.CENTER_VERTICAL
    }
    /** Whether a hold opens the overlay at the threshold rather than when the finger lifts. */
    val opensAtThreshold get() = openMode == TriggerOpen.HOLD

    fun describe(): String {
        val g = when (gestureKind) {
            TriggerGesture.DOUBLE -> "Double tap"; TriggerGesture.SWIPE -> "Swipe in"; TriggerGesture.HOLD -> "Long press"
        }
        val m = captureMode.takeIf { it != CaptureMode.DEFAULT }?.pref // select | text | translate
        return "$g · ${edgeSide.label} edge · $lengthPct%" + (m?.let { " · opens in $it" } ?: "") +
            if (!enabled) " · off" else ""
    }
}

object Triggers {
    const val KEY = "triggers"

    val ids: List<String> get() = TriggerIds.parse(Prefs.sp.getString(KEY, null))
    val all: List<Trigger> get() = ids.map { Trigger(it) }

    /** Adds a trigger with default settings on [edge]; returns it. The in-memory map updates at once. */
    fun add(edge: TriggerEdge = TriggerEdge.BOTTOM): Trigger {
        val id = TriggerIds.next(ids)
        val t = Trigger(id)
        Prefs.sp.edit().putString(t.key("edge"), edge.wire).putString(KEY, TriggerIds.join(ids + id)).apply()
        return t
    }

    fun remove(id: String) {
        val e = Prefs.sp.edit()
        Prefs.sp.all.keys.filter { it.startsWith("trig_${id}_") }.forEach { e.remove(it) }
        e.putString(KEY, TriggerIds.join(ids - id)).apply()
    }

    /**
     * First start, or settings from before triggers could be added: one bottom strip, taking
     * over the old single strip's settings (edge_*).
     */
    fun migrate() {
        val sp = Prefs.sp
        if (sp.contains(KEY)) return
        val e = sp.edit()
        for ((old, new) in TriggerIds.legacy) sp.all[old]?.let { v ->
            when (v) {
                is Boolean -> e.putBoolean("trig_1_$new", v)
                is Int -> e.putInt("trig_1_$new", v)
                is String -> e.putString("trig_1_$new", v)
            }
        }
        e.putString(KEY, "1").apply()
    }
}
