package org.quesel.ui

import android.content.Context
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ml.PackKind
import org.quesel.core.ocr.Script
import org.quesel.core.queselocr.QueselOcrPart
import org.quesel.core.settings.OcrEngine
import org.quesel.core.settings.QuickSetup
import org.quesel.ml.BergamotModel
import org.quesel.ml.Models
import org.quesel.ml.Outlines
import org.quesel.ml.QueselOcrDownload
import org.quesel.ml.phoneLanguages

/** One model the quick setup page offers; [size] is what is still to be downloaded of it. */
internal class SetupOffer(val id: String, val title: String, val size: Long, val group: Group, val suggested: Boolean,
                          /** The script a Classic model reads. */
                          val script: Script? = null) {
    enum class Group { TEXT, TRANSLATION, OBJECTS }

    val part: QueselOcrPart? = QueselOcrDownload.part(id)

    companion object {
        /** The models for the languages of the phone; [everyScript] adds the scripts it is not set to. Not on the main thread. */
        fun find(c: Context, installed: Set<String>, everyScript: Boolean): List<SetupOffer> =
            text(c, installed, everyScript) + translation() + objects(c)

        private fun text(c: Context, installed: Set<String>, everyScript: Boolean): List<SetupOffer> {
            if (Prefs.ocrEngine != OcrEngine.QUESEL_OCR) {
                val suggested = QuickSetup.scripts(phoneLanguages())
                // Scripts already switched on elsewhere are shown too, so the page writes the whole choice.
                return (suggested + Prefs.ocrScriptSet).distinct().mapNotNull { s ->
                    Models.recognizers.firstOrNull { it.script == s }
                        ?.let { SetupOffer(it.id, it.title, it.size, Group.TEXT, s in suggested, s) }
                }
            }
            val wanted = QueselOcrDownload.wanted
            // What is here already needs no row, unless it is a script of this phone.
            val shown = wanted.filterNot { QueselOcrDownload.id(it) in installed } + QueselOcrPart.suggested(phoneLanguages())
            val parts = QueselOcrPart.entries.filter { everyScript || !it.isScript || it in shown }
            return (listOf(null) + parts).map {
                SetupOffer(QueselOcrDownload.id(it), OcrParts.title(c, it), QueselOcrDownload.missingSize(it), Group.TEXT, it == null || it in wanted)
            }
        }

        private fun translation(): List<SetupOffer> {
            if (!BergamotModel.available) return emptyList()
            return QuickSetup.translations(phoneLanguages(), Prefs.targetLang).mapNotNull { (s, t) ->
                Models.packs.firstOrNull { it.kindType == PackKind.MT && it.bergamot && it.src == s && it.tgt == t }
                    ?.let { SetupOffer(it.id, it.title, it.size, Group.TRANSLATION, true) }
            }
        }

        private fun objects(c: Context): List<SetupOffer> = listOfNotNull(
            Models.pack(Outlines.PACK)?.takeIf { it.downloadable || Outlines.ready }?.let {
                SetupOffer(it.id, c.getString(R.string.set_setup_object_model), it.size, Group.OBJECTS, Prefs.smartSelect)
            })
    }
}
