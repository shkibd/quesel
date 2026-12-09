package org.quesel.ui

import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import org.quesel.core.ml.PackKind
import org.quesel.App
import org.quesel.ml.Bench
import org.quesel.ml.Models
import org.quesel.ml.Runtime

class ModelsGeneralFragment : ModelPackFragment() {
    override val pageTitle get() = "General"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })
        screen.addPreference(ListPreference(ctx).apply {
            key = "threads"; title = "Threads"; isIconSpaceReserved = false; setDefaultValue("0")
            entries = arrayOf("Automatic", "1 (lowest power)", "2", "4"); entryValues = arrayOf("0", "1", "2", "4")
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            setOnPreferenceChangeListener { _, _ -> Runtime.unloadAsync(); App.main.post { onModelChanged() }; true }
        })
        screen.addPreference(SliderPreference(ctx, 5, 600, 5, "s").apply {
            key = "idle_unload"; title = "Free model memory after idle"; isIconSpaceReserved = false; setDefaultValue(60)
        })
        // Test builds only: a release build has no Benchmark preference and Bench refuses to run.
        if (org.quesel.BuildConfig.TEST_HOOKS) screen.addPreference(Preference(ctx).apply {
            title = "Benchmark"; summary = "Measures on-device latency and memory with synthetic content"; isIconSpaceReserved = false
            setOnPreferenceClickListener { p -> p.summary = "Running…"; App.bg.execute { val r = Bench.run(); App.ui { if (isAdded) p.summary = r } }; true }
        })
        category(screen, "Object selection (PP-PicoDet, Apache-2.0)") {
            Models.packs.filter { it.kindType == PackKind.VISION }.forEach { addPreference(item(it.id, it.title,
                "The object under a tap in the overlay; the fixed square is used when nothing is found")) }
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
