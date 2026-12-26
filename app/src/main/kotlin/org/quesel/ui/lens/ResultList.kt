package org.quesel.ui.lens

import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager

/** With an offset: without one, the layout can place a row it already had outside the list, and all others after it. */
internal fun RecyclerView.toTop() { (layoutManager as? StaggeredGridLayoutManager)?.scrollToPositionWithOffset(0, 0) }

/** Rows that leave from the top can cost the layout its place, and it stays empty: it starts over. */
internal fun RecyclerView.revive() {
    val rows = adapter
    if (!isVisible || isLayoutRequested || childCount > 0 || rows == null || rows.itemCount == 0) return
    adapter = null; adapter = rows
}
