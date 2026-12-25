package org.quesel.ui

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.textview.MaterialTextView
import org.quesel.Prefs
import org.quesel.R

/** Marks the "|" separators of the compact text rows. */
private val SEPARATOR = Any()

/** The labels decide the row's shape; selection, icons and handlers are updated in place. */
private data class RowKey(val compact: Boolean, val labels: List<String>)

/**
 * Fills [group] with options, either as Material chips or, with the compact style setting,
 * as a single line of text options separated by "|" (the selected one in the accent colour and
 * the emphasized type style). The same items coming again (a selection update) update the
 * existing views in place: constructing Material chips is the expensive part.
 */
internal fun ViewGroup.options(ctx: Context, items: List<Opt>) {
    val group = this
    val compact = Prefs.compactOptions
    val key = RowKey(compact, items.map { it.label })
    val same = group.getTag(R.id.actions) == key && group.childCount > 0
    group.setTag(R.id.actions, key)
    if (same && reuse(group, items, compact)) return
    group.removeAllViews()
    (group as? ChipGroup)?.chipSpacingHorizontal = if (compact) 0 else ctx.dp(8)
    for ((i, o) in items.withIndex()) {
        if (compact) {
            if (i > 0) group.addView(ctx.textView("|", com.google.android.material.R.attr.textAppearanceLabelLarge,
                com.google.android.material.R.attr.colorOutline).apply {
                setPadding(0, ctx.dp(10), 0, ctx.dp(10)); tag = SEPARATOR
            })
            group.addView(ctx.compactLabel(o))
            if (o is Opt.Toggle && o.onClose != null) group.addView(ctx.compactClose(o.onClose))
        } else group.addView(ctx.chipFor(o))
    }
    if (compact && group.getTag(R.id.separators) == null) {
        // A separator that wrapped to the start of a line, or ends one, separates nothing: hide it.
        group.setTag(R.id.separators, true)
        group.addOnLayoutChangeListener { g, _, _, _, _, _, _, _, _ ->
            g as ViewGroup
            for (i in 0 until g.childCount) {
                val v = g.getChildAt(i).takeIf { it.tag == SEPARATOR } ?: continue
                val lone = i == 0 || i == g.childCount - 1 || !g.getChildAt(i - 1).beside(v) || !g.getChildAt(i + 1).beside(v)
                v.visibility = if (lone) android.view.View.INVISIBLE else android.view.View.VISIBLE
            }
        }
    }
}

/** On the same line: a separator can be lower or higher than the words beside it. */
private fun android.view.View.beside(other: android.view.View) = top < other.bottom && bottom > other.top

/** Updates an existing row of the same shape; false when the views do not fit the items. */
private fun reuse(group: ViewGroup, items: List<Opt>, compact: Boolean): Boolean {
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
            v.applyCompact(o)
            v.setOnClickListener { o.onClick() }
            if (o is Opt.Toggle && o.onClose != null) {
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
        o.icon?.let { icon ->
            if (chip.tag != icon) { chip.setChipIconResource(icon); chip.tag = icon }
            chip.isChipIconVisible = true
            chip.chipIconTint = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(chip, androidx.appcompat.R.attr.colorPrimary))
        } ?: run { chip.isChipIconVisible = false }
        if (o is Opt.Toggle) { chip.isCheckable = true; chip.isCheckedIconVisible = false; chip.isChecked = o.selected }
        else { chip.isCheckable = false; chip.isChecked = false }
        if (o.onClose != null) {
            chip.setCloseIconResource(R.drawable.ic_close); chip.isCloseIconVisible = true
            chip.setOnCloseIconClickListener { o.onClose?.invoke() }
        } else chip.isCloseIconVisible = false
        chip.setOnClickListener { if (o is Opt.Toggle) chip.isChecked = o.selected; o.onClick() }
    }
    return true
}

private fun Context.compactLabel(o: Opt): TextView {
    return textView(o.label, com.google.android.material.R.attr.textAppearanceLabelLarge,
        com.google.android.material.R.attr.colorOnSurface).apply {
        applyCompact(o)
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        setPadding(dp(10), 0, dp(10), 0)
        // A pill-shaped ripple bounded by the word (a borderless one spills far around it).
        background = pillRipple(12)
        isClickable = true; setOnClickListener { o.onClick() }
    }
}

/** Selected compact options use the emphasized type style, not colour alone. */
private fun TextView.applyCompact(o: Opt) {
    val selected = o is Opt.Toggle && o.selected
    // The appearance brings a colour of its own, so it goes first.
    setTextAppearance(if (selected) R.style.TextAppearance_Quesel_CompactOption_Selected
        else R.style.TextAppearance_Quesel_CompactOption)
    setTextColor(themeColor(if (selected) androidx.appcompat.R.attr.colorPrimary
        else com.google.android.material.R.attr.colorOnSurface))
}

private fun Context.compactClose(onClose: () -> Unit): TextView {
    return textView("×", com.google.android.material.R.attr.textAppearanceLabelLarge,
        com.google.android.material.R.attr.colorOnSurfaceVariant).apply {
        contentDescription = getString(R.string.set_remove)
        gravity = Gravity.CENTER
        minWidth = dp(48); minHeight = dp(48)
        isClickable = true; setOnClickListener { onClose() }
    }
}

private fun Context.chipFor(o: Opt) = Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
    text = o.label
    o.icon?.let { setChipIconResource(it); isChipIconVisible = true
        chipIconTint = android.content.res.ColorStateList.valueOf(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)) }
    if (o is Opt.Toggle) { isCheckable = true; isCheckedIconVisible = false; isChecked = o.selected }
    o.onClose?.let { close -> setCloseIconResource(R.drawable.ic_close); isCloseIconVisible = true; setOnCloseIconClickListener { close() } }
    setOnClickListener { if (o is Opt.Toggle) isChecked = o.selected; o.onClick() }
}

/** A text option with a theme type appearance and role colour; a Material view, not a raw TextView. */
private fun Context.textView(text: CharSequence, styleAttr: Int, colorAttr: Int): TextView {
    val tv = MaterialTextView(this, null, 0)
    val value = TypedValue(); theme.resolveAttribute(styleAttr, value, true)
    tv.setTextAppearance(value.resourceId)
    tv.setTextColor(themeColor(colorAttr))
    tv.text = text
    return tv
}
