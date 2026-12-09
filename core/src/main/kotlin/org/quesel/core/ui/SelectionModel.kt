package org.quesel.core.ui

/** Pure active-index rules for a list of selected areas. */
object SelectionModel {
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
}
