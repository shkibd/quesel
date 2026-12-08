package org.quesel.ui

import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import com.google.android.material.chip.ChipGroup
import org.quesel.ml.Code

/** [this] in image pixels, the form the actions take. */
fun RectF.toImageRect(): Rect = Rect(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())

/**
 * The separate areas selected in one overlay session. The first is the normal single selection;
 * "Add another area" appends more, up to [MAX], each with its own region, text, codes and panel
 * views.
 */
class SelectionAreas {
    class Area(var rectF: RectF, var rect: Rect, var action: String) {
        var text: String? = null
        /** The panel views built for this area, kept while another area is shown. */
        val views = ArrayList<View>()
        /** Its result page: kind, providers, shown provider, address and how to pick another. */
        var page: Page? = null
        /** The area was switched away from mid-read: run its action again when it is shown. */
        var redo = false
        /** An online action was interrupted by a switch: it must only be run again on request. */
        var interrupted = false
        /** QR/barcode highlights found in this area, and their floating chips on the canvas. */
        val codes = ArrayList<Code>()
        val chipViews = ArrayList<Pair<Code, View>>()
        /** The entity chips built from this area's text; each area has its own, never a shared one. */
        var entityGroup: ChipGroup? = null

        /** Detaches the panel views from [results] to keep them while another area is shown. */
        fun stash(results: ViewGroup) {
            views.clear()
            while (results.childCount > 0) {
                val v = results.getChildAt(0); results.removeViewAt(0)
                // A card caught mid-animation would otherwise stay faded or offset when restored.
                v.animate().cancel(); v.alpha = 1f; v.translationY = 0f
                views += v
            }
        }

        /** Shows the kept panel views again; true when the area has nothing to show yet. */
        fun restore(results: ViewGroup): Boolean {
            results.removeAllViews()
            views.forEach { results.addView(it) }
            return views.isEmpty()
        }
    }

    class Page(val kind: String, val providers: List<Pair<String, String>>, val current: String,
               val url: String, val pick: (String) -> Unit)

    val areas = ArrayList<Area>()
    var active = -1
    val current: Area? get() = areas.getOrNull(active)
    val size: Int get() = areas.size
    val canAdd: Boolean get() = areas.size < MAX

    /** Drops every area and adds [rectF] as the only one (the unchanged single selection). */
    fun replace(rectF: RectF, rect: Rect, action: String): Area {
        areas.clear(); return add(rectF, rect, action)
    }

    fun add(rectF: RectF, rect: Rect, action: String): Area {
        val a = Area(RectF(rectF), Rect(rect), action)
        areas += a; active = areas.lastIndex; return a
    }

    /** Removes [index], keeping the active area pointing at the same selection where possible. */
    fun remove(index: Int): Area? {
        if (index !in areas.indices) return null
        val a = areas.removeAt(index)
        active = when {
            areas.isEmpty() -> -1
            index < active -> active - 1
            index == active -> active.coerceAtMost(areas.lastIndex)
            else -> active
        }
        return a
    }

    fun clear() { areas.clear(); active = -1 }

    companion object { const val MAX = 4 }
}
