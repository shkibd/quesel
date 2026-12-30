package org.quesel.ui

import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.queselocr.QueselOcrBridge
import org.quesel.core.queselocr.QueselOcrPart
import org.quesel.core.settings.OcrEngine
import org.quesel.core.settings.OcrSpeed
import org.quesel.ml.LocalOcr
import org.quesel.ml.Models
import org.quesel.ml.QueselOcr
import org.quesel.ml.QueselOcrDownload
import org.quesel.ml.Pack
import org.quesel.ml.Runtime

class ModelsTextFragment : ModelPackFragment() {
    override val pageTitle get() = getString(R.string.set_text_recognition)
    private var modelGen = 0

    private fun speedSummary(engine: OcrEngine, speed: OcrSpeed): String =
        if (engine == OcrEngine.QUESEL_OCR) when (speed) {
            OcrSpeed.FAST -> getString(R.string.set_speed_quesel_ocr_fast_summary)
            OcrSpeed.ACCURATE -> getString(R.string.set_speed_quesel_ocr_accurate_summary)
            else -> getString(R.string.set_speed_quesel_ocr_balanced_summary)
        } else when (speed) {
            OcrSpeed.FAST -> getString(R.string.set_speed_fast_summary)
            OcrSpeed.ACCURATE -> getString(R.string.set_speed_accurate_summary)
            else -> getString(R.string.set_speed_balanced_summary)
        }

    private fun scriptsSummaryProvider(recs: List<Pack>) = Preference.SummaryProvider<MultiSelectListPreference> { p ->
        if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) getString(R.string.set_scripts_quesel_ocr_ignored)
        else getString(R.string.set_scripts_summary, recs.filter { it.script?.id in p.values }.joinToString { it.script?.id.orEmpty() })
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })

        category(screen, getString(R.string.set_options)) {
            addPreference(ListPreference(ctx).apply {
                key = "ocr_engine"; title = getString(R.string.set_ocr_engine); isIconSpaceReserved = false; setDefaultValue(OcrEngine.QUESEL_OCR.wire)
                entries = arrayOf(ctx.getString(R.string.set_engine_quesel_ocr), ctx.getString(R.string.set_engine_classic))
                entryValues = arrayOf(OcrEngine.QUESEL_OCR.wire, OcrEngine.CLASSIC.wire)
                summary = getString(if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) R.string.set_engine_quesel_ocr_summary else R.string.set_engine_classic_summary)
                // The value is persisted after this listener returns: refresh once it has.
                setOnPreferenceChangeListener { _, _ -> Runtime.unloadAsync(); App.main.post { onModelChanged() }; true }
            })
            addPreference(ListPreference(ctx).apply {
                key = "ocr_speed"; title = getString(R.string.set_ocr_speed); isIconSpaceReserved = false; setDefaultValue(OcrSpeed.BALANCED.wire)
                entries = arrayOf(ctx.getString(R.string.set_fast), ctx.getString(R.string.set_balanced), ctx.getString(R.string.set_accurate))
                entryValues = OcrSpeed.entries.map { it.wire }.toTypedArray()
                summary = speedSummary(Prefs.ocrEngine, Prefs.ocrSpeed)
                // The value is persisted after this listener returns: refresh once it has.
                setOnPreferenceChangeListener { _, _ -> Runtime.unloadAsync(); App.main.post { onModelChanged() }; true }
            })
        }

        category(screen, getString(R.string.set_quesel_ocr_models)) {
            addPreference(item(QueselOcr.MODEL_DIR, getString(R.string.set_quesel_ocr_model_title), getString(R.string.set_quesel_ocr_model_extra)))
            addPreference(Preference(ctx).apply {
                key = "ocr_parts"; title = getString(R.string.set_ocr_parts); isIconSpaceReserved = false; isPersistent = false; isVisible = false
                setOnPreferenceClickListener { OcrPartsDialog.show(this@ModelsTextFragment, ::snack); true }
            })
        }

        category(screen, getString(R.string.set_scripts)) {
            addPreference(MultiSelectListPreference(ctx).apply {
                key = "ocr_scripts"; title = getString(R.string.set_scripts_to_recognize); isIconSpaceReserved = false; setDefaultValue(setOf("latin"))
                val recs = Models.recognizers.filter { it.script != null }
                entries = recs.map { it.title }.toTypedArray(); entryValues = recs.map { checkNotNull(it.script).id }.toTypedArray()
                isEnabled = Prefs.ocrEngine == OcrEngine.CLASSIC
                summaryProvider = scriptsSummaryProvider(recs)
            })
            Models.recognizers.forEach {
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
        val engine = Prefs.ocrEngine
        val speedEnum = Prefs.ocrSpeed
        findPreference<MultiSelectListPreference>("ocr_scripts")?.let { p ->
            p.isEnabled = engine == OcrEngine.CLASSIC
            val recs = Models.recognizers.filter { it.script != null }
            p.summaryProvider = scriptsSummaryProvider(recs)
        }
        findPreference<ListPreference>("ocr_speed")?.summary = speedSummary(engine, speedEnum)
        val app = requireContext().applicationContext
        val my = ++modelGen
        App.io.execute {
            val missing = if (engine == OcrEngine.QUESEL_OCR) QueselOcr.missing(speedEnum) else LocalOcr.missing()
            val ready = LocalOcr.ready
            val optional = if (engine == OcrEngine.QUESEL_OCR) QueselOcr.lastMissing else emptyList()
            val names = missing.joinToString { Models.pack(it)?.title ?: it }
            val optionalNames = optional.joinToString { Models.pack(it)?.title ?: it }
            val profile = QueselOcrBridge.profileFor(speedEnum)
            val speed = when (speedEnum) {
                OcrSpeed.FAST -> app.getString(R.string.set_fast)
                OcrSpeed.ACCURATE -> app.getString(R.string.set_accurate)
                OcrSpeed.BALANCED -> app.getString(R.string.set_balanced)
            }
            val header = if (engine == OcrEngine.QUESEL_OCR) {
                if (missing.isEmpty()) app.getString(R.string.set_quesel_ocr_header_ready, speed, profile)
                else app.getString(R.string.set_quesel_ocr_header_missing, speed, profile, names)
            } else {
                val status = when {
                    missing.isEmpty() -> app.getString(R.string.set_speed_all_installed)
                    ready -> app.getString(R.string.set_speed_missing_hint, names)
                    else -> app.getString(R.string.set_speed_needs_download, names)
                }
                app.getString(R.string.set_speed_line, speed, status)
            }
            val engineSummary = when (engine) {
                OcrEngine.CLASSIC -> app.getString(R.string.set_engine_classic_summary)
                OcrEngine.QUESEL_OCR -> when {
                    missing.isEmpty() && optional.isEmpty() -> app.getString(R.string.set_engine_quesel_ocr_summary_ready)
                    missing.isEmpty() -> app.getString(R.string.set_engine_quesel_ocr_summary_optional, optionalNames)
                    optional.isEmpty() -> app.getString(R.string.set_engine_quesel_ocr_summary_missing, names)
                    else -> app.getString(R.string.set_engine_quesel_ocr_summary_missing_optional, names, optionalNames)
                }
            }
            // The parts come with the set, so there is nothing to choose without it.
            val parts = if (Models.installed(QueselOcr.MODEL_DIR)) QueselOcrDownload.installedParts() else null
            App.ui {
                if (isAdded && my == modelGen) {
                    findPreference<Preference>("ocr_parts")?.run {
                        isVisible = parts != null
                        summary = if (parts?.size == QueselOcrPart.entries.size) getString(R.string.set_ocr_parts_all)
                            else (listOf(null) + parts.orEmpty()).joinToString { OcrParts.title(context, it) }
                    }
                    findPreference<Preference>("header")?.summary = header
                    findPreference<Preference>("ocr_engine")?.summary = engineSummary
                }
            }
        }
    }
}
