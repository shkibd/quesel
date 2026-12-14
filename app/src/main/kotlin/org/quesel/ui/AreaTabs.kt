package org.quesel.ui

import android.view.ViewGroup
import com.google.android.material.chip.ChipGroup
import org.quesel.R

/**
 * The "Area 1 / Area 2" toggles above the action chips: one on/off option per selection with a
 * close action, plus "Clear all" while several areas are selected. Rendered by the same option
 * row as the action chips, so the compact option style is honoured too. The toggles no longer
 * choose the shown area; they choose which areas the actions send and show.
 */
class AreaTabs(private val group: ChipGroup, private val show: (ViewGroup, List<Opt>) -> Unit) {
    fun render(model: SelectionAreas, toggle: (Int) -> Unit, remove: (Int) -> Unit, clear: () -> Unit) {
        val items = ArrayList<Opt>(model.areas.size + 1)
        model.areas.forEachIndexed { i, area ->
            items += Opt.Toggle(group.context.getString(R.string.set_area, i + 1), null, area.on, onClose = { remove(i) }) { toggle(i) }
        }
        if (model.size > 1) items += Opt.Action(group.context.getString(R.string.set_clear_all), onClick = clear)
        show(group, items)
    }
}
