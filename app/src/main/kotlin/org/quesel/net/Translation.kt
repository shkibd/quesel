package org.quesel.net

import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Translator
import org.quesel.ml.LangId
import org.quesel.ml.LocalMt
import org.quesel.ml.Models
import org.quesel.ml.NeedsModelException
import java.io.IOException
import java.util.concurrent.CancellationException

/** Chooses local or cloud translation according to settings and fallbacks. */
object Translation {
    class Out(val texts: List<String>, val engine: String, val source: String?)

    /**
     * Language of each text. Screens mix languages (an English app bar over a German page), so
     * each text is identified on its own; texts too short to tell take the screen's main
     * language, which is the commonest one among the others (or that of all the text together).
     */
    fun languages(texts: List<String>, target: String): Pair<List<String?>, String?> {
        val own = texts.map { t -> if (t.count { it.isLetter() } >= 12) LangId.detect(t) else null }
        val main = own.filterNotNull().filter { it != target }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            ?: LangId.detect(texts.joinToString(" "))
        // A line of Polish on a Polish page read as Czech (or as the target language, and then
        // left untranslated) goes with the page when the page's language is a fair reading of it.
        val langs = texts.indices.map { i ->
            val l = own[i]
            if (l == null || (main != null && l != main && LangId.plausible(texts[i], main))) main else l
        }
        if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel",
            "languages: main $main, ${own.count { it != null }}/${own.size} texts identified, " +
                "${langs.indices.count { own[it] != null && langs[it] != own[it] }} moved to main")
        return langs to main
    }

    /**
     * Translates [texts] into [target]. [engine] overrides the configured translator (chosen in
     * the overlay); no fallback then. [source] is a fixed source language (chosen in the
     * overlay); null identifies each text. [cancelled] is checked before each request of a
     * per-text fallback, so a superseded job stops instead of finishing the screen.
     */
    fun translate(texts: List<String>, target: String = Prefs.targetLang, engine: String? = null,
                  source: String? = null, cancelled: () -> Boolean = { false },
                  each: ((Int, String) -> Unit)? = null): Out {
        val (langs, main) = if (source == null) languages(texts, target) else texts.map { source } to source
        if (langs.all { it == target }) return Out(texts, "none", main)
        val chain = if (engine != null) listOf(Translator.of(engine) ?: throw IOException(App.instance.getString(R.string.net_unknown_translation_engine, engine)))
        else listOfNotNull(Prefs.translatorKind, Prefs.translatorFallbackKind).distinct()
        var err: Exception? = null
        for (translator in chain) {
            try {
                return if (translator == Translator.LOCAL) Out(translateLocal(texts, langs, main, target, cancelled, each), translator.id, main)
                else Out(Engines.translateCloud(translator, texts, target, main, cancelled).also { r -> if (each != null) r.forEachIndexed(each) }, translator.id, main)
            } catch (e: CancellationException) {
                throw e // the user's newer selection: a fallback engine must not run for it
            } catch (e: Exception) { err = e } // try the next configured engine; the last error is rethrown
        }
        throw err ?: IOException(App.instance.getString(R.string.net_no_translation_engine))
    }

    /** Each language group through its own route; text already in [target] stays as it is. */
    private fun translateLocal(texts: List<String>, langs: List<String?>, main: String?, target: String,
                               cancelled: () -> Boolean, each: ((Int, String) -> Unit)?): List<String> {
        if (cancelled()) throw CancellationException("translation cancelled")
        val out = texts.toMutableList()
        val groups = texts.indices.filter { langs[it] != target }.groupBy { langs[it] }
        // The main language first: its text is most of the screen.
        val order = groups.keys.sortedByDescending { if (it == main) Int.MAX_VALUE else groups.getValue(it).size }
        val routes = order.associateWith { LocalMt.route(it, target) }.toMutableMap()
        if (routes[main] == null) {
            // Too little text to identify, or identified as a language without a model (a short
            // Polish caption read as Czech): the likeliest language that can be translated.
            LangId.likeliest(texts.filterIndexed { i, _ -> langs[i] != target }.joinToString(" "), LocalMt.sources(target))?.let { guess ->
                routes[main] = LocalMt.route(guess, target)
            }
        }
        if (routes[main] == null && routes.values.all { it == null }) throw NeedsModelException(
            LocalMt.suggest(main, target).let { s -> if (LocalMt.needsRuntime(s) && !Models.runtimeInstalled) listOf(Models.RUNTIME) + s else s },
            main?.let {
                App.instance.getString(R.string.net_no_offline_model,
                    java.util.Locale(it).displayLanguage, java.util.Locale(target).displayLanguage)
            } ?: App.instance.getString(R.string.net_no_offline_model_unknown, java.util.Locale(target).displayLanguage))
        for (lang in order) {
            if (cancelled()) throw CancellationException("translation cancelled")
            // Short or similar-language text is often identified wrongly (Polish as Slovak or
            // Czech): without a model for its language, it goes the screen's main language's way.
            val route = routes[lang] ?: routes[main] ?: LocalMt.route(main, target) ?: continue
            val idx = groups.getValue(lang)
            LocalMt.translate(idx.map { texts[it] }, route, cancelled) { j, t -> out[idx[j]] = t; each?.invoke(idx[j], t) }
        }
        return out
    }
}
