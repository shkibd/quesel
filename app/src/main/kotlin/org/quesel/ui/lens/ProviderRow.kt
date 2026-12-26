package org.quesel.ui.lens

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import androidx.core.content.ContextCompat
import androidx.core.view.children
import androidx.core.view.doOnPreDraw
import com.google.android.material.button.MaterialButton
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ui.ProviderLook
import org.quesel.ui.Opt
import org.quesel.ui.ProviderIcons
import org.quesel.ui.ProviderLooks
import org.quesel.ui.options

/** A provider of a row by its [id]; without one, [opt] is something else to do there and has its own icon. */
internal class Provider(val id: String?, val opt: Opt)

/**
 * Fills this row with the providers of [kind]: icon and name side by side, or what the user wants
 * to see of them ([ProviderLooks]), in a row that scrolls.
 * With the compact option style they are words, like all other options.
 */
internal fun ViewGroup.providerRow(kind: ResultKind, providers: List<Provider>) {
    if (Prefs.compactOptions) { options(context, providers.map { it.opt }); return }
    val keys = providers.map { "${kind.id}/${it.id ?: it.opt.label}/${ProviderLooks.of(kind, it.id)}" }
    val fresh = children.map { it.tag }.toList() != keys
    if (fresh) {
        removeAllViews()
        for (key in keys) addView(LayoutInflater.from(context).inflate(R.layout.item_provider, this, false).also { it.tag = key })
    }
    children.forEachIndexed { i, v -> (v as MaterialButton).show(kind, providers[i]) }
    val scroller = parent as? HorizontalScrollView ?: return
    // The picked one can be far down the row: it is brought into sight.
    doOnPreDraw {
        val picked = children.firstOrNull { (it as? MaterialButton)?.isChecked == true } ?: return@doOnPreDraw
        if (picked.left >= scroller.scrollX && picked.right <= scroller.scrollX + scroller.width) return@doOnPreDraw
        val to = picked.left - (scroller.width - picked.width) / 2
        if (fresh || !Prefs.animations) scroller.scrollTo(to, 0) else scroller.smoothScrollTo(to, 0)
    }
}

private fun MaterialButton.show(kind: ResultKind, provider: Provider) {
    val opt = provider.opt
    val look = ProviderLooks.of(kind, provider.id)
    text = if (look == ProviderLook.ICON) "" else opt.label
    // Without its name a provider still says what it is, to a long press too.
    contentDescription = opt.label.takeIf { look == ProviderLook.ICON }
    tooltipText = contentDescription
    if (look == ProviderLook.ICON) { iconPadding = 0; setPaddingRelative(paddingStart, paddingTop, paddingStart, paddingBottom) }
    val selected = (opt as? Opt.Toggle)?.selected
    isCheckable = selected != null
    isChecked = selected == true
    // A tap must not move the mark: the row is filled again once the other provider answers.
    setOnClickListener { isChecked = selected == true; opt.onClick() }
    if (look == ProviderLook.NAME) { icon = null; return }
    val tint = ContextCompat.getColorStateList(context, R.color.mode_fg)
    if (provider.id == null) { iconTint = tint; opt.icon?.let(::setIconResource); return }
    val key = tag
    ProviderIcons.show(context, kind, provider.id, opt.label) { drawable, picture ->
        if (tag == key) { iconTint = if (picture) null else tint; icon = drawable }
    }
}
