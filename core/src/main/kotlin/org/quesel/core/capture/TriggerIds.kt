package org.quesel.core.capture

/**
 * The preference keys of screen-edge triggers: the id list and the mapping of the old single
 * strip's `edge_*` settings onto the first trigger. Pure, so an upgrade path can be tested.
 */
object TriggerIds {
    /** The ids in the `triggers` setting, in order. */
    fun parse(raw: String?): List<String> = (raw ?: "").split(',').filter { it.isNotBlank() }

    fun join(ids: List<String>): String = ids.joinToString(",")

    /** The next free id: one above the highest numeric id, so ids of removed triggers are not reused. */
    fun next(ids: List<String>): String = ((ids.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()

    /** Old preference key to new trigger setting name, for the first start with the old strip. */
    val legacy: List<Pair<String, String>> = listOf(
        "edge_enabled" to "enabled", "edge_width" to "length", "edge_height" to "thickness",
        "edge_offset" to "offset", "edge_hold" to "hold", "edge_visible" to "visible",
        "edge_passthrough" to "passthrough", "edge_haptic" to "haptic", "edge_open" to "open",
    )
}
