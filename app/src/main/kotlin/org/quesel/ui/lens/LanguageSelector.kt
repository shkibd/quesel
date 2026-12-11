package org.quesel.ui.lens

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.quesel.R
import java.util.Locale

/**
 * The panel's source and target language selectors, side by side with an arrow between. Each
 * side names itself to accessibility and opens its own picker; [TAG] marks the selector so the
 * top-right language chip can step aside while the panel shows it.
 */
internal class LanguageSelector private constructor(private val root: View) {
    private val from = root.findViewById<TextView>(R.id.lang_from)
    private val to = root.findViewById<TextView>(R.id.lang_to)

    /** Paints the labels and wires each side to its picker. */
    fun bind(source: String?, target: String, onSource: () -> Unit, onTarget: () -> Unit) {
        val display = Locale.getDefault()
        val sourceLabel = if (source == null) root.context.getString(R.string.ov_auto) else label(source, display)
        val targetLabel = label(target, display)
        from.text = sourceLabel
        to.text = targetLabel
        from.contentDescription = root.context.getString(R.string.ov_translation_source_desc, sourceLabel)
        to.contentDescription = root.context.getString(R.string.ov_translation_target_desc, targetLabel)
        from.setOnClickListener { onSource() }
        to.setOnClickListener { onTarget() }
    }

    private fun label(code: String, display: Locale): String =
        Locale.forLanguageTag(code).getDisplayName(display).ifBlank { code }

    companion object {
        /** Identifies the panel's selector in the results column. */
        val TAG = Any()

        /** The panel's horizontal control, added to [parent] and tagged for [TAG]. */
        fun horizontal(parent: ViewGroup): LanguageSelector {
            val root = LayoutInflater.from(parent.context).inflate(R.layout.item_language_selector_row, parent, false)
            root.tag = TAG
            parent.addView(root)
            return LanguageSelector(root)
        }
    }
}
