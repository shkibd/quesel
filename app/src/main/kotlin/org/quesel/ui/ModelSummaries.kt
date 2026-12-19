package org.quesel.ui

import android.content.Context
import android.text.format.Formatter
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ml.PackKind
import org.quesel.core.ocr6t.Ocr6tBridge
import org.quesel.core.settings.OcrEngine
import org.quesel.core.settings.OcrSpeed
import org.quesel.ml.BergamotModel
import org.quesel.ml.LocalOcr
import org.quesel.ml.Models
import org.quesel.ml.Ocr6tDownload
import org.quesel.ml.Ocr6tOcr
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
    val textSummary = if (Prefs.ocrEngine == OcrEngine.OCR6T) {
        ctx.getString(
            if (LocalOcr.ready) R.string.set_models_text_summary_ocr6t else R.string.set_models_text_summary_ocr6t_need,
            Ocr6tBridge.profileFor(Prefs.ocrSpeed))
    } else {
        ctx.getString(
            if (LocalOcr.ready) R.string.set_models_text_summary else R.string.set_models_text_summary_need,
            speed, ocr.size, fmt(ocr.sumOf { it.size }))
    }
    return listOf(
        "header" to ctx.getString(R.string.set_models_header, s.installed.size, fmt(s.usedBytes), Runtime.loadedCount),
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
    ctx.getString(R.string.set_general_summary, s.installed.size,
        Formatter.formatShortFileSize(ctx, s.usedBytes), Runtime.loadedCount)

internal fun translationHeader(ctx: Context, packs: List<Pack>, installed: List<Pack>): String =
    ctx.getString(R.string.set_translation_header, installed.size, packs.size,
        Formatter.formatShortFileSize(ctx, installed.sumOf { it.size }))

internal fun describeModel(ctx: Context, id: String, installed: Boolean): String {
    val requested = when (id) {
        Models.RUNTIME -> Models.runtimeSize
        Ocr6tOcr.MODEL_DIR -> Ocr6tDownload.cachedSize()
        else -> Models.pack(id)?.size ?: 0
    }
    val downloadBytes = if (id == Models.RUNTIME) Models.runtimeDownloadSize else requested
    if (installed) return ctx.getString(R.string.set_model_installed, Formatter.formatShortFileSize(ctx, requested))
    if (downloadBytes == 0L && id == Ocr6tOcr.MODEL_DIR) return ctx.getString(R.string.set_model_download_unknown)
    return ctx.getString(R.string.set_model_download, Formatter.formatShortFileSize(ctx, downloadBytes))
}
