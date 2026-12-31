package org.quesel.ui

import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.settings.OcrEngine
import org.quesel.ml.Models
import org.quesel.ml.NeedsModelException
import org.quesel.ml.QueselOcr
import org.quesel.ml.QueselOcrDownload
import org.quesel.ui.lens.DownloadCard

/** Explains what is missing and downloads it only when the user taps; [then] runs once it is there. [missing] may know another choice. */
internal fun LensActivity.downloadPrompt(ids: List<String>, why: String, missing: NeedsModelException? = null, then: () -> Unit) {
    if (ids.isEmpty()) renderer.card(why, null, null) else DownloadCard(this, ids, why, ModelChoice.of(missing), then).show()
}

/** What the model [id] is called where it is offered. */
internal fun LensActivity.modelName(id: String): String = when (id) {
    Models.RUNTIME -> getString(R.string.set_ai_engine, Models.runtimeVersion)
    QueselOcr.MODEL_DIR -> getString(R.string.set_quesel_ocr_model_title)
    else -> QueselOcrDownload.part(id)?.let { OcrParts.title(this, it) } ?: Models.pack(id)?.title ?: id
}

/** Many boxes looked like text but nothing here could read them. */
internal fun LensActivity.scriptHint() {
    if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) renderer.card(getString(R.string.ov_script_hint_more), getString(R.string.set_quick_setup)) { openSettings("setup") }
    else renderer.card(getString(R.string.ov_script_hint, Prefs.ocrScriptSet.joinToString { it.id }), getString(R.string.ov_models)) { openSettings("models") }
}
