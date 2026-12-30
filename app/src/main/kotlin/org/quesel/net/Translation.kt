package org.quesel.net

import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.OtherModel
import org.quesel.core.net.ScreenLanguages
import org.quesel.core.net.Translator
import org.quesel.core.net.TranslationAttempt
import org.quesel.core.net.TranslationGroups
import org.quesel.core.net.TranslationLanguages
import org.quesel.core.net.WrittenLanguages
import org.quesel.core.ocr.ScriptMerge
import org.quesel.core.text.Untranslatable
import org.quesel.ml.LangId
import org.quesel.ml.LocalMt
import org.quesel.ml.Models
import org.quesel.ml.NeedsModelException
import org.quesel.ml.phoneLanguages
import java.io.IOException
import java.util.concurrent.CancellationException

/** Chooses local or cloud translation according to settings and fallbacks. */
object Translation {
    /** [unsure]: the texts are as they were, because nothing tells which language they are in. */
    class Out(val texts: List<String>, val engine: String, val source: String?, val unsure: Boolean = false)

    /** Language of each text, the one most of the foreign text is in, and those there is no doubt about. */
    private class Read(val languages: List<String?>, val main: String?, val certain: Set<String>)

    /**
     * Screens mix languages (an English app bar over a German page), so the texts are weighed
     * together (see [ScreenLanguages]). The first [count] of [texts] are to be translated.
     */
    private fun languages(texts: List<String>, count: Int, target: String): Read {
        val known = LocalMt.languages + target
        // What the user reads, and what they have a model for, is likelier than sixty other languages.
        val likely = LocalMt.sources(target) + target + phoneLanguages()
        val kana = WrittenLanguages.kana(texts)
        val blocks = texts.map { t ->
            // An address says nothing about the page's language.
            val letters = if (Untranslatable.keep(t)) 0 else t.count { it.isLetter() }
            val chances = LangId.chances(t, kana)
            ScreenLanguages.Block(letters, TranslationLanguages.own(letters, LangId.answer(t, chances)), ScriptMerge.dominant(t), chances)
        }
        // A page in a language without a model is not one of those, but an online translator may know it.
        val whole = texts.joinToString(" ").let { all -> LangId.answer(all)?.takeIf { it.reliable && it.probability >= SURE && all.count { c -> c.isLetter() } >= WORTH } }
        val page = ScreenLanguages.page(blocks, whole?.let { known + it.language } ?: known, likely) ?: return Read(List(count) { null }, null, emptySet())
        val result = ScreenLanguages.of(blocks, page, target, known, likely)
        if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel",
            "languages: page $page, main ${result.main}, ${blocks.count { it.own != null }}/${blocks.size} texts identified, " +
                "${blocks.indices.count { blocks[it].own != null && result.languages[it] != blocks[it].own }} moved")
        return Read(result.languages.take(count), result.main, ScreenLanguages.certain(blocks, result.languages, likely))
    }

    /**
     * A word or two the user picked on a page they can read are read as that page's language. They
     * asked for a translation, though: an [online] translator finds out itself, and on the device a
     * language with a model is worth a try.
     */
    private fun picked(texts: List<String>, target: String, online: Boolean): Read? {
        val text = texts.joinToString(" ")
        if (text.count { it.isLetter() } !in 1 until WORTH) return null
        if (online) return Read(texts.map { null }, null, emptySet())
        val chances = LangId.chances(text)
        val other = LangId.likeliest(text, LocalMt.sources(target))?.takeIf { (chances[it] ?: 0f) >= MAYBE } ?: return null
        return Read(texts.map { other }, other, emptySet())
    }

    /**
     * Translates [texts] into [target]. [engine] overrides the configured translator (chosen in
     * the overlay); no fallback then. [source] is a fixed source language (chosen in the
     * overlay); null identifies each text. [cancelled] is checked before each request and
     * before every fallback engine, so a superseded job stops instead of finishing the screen.
     * [context] is other text of the same screen, which only helps to tell the language.
     * [each] gets each block as soon as an engine answers it; when an engine that answered some
     * blocks fails, [retract] runs before the fallback, so the caller clears them and a fallback
     * that skips a block cannot leave the failed engine's text on screen. [lacks] is told of the
     * texts that stay as they are because the phone has no model for their language, when there is
     * no doubt which that is. [asked]: the user picked these texts themselves.
     */
    fun translate(texts: List<String>, target: String = Prefs.targetLang, engine: String? = null,
                  source: String? = null, context: List<String> = emptyList(), cancelled: () -> Boolean = { false },
                  each: ((Int, String) -> Unit)? = null, retract: (() -> Unit)? = null,
                  lacks: ((NeedsModelException, List<Int>) -> Unit)? = null, asked: Boolean = false): Out {
        val chain = if (engine != null) listOf(Translator.of(engine) ?: throw IOException(App.instance.getString(R.string.net_unknown_translation_engine, engine)))
        else listOfNotNull(Prefs.translatorKind, Prefs.translatorFallbackKind).distinct()
        if (chain.isEmpty()) throw IOException(App.instance.getString(R.string.net_no_translation_engine))
        val screen = if (source != null) Read(texts.map { source }, source, setOf(source)) else languages(texts + context, texts.size, target)
        val read = if (screen.languages.any { it != target }) screen
            else (if (asked && source == null) picked(texts, target, online = chain.first() != Translator.LOCAL) else null) ?: return Out(texts, "none", screen.main)
        val (langs, main) = read.languages to read.main
        // The fallback loop lives in core: it checks cancellation before each engine, and an
        // engine's own cancellation ends the chain instead of falling back. A failed engine's
        // blocks are retracted before the next one runs.
        return TranslationAttempt.first(chain, cancelled, each, retract) { translator, report ->
            if (translator == Translator.LOCAL) translateLocal(texts, read, target, cancelled, report, lacks, last = translator == chain.last())
                ?.let { Out(it, translator.id, main) } ?: Out(texts, "none", null, unsure = true)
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

    /**
     * Each language group through its own route; text already in [target] stays as it is. Null
     * when there is no model for any of it and nobody can say which one is missing; if this engine
     * is not the [last] one, that is a failure like any other.
     */
    private fun translateLocal(texts: List<String>, read: Read, target: String, cancelled: () -> Boolean, each: ((Int, String) -> Unit)?,
                               lacks: ((NeedsModelException, List<Int>) -> Unit)?, last: Boolean): List<String>? {
        val langs = read.languages; val main = read.main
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
        // The language whose model the [main] way uses.
        var by = main
        if (routes[main] == null) {
            // Too little text to identify, or identified as a language without a model (a short
            // Polish caption read as Czech): the likeliest language that can be translated.
            val sample = LangId.sample(texts, langs, target)
            LangId.likeliest(sample, LocalMt.sources(target))?.takeIf { main == null || fits(sample, it) }?.let { guess ->
                by = guess
                routes[main] = LocalMt.route(guess, target)
            }
        }
        if (routes[main] == null && routes.values.all { it == null }) {
            // On a page already in [target], only a foreign block is without a model.
            val missing = main?.takeIf { it != target } ?: order.first()
            val here = groups.values.sumOf { at -> letters(at.map { texts[it] }) }
            if (last && (missing !in read.certain || here <= letters(texts) * SOME)) return null
            throw needs(missing, target)
        }
        for (lang in order) {
            if (cancelled()) throw CancellationException("translation cancelled")
            // Short or similar-language text is often identified wrongly (Polish as Slovak or
            // Czech): without a model for its language, it goes the screen's main language's way.
            // A text that cannot be misread like that stays as it is.
            val own = routes[lang]
            val (idx, left) = groups.getValue(lang).partition { own != null || lang == null || routes[main] != null && by.let { b -> b == null || fits(texts[it], b) } }
            if (left.isNotEmpty() && lang in read.certain) lacks?.invoke(needs(lang, target), left)
            val route = own ?: routes[main] ?: continue
            if (idx.isEmpty()) continue
            LocalMt.translate(idx.map { texts[it] }, route, cancelled) { j, t -> out[idx[j]] = t; each?.invoke(idx[j], t) }
        }
        return out
    }

    private fun letters(texts: List<String>) = texts.sumOf { t -> t.count { it.isLetter() } }

    /** So many letters are a sentence rather than a name. */
    private const val WORTH = 40
    /** The share of a screen's letters in a language without a model that is worth a word. */
    private const val SOME = 0.3f
    private const val SURE = 0.9f
    private const val MAYBE = 0.3f

    private fun fits(text: String, language: String) = OtherModel.fits(text.count { it.isLetter() }, LangId.chances(text), language)

    private fun needs(language: String?, target: String): NeedsModelException {
        val to = java.util.Locale(target).displayLanguage
        return NeedsModelException(
            LocalMt.suggest(language, target).let { s -> if (LocalMt.needsRuntime(s) && !Models.runtimeInstalled) listOf(Models.RUNTIME) + s else s },
            if (language == null) App.instance.getString(R.string.net_no_offline_model_unknown, to)
            else App.instance.getString(R.string.net_no_offline_model, java.util.Locale(language).displayLanguage, to), language)
    }
}
