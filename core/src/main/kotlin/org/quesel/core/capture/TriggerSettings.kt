package org.quesel.core.capture

/**
 * The screen edge a trigger strip sits on; [wire] is the `trig_<id>_edge` setting and [label]
 * the settings row. An unknown stored value falls back to [BOTTOM] (see `Trigger.edgeSide`).
 */
enum class TriggerEdge(val wire: String, val label: String) {
    BOTTOM("bottom", "Bottom"),
    TOP("top", "Top"),
    LEFT("left", "Left"),
    RIGHT("right", "Right"),
    ;

    /** A strip on the left or right edge runs vertically. */
    val vertical get() = this == LEFT || this == RIGHT

    /** How far a finger moved from ([dx], [dy]) away from this edge, into the screen. */
    fun inward(dx: Float, dy: Float): Float = when (this) {
        TOP -> dy; LEFT -> dx; RIGHT -> -dx; BOTTOM -> -dy
    }

    companion object {
        /** The edge [wire] names, or null for an unknown value. */
        fun of(wire: String?): TriggerEdge? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * A trigger's gesture; [wire] is the `trig_<id>_gesture` setting.
 * An unknown stored value falls back to [HOLD] (see `Trigger.gestureKind`).
 */
enum class TriggerGesture(val wire: String) {
    HOLD("hold"),
    DOUBLE("double"),
    SWIPE("swipe"),
    ;

    companion object {
        /** The gesture [wire] names, or null for an unknown value. */
        fun of(wire: String?): TriggerGesture? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * When a hold opens the overlay; [wire] is the `trig_<id>_open` setting.
 * An unknown stored value opens when the finger lifts ([RELEASE], see `Trigger.openMode`).
 */
enum class TriggerOpen(val wire: String) {
    HOLD("hold"),
    RELEASE("release"),
    ;

    companion object {
        /** The choice [wire] names, or null for an unknown value. */
        fun of(wire: String?): TriggerOpen? = entries.firstOrNull { it.wire == wire }
    }
}
