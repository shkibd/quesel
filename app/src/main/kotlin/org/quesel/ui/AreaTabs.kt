package org.quesel.ui

import android.view.View
import android.view.ViewGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import org.quesel.Prefs
import org.quesel.R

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

/**
 * Fills [group] with options, either as Material chips or, with the compact style setting,
 * as a single line of text options separated by "|" (the selected one in the accent colour).
 */
private val SEPARATOR = Any()

internal fun LensActivity.options(group: ViewGroup, items: List<Opt>) {
    // The same options again (e.g. refreshed once a reading finishes): swap without re-animating.
    val sig = items.joinToString("\u0000") { it.label + it.selected }
    quietAdds = group.getTag(R.id.actions) == sig
    group.setTag(R.id.actions, sig)
    group.removeAllViews()
    val compact = Prefs.compactOptions
    (group as? ChipGroup)?.chipSpacingHorizontal = if (compact) 0 else optDp(8)
    for ((i, o) in items.withIndex()) {
        if (compact) {
            if (i > 0) group.addView(tv("|", com.google.android.material.R.attr.textAppearanceLabelLarge,
                com.google.android.material.R.attr.colorOutline).apply { setPadding(0, optDp(10), 0, optDp(10)); tag = SEPARATOR })
            group.addView(tv(o.label, com.google.android.material.R.attr.textAppearanceLabelLarge,
                if (o.selected == true) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface).apply {
                if (o.selected == true) setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(optDp(10), optDp(10), optDp(10), optDp(10))
                // A pill-shaped ripple bounded by the word (a borderless one spills far around it).
                val pill = android.graphics.drawable.GradientDrawable().apply { cornerRadius = optDp(12).toFloat(); setColor(0xFFFFFFFF.toInt()) }
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(
                    MaterialColors.getColor(this, androidx.appcompat.R.attr.colorControlHighlight, 0x1F000000)), null, pill)
                isClickable = true; setOnClickListener { o.onClick() }
            })
            if (o.onClose != null) group.addView(tv("×", com.google.android.material.R.attr.textAppearanceLabelLarge,
                com.google.android.material.R.attr.colorOnSurfaceVariant).apply {
                setPadding(optDp(2), optDp(10), optDp(10), optDp(10)); isClickable = true
                setOnClickListener { o.onClose?.invoke() }
            })
        } else group.addView(Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
            text = o.label
            o.icon?.let { setChipIconResource(it); isChipIconVisible = true
                chipIconTint = android.content.res.ColorStateList.valueOf(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)) }
            if (o.selected != null) { isCheckable = true; isCheckedIconVisible = false; isChecked = o.selected }
            o.onClose?.let { close -> setCloseIconResource(R.drawable.ic_close); isCloseIconVisible = true; setOnCloseIconClickListener { close() } }
            setEnsureMinTouchTargetSize(false)
            setOnClickListener { if (o.selected != null) isChecked = o.selected; o.onClick() }
        })
    }
    quietAdds = false
    if (compact && group.getTag(R.id.separators) == null) {
        // A separator that wrapped to the start of a line, or ends one, separates nothing: hide it.
        group.setTag(R.id.separators, true)
        group.addOnLayoutChangeListener { g, _, _, _, _, _, _, _, _ ->
            g as ViewGroup
            for (i in 0 until g.childCount) {
                val v = g.getChildAt(i).takeIf { it.tag == SEPARATOR } ?: continue
                val lone = i == 0 || i == g.childCount - 1 || g.getChildAt(i - 1).top != v.top || g.getChildAt(i + 1).top != v.top
                v.visibility = if (lone) View.INVISIBLE else View.VISIBLE
            }
        }
    }
}


private fun android.content.Context.optDp(v: Int) = (v * resources.displayMetrics.density).toInt()
