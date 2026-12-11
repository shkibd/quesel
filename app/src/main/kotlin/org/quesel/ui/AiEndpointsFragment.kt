package org.quesel.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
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
import org.quesel.runSafely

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
            summary = endpoint.model.ifBlank { getString(R.string.set_no_model) } + " · " + endpoint.url
            setOnPreferenceClickListener { edit(endpoint); true }
        })
        screen.addPreference(Preference(ctx).apply {
            isIconSpaceReserved = false
            title = getString(R.string.set_add_endpoint)
            summary = getString(R.string.set_add_endpoint_summary)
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
        // The key field is always a secret: no keyboard learning for it.
        key.imeOptions = key.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val remove = box.findViewById<CheckBox>(R.id.remove_key)
        val hasKey = endpoint != null && Vault.has(ctx, AiEndpoints.keyName(endpoint.id))
        name.setText(endpoint?.name.orEmpty())
        url.setText(endpoint?.url.orEmpty())
        model.setText(endpoint?.model.orEmpty())
        keyLayout.hint = if (hasKey) getString(R.string.set_new_key_hint) else getString(R.string.set_api_key_optional)
        remove.isChecked = false
        remove.visibility = if (hasKey) View.VISIBLE else View.GONE

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(if (endpoint == null) R.string.set_new_endpoint else R.string.set_edit_endpoint)
            .setView(box)
            .setPositiveButton(R.string.set_save, null)
            .setNegativeButton(R.string.set_cancel, null)
            .apply { if (endpoint != null) setNeutralButton(R.string.set_delete, null) }
            .create()
        // The dialog shows the API key field: keep it out of screenshots and the recents snapshot.
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val address = url.text?.toString()?.trim().orEmpty()
                if (!Net.isAllowedUrl(address)) {
                    urlLayout.error = getString(R.string.set_https_error)
                    return@setOnClickListener
                }
                val typedKey = !key.text.isNullOrBlank()
                val keepsKey = hasKey && !remove.isChecked && endpoint != null && AiEndpoints.sameServer(endpoint.url, address)
                if (!address.startsWith("https://", ignoreCase = true) && (typedKey || keepsKey)) {
                    urlLayout.error = getString(R.string.set_http_key_error)
                    return@setOnClickListener
                }
                val dropsKey = hasKey && !typedKey && !remove.isChecked && !keepsKey
                val modelName = model.text?.toString()?.trim().orEmpty()
                if (modelName.isEmpty()) {
                    modelLayout.error = getString(R.string.set_model_name_error)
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
            val r = runSafely { AiEndpoints.save(endpoint?.id, values.first, values.second, values.third, key, remove) }
            App.ui {
                if (!isAdded) return@ui
                r.onSuccess {
                    render()
                    if (dropsKey) snack(getString(R.string.set_stored_key_removed))
                }.onFailure { snack(getString(R.string.set_endpoint_save_failed, it.message)) }
            }
        }
    }

    private fun confirmDelete(endpoint: AiEndpoint) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.set_delete_endpoint, endpoint.name))
            .setMessage(R.string.set_delete_endpoint_message)
            .setPositiveButton(R.string.set_delete) { _, _ ->
                SettingsVault.submit {
                    val r = runSafely { AiEndpoints.delete(endpoint.id) }
                    App.ui {
                        if (!isAdded) return@ui
                        r.onSuccess { render() }.onFailure { snack(getString(R.string.set_endpoint_delete_failed, it.message)) }
                    }
                }
            }
            .setNegativeButton(R.string.set_cancel, null)
            .show()
    }
}
