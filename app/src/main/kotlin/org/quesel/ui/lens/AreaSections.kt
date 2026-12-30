package org.quesel.ui.lens

import android.view.ViewGroup
import org.quesel.R
import org.quesel.core.ui.SelectionModel
import org.quesel.ui.SelectionAreas

/**
 * The stacked per-area result sections. The active area keeps rendering live into the panel's
 * [results] column; every other on area's kept views are moved into the container above or below
 * it, each under an "Area N" heading. The containers are cleared first, which frees those views
 * (a view has one parent) before a restore can put one back into [results].
 */
internal fun SelectionController.syncAreaSections() {
    val activity = this.activity
    if (!activity.sheetReady) return
    val before = activity.findViewById<ViewGroup>(R.id.area_results_before)
    val after = activity.findViewById<ViewGroup>(R.id.area_results_after)
    before.removeAllViews()
    after.removeAllViews()
    val areas = activity.areas
    if (areas.size <= 1) return
    for ((i, area) in areas.areas.withIndex()) when (SelectionModel.areaSlot(i, areas.active, area.on)) {
        SelectionModel.AreaSlot.BEFORE -> section(before, i, area, withViews = true)
        SelectionModel.AreaSlot.AFTER -> section(after, i, area, withViews = true)
        SelectionModel.AreaSlot.ACTIVE -> {
            // Its views are the live results; only the heading goes into the column, as its last item.
            activity.renderer.section(activity.getString(R.string.set_area, i + 1), before)
        }
        SelectionModel.AreaSlot.OFF -> Unit
    }
}

/** One area's heading, its kept views (unless it is the live one) and an interrupted action's retry card. */
private fun SelectionController.section(container: ViewGroup, i: Int, area: SelectionAreas.Area, withViews: Boolean) {
    val activity = this.activity
    activity.renderer.section(activity.getString(R.string.set_area, i + 1), container)
    if (!withViews) return
    area.panel.views.forEach { container.addView(it) }
    if (area.state == SelectionAreas.AreaState.FRESH) return
    val message = when (area.action) {
        SelectionAction.IMAGE -> R.string.ov_interrupted_image_search
        SelectionAction.TRANSLATE -> R.string.ov_interrupted_translation
        SelectionAction.SEARCH -> R.string.ov_interrupted_web_search
        SelectionAction.CHAT -> R.string.ov_interrupted_chat
        else -> R.string.ov_interrupted_text_read
    }
    activity.renderer.cardIn(container, activity.getString(message), activity.getString(R.string.ov_run_again)) {
        rerunArea(i)
    }
}

/** Turns one area on or off; the last on area cannot be turned off, and the shown area stays on. */
internal fun SelectionController.toggleArea(i: Int) {
    val areas = activity.areas
    val area = areas.areas.getOrNull(i) ?: return
    if (area.on && !SelectionModel.canTurnOff(areas.areas.map { it.on }, i)) return
    area.on = !area.on
    if (!area.on && i == areas.active) {
        // The live column must belong to an area that is on; the next on one takes its place.
        val next = areas.selected.firstOrNull()
        if (next != null) switchArea(areas.areas.indexOf(next)) else syncAreas()
    } else syncAreas()
}

/** A non-active section's retry card: show that area and run its action again. */
internal fun SelectionController.rerunArea(i: Int) {
    val area = activity.areas.areas.getOrNull(i) ?: return
    // NEEDS_RERUN is the automatic case and switchArea runs it; INTERRUPTED waits for this tap.
    val manual = area.state == SelectionAreas.AreaState.INTERRUPTED
    switchArea(i)
    if (manual && activity.areas.areas.getOrNull(i) === area && activity.areas.active == i) onSelection(area.rectF, area.action)
}
