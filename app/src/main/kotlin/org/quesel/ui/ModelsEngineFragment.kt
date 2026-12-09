package org.quesel.ui

import android.os.Bundle
import android.text.format.Formatter
import androidx.preference.ListPreference
import androidx.preference.Preference
import org.quesel.App
import org.quesel.R
import org.quesel.core.ml.PackKind
import org.quesel.core.settings.Accel
import org.quesel.ml.Models
import org.quesel.ml.Runtime

class ModelsEngineFragment : ModelPackFragment() {
    override val pageTitle get() = getString(R.string.set_opus)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })
        screen.addPreference(item(Models.RUNTIME, getString(R.string.set_runtime_title, Models.runtimeVersion, Models.abi ?: getString(R.string.set_unsupported_cpu)),
            getString(R.string.set_runtime_summary)))
        screen.addPreference(ListPreference(ctx).apply {
            key = "accel"; title = getString(R.string.set_acceleration); isIconSpaceReserved = false; setDefaultValue(Accel.CPU.wire)
            entries = arrayOf(ctx.getString(R.string.set_cpu_default), ctx.getString(R.string.set_xnnpack_experimental), ctx.getString(R.string.set_nnapi_experimental))
            entryValues = Accel.entries.map { it.wire }.toTypedArray()
            summaryProvider = Preference.SummaryProvider<ListPreference> {
                when (Accel.of(it.value)) {
                    Accel.XNNPACK -> getString(R.string.set_accel_xnnpack_summary)
                    Accel.NNAPI -> getString(R.string.set_accel_nnapi_summary)
                    else -> getString(R.string.set_accel_cpu_summary)
                }
            }
            setOnPreferenceChangeListener { _, _ -> Runtime.unloadAsync(); true }
        })
        Models.packs.filter { it.kindType == PackKind.MT && !it.bergamot }.forEach {
            screen.addPreference(item(it.id, it.title, getString(R.string.set_opus_summary)))
        }
    }

    override fun onModelChanged() {
        val c = requireContext().applicationContext
        App.io.execute {
            val s = Models.snapshotBlocking()
            val any = Models.pack("mt-mul-en")
            val text = c.getString(R.string.set_engine_header,
                c.getString(if (Models.RUNTIME in s.installed) R.string.set_installed_state else R.string.set_not_installed_state),
                if (any != null && any.id in s.installed) c.getString(R.string.set_installed_with_size, Formatter.formatShortFileSize(c, any.size))
                else c.getString(R.string.set_not_installed_state))
            App.ui { if (isAdded) findPreference<Preference>("header")?.summary = text }
        }
    }
}

