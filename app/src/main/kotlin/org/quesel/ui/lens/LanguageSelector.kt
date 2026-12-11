package org.quesel.ui.lens

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.quesel.R
import java.util.Locale

/**
 * The overlay's source-over-target language control: the bar's compact two-line form and the
 * panel's wider one side by side. Each side names itself to accessibility and opens its own
 * picker; [TAG] marks the panel copy so the top-right language chip can step aside.
 */
internal class LanguageSelector private constructor(private val root: View) {
    private val from = root.findViewById<TextView>(R.id.lang_from)
    private val to = root.findViewById<TextView>(R.id.lang_to)

    /** Paints the labels; [narrow] shortens them to their language codes on a compact bar. */
    fun bind(source: String?, target: String, narrow: Boolean, onSource: () -> Unit, onTarget: () -> Unit) {
        val display = Locale.getDefault()
        val sourceLabel = if (source == null) root.context.getString(R.string.ov_auto) else label(source, narrow, display)
        val targetLabel = label(target, narrow, display)
        from.text = sourceLabel
        to.text = targetLabel
        from.contentDescription = root.context.getString(R.string.ov_translation_source_desc, sourceLabel)
        to.contentDescription = root.context.getString(R.string.ov_translation_target_desc, targetLabel)
        from.setOnClickListener { onSource() }
        to.setOnClickListener { onTarget() }
    }

    private fun label(code: String, narrow: Boolean, display: Locale): String =
        if (narrow) code.substringBefore('-').uppercase(display)
        else Locale.forLanguageTag(code).getDisplayName(display).ifBlank { code }

    companion object {
        /** Identifies the panel's selector in the results column. */
        val TAG = Any()

        /** The floating bar's vertical control, from its inflated layout root. */
        fun vertical(root: View) = LanguageSelector(root)

        /** The panel's horizontal control, added to [parent] and tagged for [TAG]. */
        fun horizontal(parent: ViewGroup): LanguageSelector {
            val root = LayoutInflater.from(parent.context).inflate(R.layout.item_language_selector_row, parent, false)
            root.tag = TAG
            parent.addView(root)
            return LanguageSelector(root)
        }
    }
}
