package org.quesel.core.ui

/** Pure active-index rules for a list of selected areas. */
object SelectionModel {
    /** Where an area's section goes in the panel's stacked per-area result column. */
    enum class AreaSlot { OFF, BEFORE, ACTIVE, AFTER }

    /**
     * The active index after [removed] was taken out, for a list that now has [size] items
     * (post-removal size, the contract of SelectionAreas.remove).
     */
    fun activeAfterRemove(active: Int, removed: Int, size: Int): Int = when {
        size <= 0 -> -1
        removed < active -> active - 1
        removed == active -> active.coerceAtMost(size - 1)
        else -> active
    }

    /** The area at [index] goes above the live column, is the live one, or goes below it. */
    fun areaSlot(index: Int, active: Int, on: Boolean): AreaSlot = when {
        !on -> AreaSlot.OFF
        index < active -> AreaSlot.BEFORE
        index > active -> AreaSlot.AFTER
        else -> AreaSlot.ACTIVE
    }

    /** Whether the area at [index] may be switched off: the last on area always stays on. */
    fun canTurnOff(on: List<Boolean>, index: Int): Boolean {
        val current = on.getOrNull(index) ?: return false
        return !current || on.count { it } > 1
    }
}
