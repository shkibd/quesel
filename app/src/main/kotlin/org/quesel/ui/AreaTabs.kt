package org.quesel.ui

import android.view.ViewGroup
import com.google.android.material.chip.ChipGroup

/** One option of a row; [selected] non-null makes it part of a single-choice row. */
class Opt(val label: String, val icon: Int?, val selected: Boolean?, val onClose: (() -> Unit)? = null, val onClick: () -> Unit)

/**
 * The "Area 1 / Area 2" tabs above the action chips: one option per selection with a close
 * action, plus "Clear all" while several areas are selected. Rendered by the same option row as
 * the action chips, so the compact option style is honoured too.
 */
class AreaTabs(private val group: ChipGroup, private val show: (ViewGroup, List<Opt>) -> Unit) {
    fun render(model: SelectionAreas, pick: (Int) -> Unit, remove: (Int) -> Unit, clear: () -> Unit) {
        val items = model.areas.mapIndexed { i, _ ->
            Opt("Area ${i + 1}", null, i == model.active, { remove(i) }) { pick(i) }
        }.toMutableList()
        if (model.size > 1) items += Opt("Clear all", null, null, null) { clear() }
        show(group, items)
    }
}
