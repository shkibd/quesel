package org.quesel.core.capture

/** One screen-edge strip as the Ready row sees it; [enabled] is the strip's own switch. */
class ReadyTrigger(val enabled: Boolean, val edge: TriggerEdge, val gesture: TriggerGesture)

/**
 * The instruction the Ready row gives, chosen from the ways the overlay can really be opened.
 * A disabled strip cannot fire, so it never appears in the hint; without a strip the bubble and
 * the assistant gesture are the remaining ways to start the overlay.
 */
sealed class ReadyHint {
    /** The same gesture on one or more edges. */
    data class Gesture(val gesture: TriggerGesture, val edges: List<TriggerEdge>) : ReadyHint()

    /** Different gestures: the hint names their edges rather than inventing one instruction. */
    data class Mixed(val edges: List<TriggerEdge>) : ReadyHint()

    object Assistant : ReadyHint()
    object Bubble : ReadyHint()
    object None : ReadyHint()

    companion object {
        fun of(triggers: List<ReadyTrigger>, bubble: Boolean, assistant: Boolean): ReadyHint {
            val active = triggers.filter { it.enabled }
            if (active.isNotEmpty()) {
                val gestures = active.map { it.gesture }.distinct()
                val edges = active.map { it.edge }.distinct()
                return if (gestures.size == 1) Gesture(gestures.first(), edges) else Mixed(edges)
            }
            return when {
                assistant -> Assistant
                bubble -> Bubble
                else -> None
            }
        }
    }
}
