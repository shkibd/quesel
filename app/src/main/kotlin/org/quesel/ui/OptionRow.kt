package org.quesel.ui

import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import org.quesel.Prefs
import org.quesel.R

/** Marks the "|" separators of the compact text rows. */
private val SEPARATOR = Any()

/**
 * Fills [group] with options, either as Material chips or, with the compact style setting,
 * as a single line of text options separated by "|" (the selected one in the accent colour).
 * The same items coming again (a selection update) update the existing views in place:
 * constructing Material chips is the expensive part, not changing their text.
 */
internal fun LensActivity.options(group: ViewGroup, items: List<Opt>) {
    val compact = Prefs.compactOptions
    // Only the labels decide the row's shape; selection, icons and handlers are updated in place.
    val sig = (if (compact) "t" else "c") + items.joinToString("\u0000") { it.label }
    val same = group.getTag(R.id.actions) == sig && group.childCount > 0
    quietAdds = same
    group.setTag(R.id.actions, sig)
    if (same && reuse(group, items, compact)) { quietAdds = false; return }
    group.removeAllViews()
    (group as? ChipGroup)?.chipSpacingHorizontal = if (compact) 0 else optDp(8)
    for ((i, o) in items.withIndex()) {
        if (compact) {
            if (i > 0) group.addView(tv("|", com.google.android.material.R.attr.textAppearanceLabelLarge,
                com.google.android.material.R.attr.colorOutline).apply { setPadding(0, optDp(10), 0, optDp(10)); tag = SEPARATOR })
            group.addView(compactLabel(o))
            if (o.onClose != null) group.addView(compactClose(o))
        } else group.addView(chipFor(o))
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
                v.visibility = if (lone) android.view.View.INVISIBLE else android.view.View.VISIBLE
            }
        }
    }
}

/** Updates an existing row of the same shape; false when the views do not fit the items. */
private fun LensActivity.reuse(group: ViewGroup, items: List<Opt>, compact: Boolean): Boolean {
    if (compact) {
        var c = 0
        for ((i, o) in items.withIndex()) {
            if (i > 0) {
                val s = group.getChildAt(c++) as? TextView ?: return false
                if (s.tag !== SEPARATOR) return false
            }
            val v = group.getChildAt(c++) as? TextView ?: return false
            if (v.tag === SEPARATOR) return false
            v.text = o.label
            v.setTextColor(MaterialColors.getColor(v, if (o.selected == true) androidx.appcompat.R.attr.colorPrimary
                else com.google.android.material.R.attr.colorOnSurface))
            v.setTypeface(v.typeface, if (o.selected == true) Typeface.BOLD else Typeface.NORMAL)
            v.setOnClickListener { o.onClick() }
            if (o.onClose != null) {
                val x = group.getChildAt(c++) as? TextView ?: return false
                if (x.text != "×") return false
                x.setOnClickListener { o.onClose?.invoke() }
            }
        }
        return c == group.childCount
    }
    if (group.childCount != items.size) return false
    for ((i, o) in items.withIndex()) {
        val chip = group.getChildAt(i) as? Chip ?: return false
        if (chip.text?.toString() != o.label) return false
        if (o.icon != null) {
            if (chip.tag != o.icon) { chip.setChipIconResource(o.icon); chip.tag = o.icon }
            chip.isChipIconVisible = true
            chip.chipIconTint = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(chip, androidx.appcompat.R.attr.colorPrimary))
        } else chip.isChipIconVisible = false
        if (o.selected != null) { chip.isCheckable = true; chip.isCheckedIconVisible = false; chip.isChecked = o.selected }
        else { chip.isCheckable = false; chip.isChecked = false }
        if (o.onClose != null) {
            chip.setCloseIconResource(R.drawable.ic_close); chip.isCloseIconVisible = true
            chip.setOnCloseIconClickListener { o.onClose?.invoke() }
        } else chip.isCloseIconVisible = false
        chip.setEnsureMinTouchTargetSize(false)
        chip.setOnClickListener { if (o.selected != null) chip.isChecked = o.selected; o.onClick() }
    }
    return true
}

private fun LensActivity.compactLabel(o: Opt) = tv(o.label, com.google.android.material.R.attr.textAppearanceLabelLarge,
    if (o.selected == true) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface).apply {
    if (o.selected == true) setTypeface(typeface, Typeface.BOLD)
    setPadding(optDp(10), optDp(10), optDp(10), optDp(10))
    // A pill-shaped ripple bounded by the word (a borderless one spills far around it).
    background = pillRipple(12)
    isClickable = true; setOnClickListener { o.onClick() }
}

private fun LensActivity.compactClose(o: Opt) = tv("×", com.google.android.material.R.attr.textAppearanceLabelLarge,
    com.google.android.material.R.attr.colorOnSurfaceVariant).apply {
    setPadding(optDp(2), optDp(10), optDp(10), optDp(10)); isClickable = true
    setOnClickListener { o.onClose?.invoke() }
}

private fun LensActivity.chipFor(o: Opt) = Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
    text = o.label
    o.icon?.let { setChipIconResource(it); isChipIconVisible = true
        chipIconTint = android.content.res.ColorStateList.valueOf(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)) }
    if (o.selected != null) { isCheckable = true; isCheckedIconVisible = false; isChecked = o.selected }
    o.onClose?.let { close -> setCloseIconResource(R.drawable.ic_close); isCloseIconVisible = true; setOnCloseIconClickListener { close() } }
    setEnsureMinTouchTargetSize(false)
    setOnClickListener { if (o.selected != null) isChecked = o.selected; o.onClick() }
}

private fun android.content.Context.optDp(v: Int) = (v * resources.displayMetrics.density).toInt()
