package org.quesel.ui

import android.content.Context
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import org.quesel.AiEndpoints
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.SerialQueue
import org.quesel.Vault
import org.quesel.core.net.BoundKey
import org.quesel.runSafely

/**
 * One ordered queue for every Vault read/write the settings screens do. A key store and a key
 * removal must not overtake each other, and a URL-change check must read the Vault after a key
 * that was just typed has been written. [org.quesel.App.io] is a cached pool, so the order comes
 * from this queue, not from the pool.
 */
internal object SettingsVault {
    private val queue = SerialQueue()

    fun submit(task: () -> Unit) = queue.submit(task)

    fun put(ctx: Context, name: String, secret: String?, done: (Throwable?) -> Unit = {}) {
        val app = ctx.applicationContext
        queue.submit {
            val error = runSafely { Vault.put(app, name, secret) }.exceptionOrNull()
            App.ui { done(error) }
        }
    }
}

/** Translation page: target language, API keys and the server URLs they belong to. */
internal fun SectionFragment.setupSecrets() {
    findPreference<ListPreference>("target_lang")?.let { p ->
        // A base version persisted the device language even when the list did not offer it.
        val offered = p.entryValues.map { it.toString() }
        if (p.value !in offered) p.value = Prefs.targetLang
    }
    for (k in listOf("secret_deepl_key", "secret_libre_key", "secret_google_key", "secret_ms_key")) findPreference<EditTextPreference>(k)?.apply {
        val name = k.removePrefix("secret_")
        summaryProvider = Preference.SummaryProvider<EditTextPreference> {
            if (Vault.has(requireContext(), name)) getString(R.string.set_key_stored) else getString(R.string.set_not_set)
        }
        setOnPreferenceChangeListener { p, v ->
            // Keystore cipher and file write: on the ordered queue, and a failure is reported.
            // The LibreTranslate key is stored bound to its server, so a later address change
            // cannot send it elsewhere even before the queued removal below has run.
            val secret = (v as String).let { if (name == "libre_key" && it.isNotBlank()) BoundKey.bind(Prefs.libreUrl, it) else it }
            SettingsVault.put(requireContext(), name, secret) { error ->
                if (!isAdded) return@put
                // force summary refresh; the plaintext is never written to preferences
                p.summaryProvider = p.summaryProvider
                if (error != null) snack(getString(R.string.set_key_store_failed, error.message))
            }
            false
        }
    }
    // The stored key is for the server it was entered for: a different server needs it again.
    // The check runs inside the queue so it sees a key that was just typed, and the removal
    // cannot be overtaken by a later key write.
    findPreference<EditTextPreference>("libre_url")?.setOnPreferenceChangeListener { _, v ->
        val newUrl = (v as String).trimEnd('/')
        val oldUrl = Prefs.libreUrl
        val app = requireContext().applicationContext
        SettingsVault.submit {
            val stored = runSafely { Vault.get(app, "libre_key") }.getOrNull() ?: return@submit
            when (BoundKey.read(stored, newUrl)) {
                is BoundKey.Read.Match -> return@submit
                // Typed before any address: it belongs to the first one set. Keys are never bound
                // on read, so until this runs the key is not sent anywhere.
                is BoundKey.Read.Unbound -> {
                    if (oldUrl.isBlank() && newUrl.isNotBlank()) runSafely { Vault.put(app, "libre_key", BoundKey.bind(newUrl, stored)) }
                        .onFailure { if (org.quesel.BuildConfig.DEBUG) android.util.Log.w("Quesel", "libre key not bound: ${it.javaClass.simpleName}") }
                    if (oldUrl.isBlank()) return@submit
                }
                BoundKey.Read.Elsewhere -> Unit
            }
            val error = runSafely { Vault.put(app, "libre_key", null) }.exceptionOrNull()
            App.ui {
                if (!isAdded) return@ui
                findPreference<EditTextPreference>("secret_libre_key")?.let { it.summaryProvider = it.summaryProvider }
                snack(if (error != null) getString(R.string.set_key_remove_failed, error.message)
                    else getString(R.string.set_key_removed))
            }
        }
        true
    }
    listOf("text_custom_url", "searx_url", "image_custom_url", "libre_url").forEach { k ->
        findPreference<EditTextPreference>(k)?.let { p ->
            val base = p.summary
            p.summaryProvider = Preference.SummaryProvider<EditTextPreference> { it.text?.takeIf { t -> t.isNotBlank() } ?: base }
        }
    }
}
