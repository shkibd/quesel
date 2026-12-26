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
import org.quesel.core.settings.CleanupSteps
import org.quesel.core.settings.ImportPreview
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
                // Summarize on the I/O pool: imported values can be large and untrusted, and
                // only bounded, single-line summaries may reach the dialog.
                val listed = parsed.changes.entries.joinToString("\n") { (key, value) ->
                    ImportPreview.cap("• ${ImportPreview.sanitize(key)}: ${importSummary(ImportPreview.describe(key, value))}")
                }
                val invalid = parsed.skipped.joinToString("\n") { ImportPreview.cap("• ${ImportPreview.sanitize(it)}") }
                Triple(parsed, listed, invalid)
            }
            App.ui { if (f.isUiLive) read.fold({ (parsed, listed, invalid) -> confirmImport(parsed, listed, invalid) }, { f.snack(f.getString(R.string.set_import_failed, it.message)) }) }
        }
    }

    private fun confirmImport(parsed: SettingsFile.Parsed, listed: String, invalid: String) {
        // Settings that decide where data is sent are applied only after the user has seen them:
        // a shared file could otherwise send selections, or the stored API keys, to its author.
        // Values the file cannot supply are listed apart from the changes the user decides on, and
        // before anything is applied, so a bad or partial export is seen as such.
        if (parsed.changes.isEmpty()) {
            if (parsed.skipped.isEmpty()) { apply(parsed, false); return }
            MaterialAlertDialogBuilder(f.requireContext())
                .setTitle(R.string.set_invalid_in_file)
                .setMessage(f.getString(R.string.set_invalid_values_message, invalid))
                .setPositiveButton(R.string.set_import) { _, _ -> apply(parsed, false) }
                .setNegativeButton(R.string.set_cancel, null)
                .show()
            return
        }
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
            // Preferences first; if that fails nothing changed, so it is a real failure. Once they
            // are cleared a cleanup failure is partial and the effective settings still refresh.
            val cleared = runSafely { Prefs.sp.edit().clear().apply(); Prefs.migrate(fresh = true) }
            if (cleared.isFailure) {
                App.ui { if (f.isUiLive) f.snack(f.getString(R.string.set_reset_failed, cleared.exceptionOrNull()?.message)) }
                return@submit
            }
            // The reset empties the AI endpoint list: their keys would be left with no endpoint.
            // The translation providers' keys stay, as the dialog says.
            val failed = resetCleanup()
            // Not preferences: compiled blocklists and answers cached under the old configuration.
            Blocklist.drop()
            Net.clearCache()
            CloudOcr.clearCache()
            LocalMt.clearCache()
            LangId.clearCache()
            App.ui {
                if (!f.isUiLive) return@ui
                pendingReset = if (failed.isEmpty()) null else failed
                AppCompatDelegate.setDefaultNightMode(Theming.nightMode())
                if (failed.isEmpty()) { relaunch(); return@ui }
                // Refresh the screen first, then offer the retry of only the cleanup that failed.
                if (!relaunch()) { pendingReset = null; showPartialReset(failed) }
            }
        }
    }

    /** Runs the idempotent cleanup steps (or only [names] on retry); returns the names still failing. */
    private fun resetCleanup(names: List<String> = emptyList()): List<String> {
        val steps = CleanupSteps(listOf(
            App.instance.getString(R.string.set_reset_cleanup_keys) to { AiEndpoints.forgetAllKeys() },
            App.instance.getString(R.string.set_reset_cleanup_blocklists) to { deleteDownloadedBlocklists() },
            App.instance.getString(R.string.set_reset_cleanup_icons) to { ProviderIcons.forgetPictures() },
        ))
        return if (names.isEmpty()) steps.run() else steps.retry(names)
    }

    private fun deleteDownloadedBlocklists() {
        val dir = java.io.File(App.instance.filesDir, "blocklists")
        val files = dir.listFiles()?.filter { it.isFile && (it.name.endsWith(".txt") || it.name == "hosts.bin") } ?: return
        var leftover = false
        for (file in files) if (!file.delete() && file.exists()) leftover = true
        if (leftover) throw java.io.IOException(App.instance.getString(R.string.set_reset_cleanup_blocklists))
    }

    /** Shows a partial reset on the refreshed screen, with a retry of only the failed cleanup. */
    fun showPendingReset() {
        val failed = pendingReset ?: return
        if (!f.isUiLive) return
        pendingReset = null
        showPartialReset(failed)
    }

    private fun showPartialReset(failed: List<String>) {
        f.snack(f.getString(R.string.set_reset_partly, failed.joinToString(", ")), f.getString(R.string.set_retry)) {
            SettingsVault.submit {
                val left = resetCleanup(failed)
                App.ui {
                    if (!f.isUiLive) return@ui
                    if (left.isEmpty()) f.snack(f.getString(R.string.set_reset_cleanup_done))
                    else showPartialReset(left)
                }
            }
        }
    }

    private fun relaunch(): Boolean {
        val a = f.activity ?: return false
        if (a.isFinishing) return false
        if (!a.isChangingConfigurations) a.recreate()
        return true
    }

    private companion object {
        /** Failed cleanup steps of a partial reset, shown for retry after the screen recreates. */
        private var pendingReset: List<String>? = null
    }
}

private fun importSummary(s: ImportPreview.Summary): String {
    val text = when (s.kind) {
        ImportPreview.Kind.ENDPOINTS -> App.instance.resources.getQuantityString(
            R.plurals.set_import_endpoints_summary, s.count, s.count, s.detail.ifEmpty { App.instance.getString(R.string.set_none) })
        ImportPreview.Kind.URLS -> App.instance.resources.getQuantityString(
            R.plurals.set_import_urls_summary, s.count, s.count, s.detail.ifEmpty { App.instance.getString(R.string.set_none) })
        ImportPreview.Kind.HOSTS -> App.instance.resources.getQuantityString(
            R.plurals.set_import_hosts_summary, s.count, s.count)
        ImportPreview.Kind.TEXT -> s.detail.ifEmpty { App.instance.getString(R.string.set_empty) }
    }
    return ImportPreview.cap(text)
}
