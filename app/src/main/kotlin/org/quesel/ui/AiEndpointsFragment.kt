package org.quesel.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.quesel.AiEndpoint
import org.quesel.AiEndpoints
import org.quesel.App
import org.quesel.R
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

    private fun edit(endpoint: AiEndpoint?) {
        val ctx = requireContext()
        val box = LayoutInflater.from(ctx).inflate(R.layout.dialog_ai_endpoint, null)
        val nameLayout = box.findViewById<TextInputLayout>(R.id.name_layout)
        val urlLayout = box.findViewById<TextInputLayout>(R.id.url_layout)
        val modelLayout = box.findViewById<TextInputLayout>(R.id.model_layout)
        val keyLayout = box.findViewById<TextInputLayout>(R.id.key_layout)
        val name = box.findViewById<TextInputEditText>(R.id.name)
        val url = box.findViewById<TextInputEditText>(R.id.url)
        val model = box.findViewById<TextInputEditText>(R.id.model)
        val key = box.findViewById<TextInputEditText>(R.id.key)
        val remove = box.findViewById<CheckBox>(R.id.remove_key)
        val hasKey = endpoint != null && Vault.has(ctx, AiEndpoints.keyName(endpoint.id))
        name.setText(endpoint?.name.orEmpty())
        url.setText(endpoint?.url.orEmpty())
        model.setText(endpoint?.model.orEmpty())
        keyLayout.hint = if (hasKey) "New API key (empty keeps the stored one for this server)" else "API key (optional)"
        remove.isChecked = false
        remove.visibility = if (hasKey) View.VISIBLE else View.GONE

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(if (endpoint == null) "New endpoint" else "Edit endpoint")
            .setView(box)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .apply { if (endpoint != null) setNeutralButton("Delete", null) }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val address = url.text?.toString()?.trim().orEmpty()
                if (!Net.isAllowedUrl(address)) {
                    urlLayout.error = "Use an HTTPS address; plain HTTP only on your local network"
                    return@setOnClickListener
                }
                val typedKey = !key.text.isNullOrBlank()
                val keepsKey = hasKey && !remove.isChecked && endpoint != null && AiEndpoints.sameServer(endpoint.url, address)
                if (!address.startsWith("https://", ignoreCase = true) && (typedKey || keepsKey)) {
                    urlLayout.error = "Plain HTTP would send the API key unencrypted: use HTTPS, or remove the key"
                    return@setOnClickListener
                }
                val dropsKey = hasKey && !typedKey && !remove.isChecked && !keepsKey
                val modelName = model.text?.toString()?.trim().orEmpty()
                if (modelName.isEmpty()) {
                    modelLayout.error = "Add the model name"
                    return@setOnClickListener
                }
                val values = Triple(name.text?.toString().orEmpty(), address, modelName)
                val secret = key.text?.toString()
                val removing = remove.isChecked
                dialog.dismiss()
                save(endpoint, values, secret, removing, dropsKey)
            }
            if (endpoint != null) dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dialog.dismiss()
                confirmDelete(endpoint)
            }
        }
        dialog.show()
    }

    /** Keystore encryption and the preference write are disk work: keep them on the settings Vault queue. */
    private fun save(endpoint: AiEndpoint?, values: Triple<String, String, String>, key: String?, remove: Boolean, dropsKey: Boolean) {
        SettingsVault.submit {
            val r = runCatching { AiEndpoints.save(endpoint?.id, values.first, values.second, values.third, key, remove) }
            App.ui {
                if (!isAdded) return@ui
                r.onSuccess {
                    render()
                    if (dropsKey) snack("The stored key was removed: the address points at another server")
                }.onFailure { snack("Could not save the endpoint: ${it.message}") }
            }
        }
    }

    private fun confirmDelete(endpoint: AiEndpoint) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Delete ${endpoint.name}?")
            .setMessage("Its stored API key is deleted too.")
            .setPositiveButton("Delete") { _, _ ->
                SettingsVault.submit {
                    val r = runCatching { AiEndpoints.delete(endpoint.id) }
                    App.ui {
                        if (!isAdded) return@ui
                        r.onSuccess { render() }.onFailure { snack("Could not delete the endpoint: ${it.message}") }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
