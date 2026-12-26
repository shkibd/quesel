package org.quesel.net

import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.Translator
import org.quesel.core.net.TranslationAttempt
import org.quesel.core.net.TranslationGroups
import org.quesel.core.net.TranslationLanguages
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.ScriptMerge
import org.quesel.core.text.Untranslatable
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
     * each text is identified on its own. A short label follows the screen's main language (the
     * commonest one among the longer texts, or that of all the text together) unless it is in
     * another script than the screen: one or two words are not enough to tell languages of one
     * script apart (see [TranslationLanguages]).
     */
    fun languages(texts: List<String>, target: String): Pair<List<String?>, String?> {
        // An address says nothing about the page's language.
        val letters = texts.map { t -> if (Untranslatable.keep(t)) 0 else t.count { it.isLetter() } }
        val own = texts.indices.map { i -> TranslationLanguages.own(letters[i], LangId.answer(texts[i])) }
        val identified = TranslationLanguages.main(letters, own, target)
        val joined = if (identified == null) texts.joinToString(" ") else null
        val main = identified ?: joined?.let(LangId::detect)
        // A line of Polish on a Polish page read as Czech (or as the target language, and then
        // left untranslated) goes with the page when the page's language is a fair reading of it.
        val page = main?.let(Script::forLanguage) ?: ScriptMerge.dominant(joined ?: texts.joinToString(" "))
        val langs = TranslationLanguages.assign(letters, own, main,
            plausible = { i -> main != null && LangId.plausible(texts[i], main) },
            otherScript = { i -> ScriptMerge.dominant(texts[i]).let { it != null && page != null && it != page } })
        if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel",
            "languages: main $main, ${own.count { it != null }}/${own.size} texts identified, " +
                "${langs.indices.count { own[it] != null && langs[it] != own[it] }} moved to main")
        return langs to main
    }

    /**
     * Translates [texts] into [target]. [engine] overrides the configured translator (chosen in
     * the overlay); no fallback then. [source] is a fixed source language (chosen in the
     * overlay); null identifies each text. [cancelled] is checked before each request and
     * before every fallback engine, so a superseded job stops instead of finishing the screen.
     * [context] is other text of the same screen, which only helps to tell the language.
     * [each] gets each block as soon as an engine answers it; when an engine that answered some
     * blocks fails, [retract] runs before the fallback, so the caller clears them and a fallback
     * that skips a block cannot leave the failed engine's text on screen.
     */
    fun translate(texts: List<String>, target: String = Prefs.targetLang, engine: String? = null,
                  source: String? = null, context: List<String> = emptyList(), cancelled: () -> Boolean = { false },
                  each: ((Int, String) -> Unit)? = null, retract: (() -> Unit)? = null): Out {
        val (langs, main) = if (source != null) texts.map { source } to source
            else languages(texts + context, target).let { (all, main) -> all.take(texts.size) to main }
        if (langs.all { it == target }) return Out(texts, "none", main)
        val chain = if (engine != null) listOf(Translator.of(engine) ?: throw IOException(App.instance.getString(R.string.net_unknown_translation_engine, engine)))
        else listOfNotNull(Prefs.translatorKind, Prefs.translatorFallbackKind).distinct()
        if (chain.isEmpty()) throw IOException(App.instance.getString(R.string.net_no_translation_engine))
        // The fallback loop lives in core: it checks cancellation before each engine, and an
        // engine's own cancellation ends the chain instead of falling back. A failed engine's
        // blocks are retracted before the next one runs.
        return TranslationAttempt.first(chain, cancelled, each, retract) { translator, report ->
            if (translator == Translator.LOCAL) Out(translateLocal(texts, langs, main, target, cancelled, report), translator.id, main)
            else Out(translateCloud(translator, texts, langs, main, target, cancelled, report), translator.id, main)
        }
    }

    /**
     * At most two requests for a mixed screen: the blocks in the screen's [main] language (and
     * those without a language, which go with it) keep [main] as their source, everything else
     * foreign goes in one request with a null source. A fixed source is not trusted for the
     * foreign blocks: CLD3 often misreads short text, and the providers detect it better on
     * their own. Every cloud translator accepts a null source: DeepL, Google and Microsoft leave
     * the field out, LibreTranslate sends "auto" and the AI prompt names no source language.
     * Text already in [target] is not sent and stays as it is.
     */
    private fun translateCloud(translator: Translator, texts: List<String>, langs: List<String?>, main: String?,
                               target: String, cancelled: () -> Boolean, each: ((Int, String) -> Unit)?): List<String> {
        val groups = TranslationGroups.split(langs, main, target)
        return TranslationGroups.translate(texts, groups, each) { groupSource, batch ->
            if (cancelled()) throw CancellationException("translation cancelled")
            Engines.translateCloud(translator, batch, target, groupSource, cancelled)
        }
    }

    /** Each language group through its own route; text already in [target] stays as it is. */
    private fun translateLocal(texts: List<String>, langs: List<String?>, main: String?, target: String,
                               cancelled: () -> Boolean, each: ((Int, String) -> Unit)?): List<String> {
        if (cancelled()) throw CancellationException("translation cancelled")
        val out = texts.toMutableList()
        val groups = linkedMapOf<String?, MutableList<Int>>()
        for (i in texts.indices) {
            val language = langs[i]
            // Numbers and addresses stay as they are, and need no model.
            if (language != target && !Untranslatable.keep(texts[i])) groups.getOrPut(language) { ArrayList() }.add(i)
        }
        if (groups.isEmpty()) return out
        // The main language first: its text is most of the screen.
        val order = groups.keys.sortedByDescending { if (it == main) Int.MAX_VALUE else groups.getValue(it).size }
        val routes = order.associateWithTo(HashMap()) { LocalMt.route(it, target) }
        // Also when no text here was taken for it: the rest of the screen tells it, and that is the way for a line read wrongly.
        if (main != target) routes.getOrPut(main) { LocalMt.route(main, target) }
        if (routes[main] == null) {
            // Too little text to identify, or identified as a language without a model (a short
            // Polish caption read as Czech): the likeliest language that can be translated.
            LangId.likeliest(LangId.sample(texts, langs, target), LocalMt.sources(target))?.let { guess ->
                routes[main] = LocalMt.route(guess, target)
            }
        }
        if (routes[main] == null && routes.values.all { it == null }) {
            // On a page already in [target], only a foreign block is without a model.
            val missing = main?.takeIf { it != target } ?: order.first()
            throw NeedsModelException(
                LocalMt.suggest(missing, target).let { s -> if (LocalMt.needsRuntime(s) && !Models.runtimeInstalled) listOf(Models.RUNTIME) + s else s },
                missing?.let {
                    App.instance.getString(R.string.net_no_offline_model,
                        java.util.Locale(it).displayLanguage, java.util.Locale(target).displayLanguage)
                } ?: App.instance.getString(R.string.net_no_offline_model_unknown, java.util.Locale(target).displayLanguage))
        }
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
