package org.quesel.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textfield.TextInputEditText
import java.util.Locale
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ml.PackKind
import org.quesel.core.mt.MtLanguages
import org.quesel.core.net.Translator
import org.quesel.ml.Models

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
        initialTarget: Boolean = false, done: (String?, String?) -> Unit,
    ): android.app.Dialog {
        val dialog = BottomSheetDialog(c)
        if (overlay) dialog.window?.setType(android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        if (dismissed != null) dialog.setOnDismissListener { dismissed() }
        val ctx = dialog.context
        val display = Locale.getDefault()
        fun name(code: String) = Locale.forLanguageTag(code).getDisplayName(display).ifBlank { code }

        // The bottom sheet wraps this view and sets its layout parameters, so a plain host only
        // supplies them for the inflation; the sheet container remains the real parent.
        val root = LayoutInflater.from(ctx).inflate(R.layout.sheet_language_picker, android.widget.FrameLayout(ctx), false)
        val toggle = root.findViewById<MaterialButtonToggleGroup>(R.id.picker_toggle)
        val field = root.findViewById<TextInputEditText>(R.id.picker_field)
        val list = root.findViewById<ListView>(R.id.picker_list)
        val listHeight = minOf(ctx.dp(420), ctx.resources.displayMetrics.heightPixels / 2)
        list.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight)
        val adapter = ArrayAdapter<String>(ctx, R.layout.item_language, R.id.language_name, ArrayList())
        list.adapter = adapter

        var target = initialTarget
        toggle.check(if (target) R.id.picker_to else R.id.picker_from)
        var shown = listOf<Pair<String?, String>>()
        fun fill(query: String) {
            val all = codes(target, engine).map { it to name(it) }.sortedBy { it.second.lowercase(display) }
            val choices = if (target) all else listOf(null to ctx.getString(R.string.set_detect_language)) + all
            val current = if (target) Prefs.targetLang else source
            shown = choices.filter { (code, n) -> query.isBlank() || n.contains(query, true) || code?.contains(query, true) == true }
            adapter.clear(); adapter.addAll(shown.map { it.second })
            list.clearChoices()
            val idx = shown.indexOfFirst { it.first == current }
            if (idx >= 0) list.post { list.setItemChecked(idx, true); list.setSelection(maxOf(0, idx - 3)) }
        }
        fill("")
        toggle.addOnButtonCheckedListener { _, id, checked ->
            if (checked) { target = id == R.id.picker_to; fill(field.text?.toString().orEmpty()) }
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
        if (engine == null || Translator.of(engine) == Translator.LOCAL) {
            val packs = Models.packs.filter { it.kindType == PackKind.MT && it.id.startsWith("bt-") }.map { MtLanguages.Pack(it.src, it.tgt) }
            return if (target) MtLanguages.targets(packs) else MtLanguages.sources(packs)
        }
        return (Locale.getAvailableLocales().map { it.language } + "en")
            .map { if (it == "iw") "he" else if (it == "in") "id" else it }
            .filter { it.length in 2..3 && it.all { c -> c in 'a'..'z' } && it !in setOf("und", "zxx", "mis", "mul") }
            .distinct()
    }
}
