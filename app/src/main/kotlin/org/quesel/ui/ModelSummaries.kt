package org.quesel.ui

import android.content.Context
import android.text.format.Formatter
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ml.PackKind
import org.quesel.core.queselocr.QueselOcrBridge
import org.quesel.core.settings.OcrEngine
import org.quesel.core.settings.OcrSpeed
import org.quesel.ml.BergamotModel
import org.quesel.ml.LocalOcr
import org.quesel.ml.ModelUpdates
import org.quesel.ml.Models
import org.quesel.ml.QueselOcrDownload
import org.quesel.ml.QueselOcr
import org.quesel.ml.Pack
import org.quesel.ml.Runtime

/**
 * The model page summaries. They read a [Models.Snapshot] (and prefs) only, so callers build
 * them on the IO pool and post the strings; no model file is touched on the UI thread.
 */
internal fun modelPageSummaries(ctx: Context, s: Models.Snapshot): List<Pair<String, String>> {
    fun fmt(b: Long) = Formatter.formatShortFileSize(ctx, b)
    val ocr = Models.packs.filter { it.isOcr && it.id in s.installed }
    val speed = when (Prefs.ocrSpeed) {
        OcrSpeed.FAST -> ctx.getString(R.string.set_fast)
        OcrSpeed.ACCURATE -> ctx.getString(R.string.set_accurate)
        OcrSpeed.BALANCED -> ctx.getString(R.string.set_balanced)
    }
    val mt = Models.packs.filter { it.kindType == PackKind.MT && it.bergamot }
    val mtIn = mt.filter { it.id in s.installed }
    val textSummary = if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) {
        ctx.getString(
            if (LocalOcr.ready) R.string.set_models_text_summary_quesel_ocr else R.string.set_models_text_summary_quesel_ocr_need,
            QueselOcrBridge.profileFor(Prefs.ocrSpeed))
    } else {
        ctx.getString(
            if (LocalOcr.ready) R.string.set_models_text_summary else R.string.set_models_text_summary_need,
            speed, ocr.size, fmt(ocr.sumOf { it.size }))
    }
    return listOf(
        "header" to modelsHeader(ctx, s) + " " + ctx.getString(R.string.set_models_header),
        "quick_setup" to ModelUpdates.count().let { n ->
            if (n > 0) ctx.resources.getQuantityString(R.plurals.set_n_updates, n, n) else ctx.getString(R.string.set_quick_setup_summary)
        },
        "models_text" to textSummary,
        "models_translation" to ctx.getString(
            if (BergamotModel.available) R.string.set_models_translation_summary else R.string.set_models_translation_summary_cpu,
            mtIn.size, mt.size, fmt(mtIn.sumOf { it.size })),
        "models_engine" to ctx.getString(R.string.set_models_engine_summary,
            Models.runtimeVersion,
            ctx.getString(if (Models.RUNTIME in s.installed) R.string.set_installed_state else R.string.set_not_installed_state),
            ctx.getString(if ("mt-mul-en" in s.installed) R.string.set_installed_state else R.string.set_not_installed_state)),
        "models_general" to ctx.getString(
            if (org.quesel.BuildConfig.TEST_HOOKS) R.string.set_models_general_summary_benchmark else R.string.set_models_general_summary,
            if (Prefs.threads == 0) ctx.getString(R.string.set_automatic_lower) else Prefs.threads.toString(),
            Prefs.idleUnloadSec),
    )
}

internal fun generalSummary(ctx: Context, s: Models.Snapshot): String =
    modelsHeader(ctx, s) + " " + ctx.getString(R.string.set_general_summary)

/** How many models there are, their size on disk and how many are loaded: the same line wherever it is shown. */
private fun modelsHeader(ctx: Context, s: Models.Snapshot): String =
    listOfNotNull(ctx.resources.getQuantityString(R.plurals.set_models_installed, s.count, s.count, Formatter.formatShortFileSize(ctx, s.usedBytes)),
        Runtime.loadedCount.takeIf { it > 0 }?.let { ctx.resources.getQuantityString(R.plurals.set_models_in_memory, it, it) }).joinToString(" ")

internal fun translationHeader(ctx: Context, packs: List<Pack>, installed: List<Pack>): String =
    ctx.getString(R.string.set_translation_header, installed.size, packs.size,
        Formatter.formatShortFileSize(ctx, installed.sumOf { it.size }))

internal fun describeModel(ctx: Context, id: String, installed: Boolean): String {
    val here = when (id) {
        Models.RUNTIME -> Models.runtimeSize
        QueselOcr.MODEL_DIR -> QueselOcrDownload.size()
        else -> Models.pack(id)?.size ?: 0
    }
    if (installed) return ctx.getString(R.string.set_model_installed, Formatter.formatShortFileSize(ctx, here))
    return ctx.getString(R.string.set_model_download, Formatter.formatShortFileSize(ctx, downloadSize(listOf(id))))
}
