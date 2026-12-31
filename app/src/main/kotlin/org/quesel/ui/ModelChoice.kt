package org.quesel.ui

import android.content.Context
import android.text.format.Formatter
import android.view.View
import android.widget.RadioGroup
import com.google.android.material.radiobutton.MaterialRadioButton
import org.quesel.R
import org.quesel.ml.NeedsModelException
import java.util.Locale

/** Two ways to get a [language] translated: its [own] model, or the one for [many] languages. */
internal class ModelChoice(val language: String, val own: List<String>, val many: List<String>) {
    /** Fills the inflated `view_model_choice` [root] with the own model picked; [picked] gets the models of the other tap. */
    fun bind(root: View, picked: (List<String>) -> Unit) {
        val c = root.context
        root.findViewById<MaterialRadioButton>(R.id.choice_own).text = c.getString(R.string.ov_model_own, name(language), size(c, own))
        root.findViewById<MaterialRadioButton>(R.id.choice_many).text = c.getString(R.string.ov_model_many, size(c, many))
        root.findViewById<RadioGroup>(R.id.choice_group).setOnCheckedChangeListener { _, id -> picked(if (id == R.id.choice_many) many else own) }
        root.visibility = View.VISIBLE
    }

    companion object {
        /** The choice [e] leaves, or null when there is only one way. */
        fun of(e: NeedsModelException?): ModelChoice? {
            val language = e?.language ?: return null
            return if (e.packIds.isEmpty() || e.manyLanguages.isEmpty()) null else ModelChoice(language, e.packIds, e.manyLanguages)
        }

        fun name(language: String): String = Locale.forLanguageTag(language).displayLanguage

        /** Never broken between the number and its unit. */
        private fun size(c: Context, ids: List<String>) = Formatter.formatShortFileSize(c, downloadSize(ids)).replace(' ', '\u00a0')
    }
}
