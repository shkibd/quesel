package org.quesel.ui

import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.quesel.AiEndpoint
import org.quesel.AiEndpoints
import org.quesel.Vault
import org.quesel.net.Net

/**
 * Settings → AI assistant → Endpoints: the custom OpenAI-compatible services, each with a name,
 * a base URL, a model and an optional key. New endpoints are added here and deleted here; their
 * keys never leave the [Vault] and are deleted with them.
 */
class AiEndpointsFragment : M3PreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        render()
    }

    private fun render() {
        val screen = preferenceScreen ?: return
        val ctx = requireContext()
        screen.removeAll()
        for (endpoint in AiEndpoints.all) screen.addPreference(Preference(ctx).apply {
            isIconSpaceReserved = false
            title = endpoint.name
            summary = endpoint.model.ifBlank { "No model" } + " · " + endpoint.url
            setOnPreferenceClickListener { edit(endpoint); true }
        })
        screen.addPreference(Preference(ctx).apply {
            isIconSpaceReserved = false
            title = "Add endpoint"
            summary = "A base URL ending in /v1, a model and an optional API key"
            setOnPreferenceClickListener { edit(null); true }
        })
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun edit(endpoint: AiEndpoint?) {
        val ctx = requireContext()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        fun field(label: String, value: String, secret: Boolean = false): Pair<TextInputLayout, TextInputEditText> {
            val layout = TextInputLayout(ctx).apply {
                hint = label
                if (secret) endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            }
            val input = TextInputEditText(layout.context).apply {
                setText(value)
                isSingleLine = true
                inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            layout.addView(input)
            box.addView(layout, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return layout to input
        }
        val name = field("Name", endpoint?.name.orEmpty())
        val url = field("Base URL", endpoint?.url.orEmpty())
        val model = field("Model", endpoint?.model.orEmpty())
        val hasKey = endpoint != null && Vault.has(ctx, AiEndpoints.keyName(endpoint.id))
        val key = field(if (hasKey) "New API key (leave empty to keep the stored one)" else "API key (optional)", "", secret = true)
        val remove = CheckBox(ctx).apply {
            text = "Remove the stored key"
            isChecked = false
            visibility = if (hasKey) CheckBox.VISIBLE else CheckBox.GONE
        }
        box.addView(remove)

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(if (endpoint == null) "New endpoint" else "Edit endpoint")
            .setView(box)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .apply { if (endpoint != null) setNeutralButton("Delete", null) }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val address = url.second.text?.toString()?.trim().orEmpty()
                if (!Net.isAllowedUrl(address)) {
                    url.first.error = "Use an HTTPS address; plain HTTP only on your local network"
                    return@setOnClickListener
                }
                val modelName = model.second.text?.toString()?.trim().orEmpty()
                if (modelName.isEmpty()) {
                    model.first.error = "Add the model name"
                    return@setOnClickListener
                }
                AiEndpoints.save(endpoint?.id, name.second.text?.toString().orEmpty(), address, modelName,
                    key.second.text?.toString(), remove.isChecked)
                dialog.dismiss()
                render()
            }
            if (endpoint != null) dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dialog.dismiss()
                confirmDelete(endpoint)
            }
        }
        dialog.show()
    }

    private fun confirmDelete(endpoint: AiEndpoint) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Delete ${endpoint.name}?")
            .setMessage("Its stored API key is deleted too.")
            .setPositiveButton("Delete") { _, _ -> AiEndpoints.delete(endpoint.id); render() }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
