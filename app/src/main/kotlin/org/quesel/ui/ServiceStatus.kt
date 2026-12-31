package org.quesel.ui

import android.app.role.RoleManager
import android.content.Context
import android.icu.text.ListFormatter
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.A11yState
import org.quesel.capture.Triggers
import org.quesel.capture.accessibilityState
import org.quesel.core.capture.ReadyHint
import org.quesel.core.capture.ReadyTrigger
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.capture.TriggerGesture

/** Whether Quesel can be called up, and how: by the accessibility service, or as the [assistant]. */
internal class ServiceStatus(private val state: A11yState, private val assistant: Boolean) {
    /** Android stopped the service after a crash. */
    val stopped get() = state == A11yState.STOPPED
    val ready get() = state == A11yState.RUNNING || (state == A11yState.OFF && assistant)

    /** What to do next, in whole sentences: the ways that work now, or what the service is for. */
    fun text(c: Context): String {
        // The instruction follows the strips that can actually fire, not a fixed bottom edge.
        val hint = if (state == A11yState.RUNNING) ReadyHint.of(
            Triggers.all.map { ReadyTrigger(it.enabled, it.edgeSide, it.gestureKind) },
            bubble = Prefs.bubbleOn, assistant = assistant,
        ) else null
        val service = when (state) {
            A11yState.STOPPED -> c.getString(R.string.set_a11y_stopped_hint)
            A11yState.RUNNING -> hint(c, hint ?: ReadyHint.None)
            A11yState.OFF -> c.getString(if (assistant) R.string.set_a11y_off_hint else R.string.set_setup_service_off)
        }
        return if (assistant && hint != ReadyHint.Assistant) service + "\n" + c.getString(R.string.set_assistant_hint) else service
    }

    /** The whole sentence for [hint]; the edges and the gesture are arguments of one resource. */
    private fun hint(c: Context, hint: ReadyHint): String = when (hint) {
        is ReadyHint.Gesture -> {
            val action = c.getString(when (hint.gesture) {
                TriggerGesture.HOLD -> R.string.set_ready_hold_action
                TriggerGesture.DOUBLE -> R.string.set_ready_double_action
                TriggerGesture.SWIPE -> R.string.set_ready_swipe_action
            })
            c.getString(if (hint.edges.size == 1) R.string.set_ready_gesture_one else R.string.set_ready_gesture_edges, action, names(c, hint.edges))
        }
        is ReadyHint.Mixed -> c.getString(
            if (hint.edges.size == 1) R.string.set_ready_mixed_one else R.string.set_ready_mixed_edges, names(c, hint.edges))
        ReadyHint.Assistant -> c.getString(R.string.set_ready_assistant)
        ReadyHint.Bubble -> c.getString(R.string.set_ready_bubble)
        ReadyHint.None -> c.getString(R.string.set_ready_no_trigger)
    }

    private fun names(c: Context, edges: List<TriggerEdge>): String =
        ListFormatter.getInstance().format(*edges.map { c.getString(name(it)) }.toTypedArray())

    private fun name(edge: TriggerEdge): Int = when (edge) {
        TriggerEdge.BOTTOM -> R.string.set_edge_name_bottom
        TriggerEdge.TOP -> R.string.set_edge_name_top
        TriggerEdge.LEFT -> R.string.set_edge_name_left
        TriggerEdge.RIGHT -> R.string.set_edge_name_right
    }

    companion object {
        /** A stopped service that comes back with the app needs about this long to connect. */
        const val RECHECK_MS = 1500L

        fun of(c: Context) = ServiceStatus(accessibilityState(c),
            c.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT))
    }
}
