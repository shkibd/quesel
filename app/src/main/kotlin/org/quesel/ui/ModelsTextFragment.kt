package org.quesel.ui

import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import org.quesel.core.ml.PackKind
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.settings.OcrSpeed
import org.quesel.ml.LocalOcr
import org.quesel.ml.Models
import org.quesel.ml.Runtime

class ModelsTextFragment : ModelPackFragment() {
    override val pageTitle get() = "Text recognition"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })

        category(screen, "Options") {
            addPreference(ListPreference(ctx).apply {
                key = "ocr_speed"; title = "Text recognition speed"; isIconSpaceReserved = false; setDefaultValue(OcrSpeed.BALANCED.wire)
                entries = arrayOf("Fast", "Balanced", "Accurate"); entryValues = OcrSpeed.entries.map { it.wire }.toTypedArray()
                summaryProvider = Preference.SummaryProvider<ListPreference> {
                    when (OcrSpeed.of(it.value)) {
                        OcrSpeed.FAST -> "PP-OCRv6 tiny detection and recognition: about 3× faster than Balanced, with about twice the errors (Japanese is not supported)."
                        OcrSpeed.ACCURATE -> "PP-OCRv5 detection and the PP-OCRv6 small recognizer: the most accurate, 1.2–1.4× slower than Balanced."
                        else -> "PP-OCRv5 mobile detection and script recognizers: the default balance of speed and accuracy."
                    }
                }
                // The value is persisted after this listener returns: refresh once it has.
                setOnPreferenceChangeListener { _, _ -> Runtime.unloadAsync(); App.main.post { onModelChanged() }; true }
            })
        }

        category(screen, "Scripts (PP-OCRv5)") {
            addPreference(MultiSelectListPreference(ctx).apply {
                key = "ocr_scripts"; title = "Scripts to recognize"; isIconSpaceReserved = false; setDefaultValue(setOf("latin"))
                val recs = Models.packs.filter { it.kindType == PackKind.OCR_REC && it.script != null }
                entries = recs.map { it.title }.toTypedArray(); entryValues = recs.map { checkNotNull(it.script).id }.toTypedArray()
                summaryProvider = Preference.SummaryProvider<MultiSelectListPreference> { p ->
                    "Each enabled script needs its pack; the most confident reading per line wins. " +
                        recs.filter { it.script?.id in p.values }.joinToString { it.script?.id.orEmpty() }
                }
            })
            Models.packs.filter { it.kindType == PackKind.OCR_REC }.forEach {
                addPreference(item(it.id, it.title, "PP-OCRv5 mobile (Apache-2.0)"))
            }
        }

        category(screen, "PP-OCRv6 speed models") {
            addPreference(item("ocr-det-v6-tiny", "Text detection (PP-OCRv6 tiny)", "Used by Fast mode"))
            addPreference(item("ocr-rec-v6-tiny", "PP-OCRv6 tiny: Latin and Chinese", "Used by Fast mode; the v5 script recognizers above still read the other scripts"))
            addPreference(item("ocr-rec-v6-small", "PP-OCRv6 small: Latin and Chinese", "Used by Accurate mode; covers Japanese too"))
        }

        category(screen, "Detection") {
            addPreference(item("ocr-det", "Text detection (PP-OCRv5 mobile)", "Used by Balanced and Accurate modes"))
        }
    }

    override fun onModelChanged() {
        val speed = when (Prefs.ocrSpeed) { OcrSpeed.FAST -> "Fast"; OcrSpeed.ACCURATE -> "Accurate"; OcrSpeed.BALANCED -> "Balanced" }
        App.io.execute {
            val missing = LocalOcr.missing()
            val names = missing.joinToString { Models.pack(it)?.title ?: it }
            val text = "Speed: $speed. " + when {
                missing.isEmpty() -> "Everything this mode needs is installed."
                LocalOcr.ready -> "Missing packs, a hint only (installed scripts still read): $names."
                else -> "Needs a download: $names."
            }
            App.ui { if (isAdded) findPreference<Preference>("header")?.summary = text }
        }
    }
}

