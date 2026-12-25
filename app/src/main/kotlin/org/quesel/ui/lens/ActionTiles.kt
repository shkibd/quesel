package org.quesel.ui.lens

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.button.MaterialButton
import org.quesel.Prefs
import org.quesel.R
import org.quesel.ui.LensActivity
import org.quesel.ui.Opt
import org.quesel.ui.options

/**
 * Fills this row with the panel's actions: a large icon each with its name below, side by side
 * over the whole width. With the compact option style they are words, like all other options.
 * The same actions coming again (a selection update) only change the tiles that are there.
 */
internal fun ViewGroup.actionTiles(ctx: Context, items: List<Opt>) {
    if (Prefs.compactOptions) { options(ctx, items); return }
    val labels = items.map { it.label }
    if (getTag(R.id.actions) != labels || childCount != items.size) {
        setTag(R.id.actions, labels)
        removeAllViews()
        for (o in items) addView(LayoutInflater.from(ctx).inflate(R.layout.item_action_tile, this, false).also { it.show(o) })
    } else items.forEachIndexed { i, o -> getChildAt(i).show(o) }
}

private fun View.show(o: Opt) {
    val toggle = o as? Opt.Toggle
    findViewById<MaterialButton>(R.id.tile_icon).run {
        o.icon?.let(::setIconResource)
        isCheckable = toggle != null
        isChecked = toggle?.selected == true
    }
    findViewById<TextView>(R.id.tile_label).text = o.label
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

/** Save and share stand beside the search field while something is selected; for the whole screen they are in the More menu. */
internal fun LensActivity.syncImageActions() {
    findViewById<View>(R.id.image_actions).isVisible = selRect != null
}

internal fun LensActivity.bindImageActions() {
    // With large text the field makes room for a floating label; it has none.
    queryField.updatePadding(top = 0, bottom = 0)
    fun bind(id: Int, run: () -> Unit) = findViewById<View>(id).run { tooltipText = contentDescription; setOnClickListener { run() } }
    bind(R.id.selection_save) { saveImage(selRect) }
    bind(R.id.selection_share) { shareImage(selRect) }
}
