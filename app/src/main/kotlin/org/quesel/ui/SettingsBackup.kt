package org.quesel.ui

import android.net.Uri
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.App
import org.quesel.Prefs
import org.quesel.SettingsFile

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
            val r = runCatching {
                val json = SettingsFile.exportJson()
                val out = resolver.openOutputStream(uri) ?: error("the file could not be opened")
                out.use { it.write(json.toByteArray()) }
            }
            App.ui { if (f.isAdded) f.snack(r.fold({ "Settings exported" }, { "Export failed: ${it.message}" })) }
        }
    }

    private fun importFrom(uri: Uri?) {
        uri ?: return
        val resolver = f.activity?.contentResolver ?: return
        App.io.execute {
            val read = runCatching {
                val raw = resolver.openInputStream(uri)?.use { s ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var n: Int
                    while (s.read(buf).also { n = it } >= 0) {
                        out.write(buf, 0, n)
                        require(out.size() <= MAX_IMPORT) { "the file is too large" }
                    }
                    out.toString(Charsets.UTF_8.name())
                } ?: error("the file could not be opened")
                raw to SettingsFile.importChanges(raw)
            }
            App.ui { if (f.isAdded) read.fold({ (raw, changes) -> confirmImport(raw, changes) }, { f.snack("Import failed: ${it.message}") }) }
        }
    }

    private fun confirmImport(raw: String, changes: Map<String, String>) {
        // Settings that decide where data is sent are applied only after the user has seen them:
        // a shared file could otherwise send selections, or the stored API keys, to its author.
        if (changes.isEmpty()) { apply(raw, false); return }
        MaterialAlertDialogBuilder(f.requireContext())
            .setTitle("Network settings in this file")
            .setMessage("These settings decide where your selections, text and API keys are sent. Apply them only if " +
                "you made this file yourself:\n\n" + changes.entries.joinToString("\n") { "• ${it.key}: ${it.value.ifEmpty { "(empty)" }}" })
            .setPositiveButton("Apply all") { _, _ -> apply(raw, true) }
            .setNegativeButton("Skip these") { _, _ -> apply(raw, false) }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun apply(raw: String, withSensitive: Boolean) {
        // The import can write the Vault: keep it on the same ordered queue as the key dialogs.
        SettingsVault.submit {
            val r = runCatching { SettingsFile.importJson(raw, withSensitive) }
            App.ui {
                if (!f.isAdded) return@ui
                r.onSuccess { n -> f.snack("Imported $n settings"); relaunch() }
                    .onFailure { f.snack("Import failed: ${it.message}") }
                if (r.isSuccess) Blocklist.drop()
            }
        }
    }

    private fun confirmReset() {
        MaterialAlertDialogBuilder(f.requireContext()).setTitle("Reset all settings?")
            .setMessage("API keys and downloaded models are kept.")
            .setPositiveButton("Reset") { _, _ ->
                Prefs.sp.edit().clear().apply()
                Blocklist.drop()
                AppCompatDelegate.setDefaultNightMode(Theming.nightMode())
                relaunch()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun relaunch() {
        val a = f.activity ?: return
        if (a.isFinishing || a.isChangingConfigurations) return
        a.recreate()
    }
}
