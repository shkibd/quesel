package org.quesel.ui

import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.quesel.R
import org.quesel.Vault
import org.quesel.core.settings.SettingsImport
import org.quesel.core.settings.SettingsSchema
import org.quesel.net.Net

/**
 * Preference screens with Material 3 dialogs: the androidx.preference dialogs are AppCompat
 * ones, so list, multi-choice and text settings are shown with MaterialAlertDialogBuilder here.
 */
abstract class M3PreferenceFragment : PreferenceFragmentCompat() {
    companion object {
        val COLOR_KEYS = setOf("theme_custom", "theme_bg_custom", "capture_c1", "capture_c2", "capture_c3") +
            Theming.FILTER_COLORS.values.map { it.first }
        /** Edited in a multi-line dialog: one URL or one host per line. */
        val MULTILINE_KEYS = setOf("web_block_urls", "web_block_extra")
        /** Free-text settings that must be a loadable address under the same rules as the network code. */
        private val URL_KEYS = setOf("text_custom_url", "searx_url", "image_custom_url", "libre_url")
    }

    open val pageTitle: String? get() = arguments?.getString("title")

    /**
     * The fragment can still show a dialog or resolve a string: attached, with its view created.
     * A callback that arrives after the page was left (or across a rotation) must check this.
     */
    internal val isUiLive: Boolean get() = isAdded && view != null

    /** True while a colour dialog is up: its preference writes stay quiet until it is accepted. */
    internal var colorDialogOpen = false

    /** A colour was accepted; the page decides what has to be redrawn for it. */
    open fun onColorAccepted(p: Preference) = Unit

    override fun onResume() {
        super.onResume()
        activity?.title = pageTitle ?: getString(R.string.app_name)
    }

    /** Feedback inside the settings screen; Toasts are for windows without an activity. */
    internal fun snack(text: CharSequence) {
        if (!isAdded) return
        val a = activity ?: return
        if (a.isFinishing || a.isDestroyed) return // back was pressed: no snack on a closing screen
        val root = view ?: return
        Snackbar.make(root, text, Snackbar.LENGTH_SHORT).show()
    }

    /** Feedback with a Snackbar action: a retry after a partial reset or a failed site-data clear. */
    internal fun snack(text: CharSequence, action: CharSequence, onAction: () -> Unit) {
        if (!isAdded) return
        val a = activity ?: return
        if (a.isFinishing || a.isDestroyed) return
        val root = view ?: return
        Snackbar.make(root, text, Snackbar.LENGTH_LONG).setAction(action) { onAction() }.show()
    }

    /** A value a setting accepts, or the error to show on its field. */
    private fun inputError(key: String, value: String): String? {
        // The field name goes into a multipart header: quotes, spaces or line breaks are not allowed.
        if (key == "image_custom_field") return if (SettingsSchema.isSafeFormField(value)) null
            else getString(R.string.set_custom_image_field_error)
        if (key !in URL_KEYS || value.isBlank()) return null
        // A search template holds the query as %s; the address around it is what gets loaded.
        if (key == "text_custom_url" && !SettingsImport.isCustomSearchTemplate(value)) {
            return getString(R.string.set_custom_url_template_error)
        }
        val address = if (key == "text_custom_url") value.replace("%s", "q") else value
        return if (Net.isAllowedUrl(address)) null
        else getString(R.string.set_https_error)
    }

    override fun onDisplayPreferenceDialog(p: Preference) {
        val ctx = requireContext()
        when (p) {
            is ListPreference -> MaterialAlertDialogBuilder(ctx).setTitle(p.title)
                .setSingleChoiceItems(p.entries, p.findIndexOfValue(p.value)) { d, w ->
                    val v = p.entryValues[w].toString()
                    if (p.callChangeListener(v)) p.value = v
                    d.dismiss()
                }.setNegativeButton(android.R.string.cancel, null).show()
            is MultiSelectListPreference -> {
                val values = p.entryValues.map { it.toString() }
                val checked = BooleanArray(values.size) { values[it] in p.values }
                MaterialAlertDialogBuilder(ctx).setTitle(p.title)
                    .setMultiChoiceItems(p.entries, checked) { _, w, c -> checked[w] = c }
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val set = values.filterIndexed { i, _ -> checked[i] }.toSet()
                        if (p.callChangeListener(set)) p.values = set
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
            is EditTextPreference if p.key in COLOR_KEYS -> {
                colorDialogOpen = true
                ColorPicker.show(ctx, p.title, p.text,
                    onCancel = { colorDialogOpen = false },
                    onPick = { hex ->
                        if (p.callChangeListener(hex)) {
                            p.text = hex // the page's listener runs now but must not recreate under the dialog
                            colorDialogOpen = false
                            onColorAccepted(p)
                        } else colorDialogOpen = false
                    })
            }
            is EditTextPreference -> {
                val secret = p.key.startsWith("secret_")
                val stored = secret && Vault.has(ctx, p.key.removePrefix("secret_"))
                val multiline = p.key in MULTILINE_KEYS
                val box = LayoutInflater.from(ctx).inflate(R.layout.dialog_preference_edit, null)
                val layout = box.findViewById<TextInputLayout>(R.id.field_layout)
                val field = box.findViewById<TextInputEditText>(R.id.field)
                layout.endIconMode = if (secret) TextInputLayout.END_ICON_PASSWORD_TOGGLE
                    else TextInputLayout.END_ICON_CLEAR_TEXT
                field.setText(if (secret) "" else p.text)
                field.inputType = when {
                    secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_URI
                    else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                }
                field.isSingleLine = !multiline
                if (multiline) { field.minLines = 6; field.gravity = android.view.Gravity.TOP or android.view.Gravity.START }
                if (secret) {
                    // A key must not be offered to autofill or kept by a keyboard's personalized learning.
                    field.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                    field.imeOptions = field.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    field.hint = if (stored) getString(R.string.set_keep_stored_key_hint) else getString(R.string.set_paste_key_hint)
                }
                val dialog = MaterialAlertDialogBuilder(ctx).setTitle(p.title).setMessage(p.dialogMessage).setView(box)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .apply { if (stored) setNeutralButton(R.string.set_remove_key, null) }
                    .create()
                // The window shows a key: keep it out of screenshots and the recents snapshot.
                if (secret) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                dialog.setOnShowListener {
                    dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val v = field.text.toString().trim()
                        val error = inputError(p.key, v)
                        if (error != null) { layout.error = error; return@setOnClickListener }
                        if (secret && v.isEmpty() && stored) { // OK on an empty secret keeps the stored key
                            dialog.dismiss(); return@setOnClickListener
                        }
                        if (p.callChangeListener(v)) p.text = v
                        dialog.dismiss()
                    }
                    if (stored) dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        if (p.callChangeListener("")) p.text = ""
                        dialog.dismiss()
                    }
                }
                dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
                dialog.show(); field.requestFocus(); field.setSelection(field.text?.length ?: 0)
            }
            else -> super.onDisplayPreferenceDialog(p)
        }
    }
}
