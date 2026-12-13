package org.quesel.ui

import android.net.Uri
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.AiEndpoints
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.SettingsFile
import org.quesel.ml.LangId
import org.quesel.ml.LocalMt
import org.quesel.net.CloudOcr
import org.quesel.net.Net
import org.quesel.runSafely

/** Settings exports are a few kilobytes: anything this large is not one. */
private const val MAX_IMPORT = 1 shl 20

/**
 * Import, export and reset. The file read, the JSON parse and the apply run on [App.io]; only the
 * document picker, the confirmation dialog and the result message touch the UI thread.
 */
internal class SettingsBackup(private val f: SectionFragment) {
    private val exporter = f.registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"), ::exportTo)
    private val importer = f.registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument(), ::importFrom)

    fun setup() {
        f.findPreference<Preference>("export")?.setOnPreferenceClickListener { exporter.launch("quesel-settings.json"); true }
        f.findPreference<Preference>("import")?.setOnPreferenceClickListener { importer.launch(arrayOf("application/json", "text/*")); true }
        f.findPreference<Preference>("reset")?.setOnPreferenceClickListener { confirmReset(); true }
    }

    private fun exportTo(uri: Uri?) {
        uri ?: return
        // Take the resolver while the fragment is attached; the result never calls requireContext().
        val resolver = f.activity?.contentResolver ?: return
        App.io.execute {
            val r = runSafely {
                val json = SettingsFile.exportJson()
                val out = resolver.openOutputStream(uri) ?: error(App.instance.getString(R.string.set_file_cannot_open))
                out.use { it.write(json.toByteArray()) }
            }
            App.ui { if (f.isUiLive) f.snack(r.fold({ f.getString(R.string.set_settings_exported) }, { f.getString(R.string.set_export_failed, it.message) })) }
        }
    }

    private fun importFrom(uri: Uri?) {
        uri ?: return
        val resolver = f.activity?.contentResolver ?: return
        App.io.execute {
            val read = runSafely {
                val raw = resolver.openInputStream(uri)?.use { s ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var n: Int
                    while (s.read(buf).also { n = it } >= 0) {
                        out.write(buf, 0, n)
                        require(out.size() <= MAX_IMPORT) { App.instance.getString(R.string.set_file_too_large) }
                    }
                    out.toString(Charsets.UTF_8.name())
                } ?: error(App.instance.getString(R.string.set_file_cannot_open))
                // Parse and check once here; the dialog and the apply reuse this model.
                val parsed = SettingsFile.parse(raw)
                parsed to parsed.changes
            }
            App.ui { if (f.isUiLive) read.fold({ (parsed, changes) -> confirmImport(parsed, changes) }, { f.snack(f.getString(R.string.set_import_failed, it.message)) }) }
        }
    }

    private fun confirmImport(parsed: SettingsFile.Parsed, changes: Map<String, String>) {
        // Settings that decide where data is sent are applied only after the user has seen them:
        // a shared file could otherwise send selections, or the stored API keys, to its author.
        // Values the file cannot supply are listed apart from the changes the user decides on, and
        // before anything is applied, so a bad or partial export is seen as such.
        val invalid = parsed.skipped.joinToString("\n") { "• $it" }
        if (changes.isEmpty()) {
            if (parsed.skipped.isEmpty()) { apply(parsed, false); return }
            MaterialAlertDialogBuilder(f.requireContext())
                .setTitle(R.string.set_invalid_in_file)
                .setMessage(f.getString(R.string.set_invalid_values_message, invalid))
                .setPositiveButton(R.string.set_import) { _, _ -> apply(parsed, false) }
                .setNegativeButton(R.string.set_cancel, null)
                .show()
            return
        }
        val listed = changes.entries.joinToString("\n") { "• ${it.key}: ${it.value.ifEmpty { f.getString(R.string.set_empty) }}" }
        MaterialAlertDialogBuilder(f.requireContext())
            .setTitle(R.string.set_network_settings_in_file)
            .setMessage(if (parsed.skipped.isEmpty()) f.getString(R.string.set_network_settings_message, listed)
                else f.getString(R.string.set_network_settings_and_invalid_message, listed, invalid))
            .setPositiveButton(R.string.set_apply_all) { _, _ -> apply(parsed, true) }
            .setNegativeButton(R.string.set_skip_these) { _, _ -> apply(parsed, false) }
            .setNeutralButton(R.string.set_cancel, null)
            .show()
    }

    private fun apply(parsed: SettingsFile.Parsed, withSensitive: Boolean) {
        // The import can write the Vault: keep it on the same ordered queue as the key dialogs.
        SettingsVault.submit {
            val r = runSafely { SettingsFile.importJson(parsed, withSensitive) }
            // A file can replace the blocklist sources, provider addresses and the endpoint list:
            // the compiled lists and cached answers are stale even when no screen is left to report to.
            r.onSuccess {
                Blocklist.drop()
                Net.clearCache()
            }
            App.ui {
                if (!f.isUiLive) return@ui
                r.onSuccess { result ->
                    // The invalid values were listed before the import; the result only counts.
                    f.snack(if (result.partial) f.getString(R.string.set_imported_settings_partly, result.applied)
                        else f.getString(R.string.set_imported_settings, result.applied))
                    relaunch()
                }
                    .onFailure { f.snack(f.getString(R.string.set_import_failed, it.message)) }
            }
        }
    }

    private fun confirmReset() {
        MaterialAlertDialogBuilder(f.requireContext()).setTitle(R.string.set_reset_question)
            .setMessage(R.string.set_reset_message)
            .setPositiveButton(R.string.set_reset) { _, _ -> reset() }
            .setNegativeButton(R.string.set_cancel, null).show()
    }

    /**
     * The reset runs in the same ordered queue as endpoint saves, deletes and imports, so a save
     * submitted before it cannot run after it or write a key after [AiEndpoints.forgetAllKeys]
     * listed the names. The screen is refreshed only after that ordered work finished.
     */
    private fun reset() {
        SettingsVault.submit {
            val r = runSafely {
                Prefs.sp.edit().clear().apply()
                // The reset empties the AI endpoint list: their keys would be left with no endpoint.
                // The translation providers' keys stay, as the dialog says.
                AiEndpoints.forgetAllKeys()
            }
            // Not preferences: compiled blocklists and answers cached under the old configuration.
            Blocklist.drop()
            Net.clearCache()
            CloudOcr.clearCache()
            LocalMt.clearCache()
            LangId.clearCache()
            App.ui {
                if (!f.isUiLive) return@ui
                if (r.isFailure) {
                    f.snack(f.getString(R.string.set_reset_failed, r.exceptionOrNull()?.message))
                    return@ui
                }
                AppCompatDelegate.setDefaultNightMode(Theming.nightMode())
                relaunch()
            }
        }
    }

    private fun relaunch() {
        val a = f.activity ?: return
        if (a.isFinishing || a.isChangingConfigurations) return
        a.recreate()
    }
}
