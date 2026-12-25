package org.quesel.ui.lens

import android.content.Context
import android.graphics.Rect
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.google.android.material.button.MaterialButton
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ui.SteadyItems
import org.quesel.ui.LensActivity
import org.quesel.ui.Motion
import org.quesel.ui.Opt
import org.quesel.ui.options

/**
 * Fills this row with the panel's actions: a large icon each with its name below, side by side
 * over the whole width. With the compact option style they are words, like all other options.
 * An action that was there before keeps its tile, known by its icon, and slides to its new
 * place, unless it had to pass another one; the others fade out and in around it.
 */
internal fun ViewGroup.actionTiles(ctx: Context, items: List<Opt>) {
    if (Prefs.compactOptions) { options(ctx, items); return }
    val before = children.toList()
    if (before.map { it.tag } == items.map { it.icon }) { before.forEachIndexed { i, v -> v.show(items[i]) }; return }
    // Nobody sees a row in a closed panel change; the panel's opening is the animation then.
    val seen = Prefs.animations && isLaidOut && getGlobalVisibleRect(Rect())
    val from = if (seen) before.associateWith { it.middle() } else emptyMap()
    val scrolled = parent as? HorizontalScrollView
    val offset = scrolled?.scrollX ?: 0
    val steady = SteadyItems.of(before.map { it.tag }, items.map { it.icon })
    val gone = before.toMutableList()
    val tiles = items.map { o ->
        gone.firstOrNull { it.tag == o.icon && o.icon in steady }?.also(gone::remove)
            ?: LayoutInflater.from(ctx).inflate(R.layout.item_action_tile, this, false).also { it.tag = o.icon }
    }
    before.forEach { it.animate().cancel() }
    removeAllViews()
    tiles.forEachIndexed { i, v -> v.show(items[i]); addView(v) }
    scrolled?.scrollTo(0, 0)
    if (!seen) { tiles.forEach { it.rest() }; return }
    for (v in gone) leave(v, offset)
    doOnPreDraw { for (v in tiles) v.arrive(from[v]?.let { it - offset }) }
}

/** The tile's centre in the row, where it is drawn at this moment. */
private fun View.middle() = left + width / 2f + translationX

private fun View.rest() { alpha = 1f; scaleX = 1f; scaleY = 1f; translationX = 0f }

/** Slides from where its centre was, or grows in when it was not there. */
private fun View.arrive(from: Float?) {
    if (from != null) translationX = from - (left + width / 2f)
    else { alpha = 0f; scaleX = SMALL; scaleY = SMALL; translationX = 0f }
    // A new one waits a little: the others are moving out of its place.
    animate().alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).setStartDelay(if (from == null) Motion.short2(context).toLong() else 0)
        .setDuration(Motion.long2(context).toLong()).setInterpolator(Motion.emphasized(context)).start()
}

/**
 * This row, and what is below it in the panel, glides along when something above it comes or goes
 * (the hint of the search field, the areas) instead of jumping there.
 */
internal fun View.glide() = addOnLayoutChangeListener { v, _, top, _, _, _, oldTop, _, oldBottom ->
    if (top == oldTop || oldBottom == 0 || !Prefs.animations || !v.getGlobalVisibleRect(Rect())) return@addOnLayoutChangeListener
    val panel = v.parent as ViewGroup
    for (below in panel.children.drop(panel.indexOfChild(v))) {
        below.animate().cancel()
        below.translationY += oldTop - top
        below.animate().translationY(0f).setDuration(Motion.medium2(context).toLong()).setInterpolator(Motion.emphasized(context)).start()
    }
}

/** A tile that is no longer in the row: it is drawn over it until it has faded. */
private fun ViewGroup.leave(tile: View, scrolled: Int) {
    overlay.add(tile)
    tile.translationX -= scrolled
    tile.animate().alpha(0f).scaleX(SMALL).scaleY(SMALL).setStartDelay(0).setDuration(Motion.short4(context).toLong())
        .setInterpolator(Motion.standard(context)).withEndAction { overlay.remove(tile) }.start()
}

/** How small a tile is when it comes or goes. */
private const val SMALL = 0.7f

private fun View.show(o: Opt) {
    val toggle = o as? Opt.Toggle
    findViewById<MaterialButton>(R.id.tile_icon).run {
        o.icon?.let(::setIconResource)
        isCheckable = toggle != null
        isChecked = toggle?.selected == true
    }
    findViewById<TextView>(R.id.tile_label).run {
        // A text as high as the last one asks for no layout, and an old measurement of the row would be used again.
        if (text.toString() != o.label) { text = o.label; requestLayout() }
    }
    setOnClickListener { o.onClick() }
    // The whole tile is one control: the icon in it only draws.
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = Button::class.java.name
            info.isCheckable = toggle != null
            info.isChecked = toggle?.selected == true
        }
    }
}

/**
 * Save and share stand beside the search field while something is selected; for the whole screen
 * they are in the More menu. They unfold, so the field gives way to them smoothly.
 */
internal fun LensActivity.syncImageActions() {
    val icons = findViewById<View>(R.id.image_actions)
    val on = selRect != null
    if (icons.isSelected == on) return
    icons.isSelected = on // where it is heading, also while it still moves
    icons.animate().cancel()
    val folded = resources.getDimensionPixelSize(R.dimen.image_actions_folded)
    val end = if (on) resources.getDimensionPixelSize(R.dimen.image_actions_width) else folded
    fun width(w: Int) = icons.updateLayoutParams { width = w }
    if (!Prefs.animations || !queryField.getGlobalVisibleRect(Rect())) { width(end); icons.alpha = 1f; icons.isVisible = on; return }
    if (!icons.isVisible) { icons.alpha = 0f; width(folded); icons.isVisible = true }
    val start = icons.layoutParams.width
    icons.animate().alpha(if (on) 1f else 0f).setDuration(Motion.medium2(this).toLong()).setInterpolator(Motion.emphasized(this))
        .setUpdateListener { width((start + (end - start) * it.animatedFraction).toInt()) }
        .withEndAction { icons.isVisible = on }.start()
}

internal fun LensActivity.bindImageActions() {
    // With large text the field makes room for a floating label; it has none.
    queryField.updatePadding(top = 0, bottom = 0)
    (actionTiles.parent as View).glide()
    fun bind(id: Int, run: () -> Unit) = findViewById<View>(id).run { tooltipText = contentDescription; setOnClickListener { run() } }
    bind(R.id.selection_save) { saveImage(selRect) }
    bind(R.id.selection_share) { shareImage(selRect) }
}
