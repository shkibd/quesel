package org.quesel.ui

import android.os.Bundle
import android.text.format.Formatter
import androidx.preference.ListPreference
import androidx.preference.Preference
import org.quesel.core.ml.PackKind
import org.quesel.App
import org.quesel.core.settings.Accel
import org.quesel.ml.Models
import org.quesel.ml.Runtime

class ModelsEngineFragment : ModelPackFragment() {
    override val pageTitle get() = "Any language → English (Opus-MT)"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })
        screen.addPreference(item(Models.RUNTIME, "ONNX Runtime ${Models.runtimeVersion} (${Models.abi ?: "unsupported CPU"})",
            "Engine for the model below only (Firefox Translations and text recognition have their own, built in). Fetched from Maven Central and verified by SHA-256."))
        screen.addPreference(ListPreference(ctx).apply {
            key = "accel"; title = "Translation acceleration"; isIconSpaceReserved = false; setDefaultValue(Accel.CPU.wire)
            entries = arrayOf("CPU (default)", "XNNPACK (experimental)", "NNAPI (experimental)")
            entryValues = Accel.entries.map { it.wire }.toTypedArray()
            summaryProvider = Preference.SummaryProvider<ListPreference> {
                when (Accel.of(it.value)) {
                    Accel.XNNPACK -> "XNNPACK; falls back to CPU when it cannot be added on this phone."
                    Accel.NNAPI -> "NNAPI; falls back to CPU when it cannot be added on this phone."
                    else -> "CPU (default)."
                }
            }
            setOnPreferenceChangeListener { _, _ -> Runtime.unloadAsync(); true }
        })
        Models.packs.filter { it.kindType == PackKind.MT && !it.bergamot }.forEach {
            screen.addPreference(item(it.id, it.title, "Slower and larger; for languages without a Firefox Translations model"))
        }
    }

    override fun onModelChanged() {
        val c = requireContext().applicationContext
        App.io.execute {
            val s = Models.snapshotBlocking()
            val any = Models.pack("mt-mul-en")
            val text = "ONNX Runtime: ${if (Models.RUNTIME in s.installed) "installed" else "not installed"} · " +
                "the multilingual model: ${if (any != null && any.id in s.installed) "installed (${Formatter.formatShortFileSize(c, any.size)})" else "not installed"}. " +
                "Needed only for languages without a Firefox Translations model."
            App.ui { if (isAdded) findPreference<Preference>("header")?.summary = text }
        }
    }
}

