package org.quesel.ui.lens

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import org.quesel.R
import org.quesel.ui.LensActivity
import org.quesel.ui.SelectionAreas

/**
 * Brings the results of an area that was just added into view: they come below those of the areas
 * before it. The view follows them until the user scrolls or another area is shown; a job of an
 * older area that finishes meanwhile moves nothing.
 */
internal class AreaReveal(private val activity: LensActivity) {
    private val scroller = activity.findViewById<NestedScrollView>(R.id.scroll)
    /** The headings and results of the areas before the active one; its own heading is the last child. */
    private val before = activity.findViewById<ViewGroup>(R.id.area_results_before)
    private val usualPadding = scroller.paddingBottom
    /** The area there is room for below, and whether the view still follows it. */
    private var area: SelectionAreas.Area? = null
    private var following = false

    init {
        for (part in listOf<View>(before, activity.results)) part.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (area != null) scroller.post(::follow) }
        listenForTouch()
    }

    fun show(added: SelectionAreas.Area?) { area = added; following = true; follow() }

    private fun follow() {
        val a = area ?: return
        if (a !== activity.areas.current) { area = null; scroller.updatePadding(bottom = usualPadding); return }
        val heading = before.getChildAt(before.childCount - 1)
        if (!following || heading == null) return
        val y = before.top + heading.top
        // The half open panel shows only the upper part of the scroller, so results may all fit in
        // it and still lie below the screen: as much room is added as brings the heading to the top.
        val below = scroller.getChildAt(0).height - y
        scroller.updatePadding(bottom = (scroller.height - scroller.paddingTop - below).coerceAtLeast(usualPadding))
        scroller.scrollTo(0, y)
    }

    /** Only watches: the scroller handles the touch itself. */
    @SuppressLint("ClickableViewAccessibility")
    private fun listenForTouch() = scroller.setOnTouchListener { _, e ->
        if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE) following = false
        false
    }
}
