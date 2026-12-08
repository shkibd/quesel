package org.quesel.ui

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.quesel.Prefs
import org.quesel.core.mt.MtLanguages
import org.quesel.ml.Models
import java.util.Locale

/**
 * The overlay's translation language picker: From / To, a search field and one single-choice
 * list, in a bottom sheet. The local engine offers the languages of the Firefox Translations
 * packs; cloud translators publish no list to the app, so they get the platform's languages and
 * report an unsupported pair themselves.
 */
object LanguagePicker {
    /**
     * [done] gets (source, null) for a new source (null: detect) or (null, target) for a new target.
     * [overlay]: [c] is the accessibility service (live translation), so the sheet is shown as an
     * accessibility overlay window over the running app; [dismissed] runs however it closes.
     */
    fun show(
        c: Context, engine: String?, source: String?, overlay: Boolean = false, dismissed: (() -> Unit)? = null,
        done: (String?, String?) -> Unit,
    ): android.app.Dialog {
        val dialog = BottomSheetDialog(c)
        if (overlay) dialog.window?.setType(android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        if (dismissed != null) dialog.setOnDismissListener { dismissed() }
        val ctx = dialog.context
        val display = Locale.getDefault()
        fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
        fun name(code: String) = Locale.forLanguageTag(code).getDisplayName(display).ifBlank { code }
        fun style(attr: Int) = TypedValue().also { ctx.theme.resolveAttribute(attr, it, true) }.resourceId

        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        root.addView(TextView(ctx).apply {
            text = "Translation language"
            setTextAppearance(style(com.google.android.material.R.attr.textAppearanceTitleLarge))
        })
        root.addView(TextView(ctx).apply {
            text = "The target is remembered; the source applies to this overlay."
            setTextAppearance(style(com.google.android.material.R.attr.textAppearanceBodySmall))
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(0, dp(2), 0, dp(10))
        })
        val fromId = View.generateViewId(); val toId = View.generateViewId()
        val toggle = MaterialButtonToggleGroup(ctx).apply {
            isSingleSelection = true; isSelectionRequired = true
            for ((id, label) in listOf(fromId to "From", toId to "To"))
                addView(MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply { this.id = id; text = label })
            check(fromId)
        }
        root.addView(toggle)
        val searchLayout = TextInputLayout(ctx).apply { hint = "Search languages"; setPadding(0, dp(10), 0, dp(4)) }
        val field = TextInputEditText(searchLayout.context).apply { isSingleLine = true }
        searchLayout.addView(field); root.addView(searchLayout)
        val list = ListView(ctx).apply {
            choiceMode = ListView.CHOICE_MODE_SINGLE; divider = null
            layoutParams = LinearLayout.LayoutParams(-1, minOf(dp(420), resources.displayMetrics.heightPixels / 2))
        }
        val adapter = ArrayAdapter<String>(ctx, android.R.layout.simple_list_item_single_choice, ArrayList())
        list.adapter = adapter; root.addView(list)

        var target = false
        var shown = listOf<Pair<String?, String>>()
        fun fill(query: String) {
            val all = codes(target, engine).map { it to name(it) }.sortedBy { it.second.lowercase(display) }
            val choices = if (target) all else listOf(null to "Detect language (Auto)") + all
            val current = if (target) Prefs.targetLang else source
            shown = choices.filter { (code, n) -> query.isBlank() || n.contains(query, true) || code?.contains(query, true) == true }
            adapter.clear(); adapter.addAll(shown.map { it.second })
            list.clearChoices()
            val idx = shown.indexOfFirst { it.first == current }
            if (idx >= 0) list.post { list.setItemChecked(idx, true); list.setSelection(maxOf(0, idx - 3)) }
        }
        fill("")
        toggle.addOnButtonCheckedListener { _, id, checked ->
            if (checked) { target = id == toId; fill(field.text?.toString().orEmpty()) }
        }
        field.doAfterTextChanged { fill(it?.toString().orEmpty()) }
        list.setOnItemClickListener { _, _, position, _ ->
            val code = shown.getOrNull(position)?.first
            dialog.dismiss()
            if (target) { if (code != null) done(null, code) } else done(code, null)
        }
        dialog.setContentView(root)
        dialog.show()
        return dialog
    }

    /** Language codes the translator [engine] offers as a source or as a [target]. */
    private fun codes(target: Boolean, engine: String?): List<String> {
        if (engine == null || engine == "local") {
            val packs = Models.packs.filter { it.kind == "mt" && it.id.startsWith("bt-") }.map { MtLanguages.Pack(it.src, it.tgt) }
            return if (target) MtLanguages.targets(packs) else MtLanguages.sources(packs)
        }
        return (Locale.getAvailableLocales().map { it.language } + "en")
            .map { if (it == "iw") "he" else if (it == "in") "id" else it }
            .filter { it.length in 2..3 && it.all { c -> c in 'a'..'z' } && it !in setOf("und", "zxx", "mis", "mul") }
            .distinct()
    }
}
