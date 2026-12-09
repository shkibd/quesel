package org.quesel.ui

import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ml.PackKind
import org.quesel.core.settings.OcrSpeed
import org.quesel.ml.LocalOcr
import org.quesel.ml.Models
import org.quesel.ml.Runtime

class ModelsTextFragment : ModelPackFragment() {
    override val pageTitle get() = getString(R.string.set_text_recognition)

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })

        category(screen, getString(R.string.set_options)) {
            addPreference(ListPreference(ctx).apply {
                key = "ocr_speed"; title = getString(R.string.set_ocr_speed); isIconSpaceReserved = false; setDefaultValue(OcrSpeed.BALANCED.wire)
                entries = arrayOf(ctx.getString(R.string.set_fast), ctx.getString(R.string.set_balanced), ctx.getString(R.string.set_accurate))
                entryValues = OcrSpeed.entries.map { it.wire }.toTypedArray()
                summaryProvider = Preference.SummaryProvider<ListPreference> {
                    when (OcrSpeed.of(it.value)) {
                        OcrSpeed.FAST -> getString(R.string.set_speed_fast_summary)
                        OcrSpeed.ACCURATE -> getString(R.string.set_speed_accurate_summary)
                        else -> getString(R.string.set_speed_balanced_summary)
                    }
                }
                // The value is persisted after this listener returns: refresh once it has.
                setOnPreferenceChangeListener { _, _ -> Runtime.unloadAsync(); App.main.post { onModelChanged() }; true }
            })
        }

        category(screen, getString(R.string.set_scripts)) {
            addPreference(MultiSelectListPreference(ctx).apply {
                key = "ocr_scripts"; title = getString(R.string.set_scripts_to_recognize); isIconSpaceReserved = false; setDefaultValue(setOf("latin"))
                val recs = Models.packs.filter { it.kindType == PackKind.OCR_REC && it.script != null }
                entries = recs.map { it.title }.toTypedArray(); entryValues = recs.map { checkNotNull(it.script).id }.toTypedArray()
                summaryProvider = Preference.SummaryProvider<MultiSelectListPreference> { p ->
                    getString(R.string.set_scripts_summary, recs.filter { it.script?.id in p.values }.joinToString { it.script?.id.orEmpty() })
                }
            })
            Models.packs.filter { it.kindType == PackKind.OCR_REC }.forEach {
                addPreference(item(it.id, it.title, getString(R.string.set_ppocr_mobile)))
            }
        }

        category(screen, getString(R.string.set_v6_speed_models)) {
            addPreference(item("ocr-det-v6-tiny", getString(R.string.set_ppocrv6_tiny_title), getString(R.string.set_used_fast)))
            addPreference(item("ocr-rec-v6-tiny", getString(R.string.set_v6_tiny_title), getString(R.string.set_used_fast_long)))
            addPreference(item("ocr-rec-v6-small", getString(R.string.set_v6_small_title), getString(R.string.set_used_accurate)))
        }

        category(screen, getString(R.string.set_detection)) {
            addPreference(item("ocr-det", getString(R.string.set_ppocrv5_det_title), getString(R.string.set_used_balanced)))
        }
    }

    override fun onModelChanged() {
        val app = requireContext().applicationContext
        val speed = when (Prefs.ocrSpeed) { OcrSpeed.FAST -> getString(R.string.set_fast); OcrSpeed.ACCURATE -> getString(R.string.set_accurate); OcrSpeed.BALANCED -> getString(R.string.set_balanced) }
        App.io.execute {
            val missing = LocalOcr.missing()
            val names = missing.joinToString { Models.pack(it)?.title ?: it }
            val text = app.getString(R.string.set_speed_line, speed, when {
                missing.isEmpty() -> app.getString(R.string.set_speed_all_installed)
                LocalOcr.ready -> app.getString(R.string.set_speed_missing_hint, names)
                else -> app.getString(R.string.set_speed_needs_download, names)
            })
            App.ui { if (isAdded) findPreference<Preference>("header")?.summary = text }
        }
    }
}

