package org.quesel.ui

import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import com.google.android.material.chip.ChipGroup
import org.quesel.ml.Code

/** [this] in image pixels, the form the actions take. */
fun RectF.toImageRect(): Rect = Rect(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())

/** The pure form the core text geometry works on. */
fun Rect.toPixelRect(): org.quesel.core.ocr.PixelRect =
    org.quesel.core.ocr.PixelRect(left, top, right, bottom)

/**
 * The separate areas selected in one overlay session. The first is the normal single selection;
 * "Add another area" appends more, up to [MAX], each with its own region, text, codes and panel.
 */
class SelectionAreas {
    /** What a running action for one area needs to know after the user switched away and back. */
    enum class AreaState { FRESH, NEEDS_RERUN, INTERRUPTED }

    class Area(var rectF: RectF, var action: org.quesel.ui.lens.SelectionAction) {
        /** Whether the area takes part: its section and the actions are only for the areas that are on. */
        var on = true
        /** Image-pixel form of [rectF], computed so the two geometry forms cannot disagree. */
        val rect: Rect get() = rectF.toImageRect()
        /** The object a tap found here; null for a drawn or resized area. */
        var found: org.quesel.core.vision.ObjectOutline? = null
        /** An image search sends only [found], on white, instead of the whole rectangle. */
        var alone = org.quesel.Prefs.objectAlone
        var text: String? = null
        /** The translation route this action began with; null when no safe plan could be kept. */
        var translationPlan: org.quesel.core.net.TranslationPlan? = null
        var state = AreaState.FRESH
        /** QR/barcode highlights found in this area. */
        val codes = ArrayList<Code>()
        val panel = Panel()
    }

    /** Everything the panel shows for one area, kept while another area is shown. */
    class Panel {
        val views = ArrayList<View>()
        var page: Page? = null
        /** The entity chips built from this area's text; each area has its own, never a shared one. */
        var entityGroup: ChipGroup? = null
        val chipViews = ArrayList<Pair<Code, View>>()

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

    /** One result page of an area: kind, providers, shown provider, address and how to pick another. */
    class Page(val kind: org.quesel.ui.lens.ResultKind, val providers: List<Pair<String, String>>, val current: String,
               val url: String, val pick: (String) -> Unit)

    val areas = ArrayList<Area>()
    var active = -1
    val current: Area? get() = areas.getOrNull(active)
    /** The areas that are on, in order: what the image search and the AI chat send. */
    val selected: List<Area> get() = areas.filter { it.on }
    /** The edge of the object an image search of [rect] sends alone; null when it sends the whole rectangle. */
    fun aloneIn(rect: Rect): FloatArray? = areas.firstOrNull { it.alone && it.rect == rect }?.found?.loop
    val size: Int get() = areas.size
    val canAdd: Boolean get() = areas.size < MAX

    /** Drops every area and adds [rectF] as the only one (the unchanged single selection). */
    fun replace(rectF: RectF, action: org.quesel.ui.lens.SelectionAction): Area {
        areas.clear(); return add(rectF, action)
    }

    fun add(rectF: RectF, action: org.quesel.ui.lens.SelectionAction): Area {
        val a = Area(RectF(rectF), action)
        areas += a; active = areas.lastIndex; return a
    }

    /** Removes [index], keeping the active area pointing at the same selection where possible. */
    fun remove(index: Int): Area? {
        if (index !in areas.indices) return null
        val a = areas.removeAt(index)
        active = org.quesel.core.ui.SelectionModel.activeAfterRemove(active, index, areas.size)
        return a
    }

    fun clear() { areas.clear(); active = -1 }

    companion object { const val MAX = 4 }
}
