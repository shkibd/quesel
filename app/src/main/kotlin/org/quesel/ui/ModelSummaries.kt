package org.quesel.ui

import android.content.Context
import android.text.format.Formatter
import org.quesel.core.ml.PackKind
import org.quesel.Prefs
import org.quesel.core.settings.OcrSpeed
import org.quesel.ml.BergamotModel
import org.quesel.ml.LocalOcr
import org.quesel.ml.Models
import org.quesel.ml.Pack
import org.quesel.ml.Runtime

/**
 * The model page summaries. They read a [Models.Snapshot] (and prefs) only, so callers build
 * them on the IO pool and post the strings; no model file is touched on the UI thread.
 */
internal fun modelPageSummaries(ctx: Context, s: Models.Snapshot): List<Pair<String, String>> {
    fun fmt(b: Long) = Formatter.formatShortFileSize(ctx, b)
    val ocr = Models.packs.filter { it.isOcr && it.id in s.installed }
    val speed = when (Prefs.ocrSpeed) { OcrSpeed.FAST -> "Fast"; OcrSpeed.ACCURATE -> "Accurate"; OcrSpeed.BALANCED -> "Balanced" }
    val mt = Models.packs.filter { it.kindType == PackKind.MT && it.bergamot }
    val mtIn = mt.filter { it.id in s.installed }
    return listOf(
        "header" to ("${s.installed.size} installed · ${fmt(s.usedBytes)} on device · ${Runtime.loadedCount} model(s) in memory now. " +
            "Models load when used and are freed after the idle time."),
        "models_text" to ("$speed · ${ocr.size} pack(s) installed · ${fmt(ocr.sumOf { it.size })}" +
            if (LocalOcr.ready) "" else " · needs a download"),
        "models_translation" to ("${mtIn.size} of ${mt.size} language pairs installed · ${fmt(mtIn.sumOf { it.size })}" +
            if (BergamotModel.available) "" else " · not available on this CPU"),
        "models_engine" to ("ONNX Runtime ${Models.runtimeVersion}: ${if (Models.RUNTIME in s.installed) "installed" else "not installed"} · " +
            "the multilingual model: ${if ("mt-mul-en" in s.installed) "installed" else "not installed"}"),
        "models_general" to ("Threads: ${if (Prefs.threads == 0) "automatic" else Prefs.threads.toString()} · " +
            "free model memory after ${Prefs.idleUnloadSec} s" + if (org.quesel.BuildConfig.TEST_HOOKS) " · benchmark" else ""),
    )
}

internal fun generalSummary(ctx: Context, s: Models.Snapshot): String =
    "${s.installed.size} packs installed · ${Formatter.formatShortFileSize(ctx, s.usedBytes)} on device · " +
        "${Runtime.loadedCount} model(s) in memory now. Text recognition and translation settings are on their own pages."

internal fun translationHeader(ctx: Context, packs: List<Pack>, installed: List<Pack>): String =
    "${installed.size} of ${packs.size} language pairs installed · ${Formatter.formatShortFileSize(ctx, installed.sumOf { it.size })} " +
        "(Firefox Translations, MPL-2.0). Pairs to and from English; other pairs pivot through English."

internal fun describeModel(ctx: Context, id: String, installed: Boolean): String {
    val size = if (id == Models.RUNTIME) Models.runtimeSize else Models.pack(id)?.size ?: 0
    return if (installed) "Installed · ${Formatter.formatShortFileSize(ctx, size)} · tap to remove"
    else "${Formatter.formatShortFileSize(ctx, if (id == Models.RUNTIME) Models.runtimeDownloadSize else size)} download · tap to get"
}
