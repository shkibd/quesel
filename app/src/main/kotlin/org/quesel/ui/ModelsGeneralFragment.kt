package org.quesel.ui

import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import org.quesel.App
import org.quesel.R
import org.quesel.core.ml.PackKind
import org.quesel.ml.Bench
import org.quesel.ml.Models
import org.quesel.ml.Runtime

class ModelsGeneralFragment : ModelPackFragment() {
    override val pageTitle get() = getString(R.string.set_general)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })
        screen.addPreference(ListPreference(ctx).apply {
            key = "threads"; title = getString(R.string.set_threads); isIconSpaceReserved = false; setDefaultValue("0")
            entries = arrayOf(ctx.getString(R.string.set_automatic), ctx.getString(R.string.set_threads_1), "2", "4")
            entryValues = arrayOf("0", "1", "2", "4")
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            setOnPreferenceChangeListener { _, _ -> Runtime.unloadAsync(); App.main.post { onModelChanged() }; true }
        })
        screen.addPreference(SliderPreference(ctx, 5, 600, 5, ctx.getString(R.string.set_unit_seconds)).apply {
            key = "idle_unload"; title = getString(R.string.set_idle_unload); isIconSpaceReserved = false; setDefaultValue(60)
        })
        // Test builds only: a release build has no Benchmark preference and Bench refuses to run.
        if (org.quesel.BuildConfig.TEST_HOOKS) screen.addPreference(Preference(ctx).apply {
            title = getString(R.string.set_benchmark); summary = getString(R.string.set_benchmark_summary); isIconSpaceReserved = false
            setOnPreferenceClickListener { p -> p.summary = getString(R.string.set_running); App.bg.execute { val r = Bench.run(); App.ui { if (isAdded) p.summary = r } }; true }
        })
        val vision = Models.packs.filter { it.kindType == PackKind.VISION && (it.downloadable || Models.installed(it.id)) }
        if (vision.isNotEmpty()) category(screen, getString(R.string.set_object_selection)) {
            vision.forEach { addPreference(item(it.id, it.title, getString(R.string.set_object_summary))) }
        }
    }

    override fun onModelChanged() {
        val c = requireContext().applicationContext
        App.io.execute {
            val text = generalSummary(c, Models.snapshotBlocking())
            App.ui { if (isAdded) findPreference<Preference>("header")?.summary = text }
        }
    }
}
