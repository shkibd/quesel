package org.quesel.ml

import android.os.SystemClock
import org.quesel.core.ml.LruCache
import org.quesel.core.ml.PackKind
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.R
import org.quesel.runSafely
import org.quesel.core.mt.Casing
import org.quesel.core.mt.MarianCancellation
import org.quesel.core.mt.MarianConfig
import org.quesel.core.mt.MarianTranslator
import org.quesel.core.mt.MarianVocab
import org.quesel.core.mt.MtLanguages
import org.quesel.core.mt.SentencePiece
import org.quesel.core.text.Untranslatable
import java.util.concurrent.CancellationException

/** On-device translation: routes between language pairs, loads the models and caches results. */
object LocalMt {
    private val routes by lazy { TranslationPacks(Models.packs, Models::installed) { BergamotModel.available } }

    fun route(src: String?, tgt: String) = routes.route(src, tgt)
    fun sources(tgt: String) = routes.sources(tgt)
    /** What to download for [src] to [tgt]: its own model, and in its place the one for many languages, if there is that choice. */
    fun suggest(src: String?, tgt: String) = withRuntime(routes.suggest(src, tgt))
    fun suggestMany(src: String?, tgt: String) = withRuntime(routes.suggestMany(src, tgt))
    private fun withRuntime(packs: List<String>) = if (needsRuntime(packs) && !Models.runtimeInstalled) listOf(Models.RUNTIME) + packs else packs
    /** Every language there is a model for, downloaded or not. */
    val languages: Set<String> by lazy { MtLanguages.sources(Models.packs.filter { it.kindType == PackKind.MT }.map { MtLanguages.Pack(it.src, it.tgt) }).toSet() }

    /** Whether [route] needs the downloadable ONNX Runtime (Opus-MT packs do, Bergamot does not). */
    fun needsRuntime(route: List<String>) = route.any { Models.pack(it)?.bergamot != true }

    /** [each] gets every translation when it is finished, in any order. */
    private interface Translator { fun translate(texts: List<String>, cancelled: () -> Boolean, each: (Int, String) -> Unit) }

    private fun translator(id: String): Translator = Runtime.extra("mt:$id") {
        if (Models.pack(id)?.bergamot == true) {
            val m = BergamotModel(Models.dir(id))
            object : Translator, java.io.Closeable {
                override fun translate(texts: List<String>, cancelled: () -> Boolean, each: (Int, String) -> Unit) = m.translate(texts, cancelled, each)
                override fun close() = m.close()
            }
        } else {
            val f = { n: String -> Models.file(id, n) }
            val m = MarianTranslator(
                Runtime.session(f("encoder.onnx")), Runtime.session(f("decoder.onnx")),
                SentencePiece.load(f("source.spm").readBytes()),
                MarianVocab.parse(f("vocab.json").readText()),
                MarianConfig.parse(f("config.json").readText(), f("generation_config.json").takeIf { it.exists() }?.readText()),
            )
            object : Translator {
                override fun translate(texts: List<String>, cancelled: () -> Boolean, each: (Int, String) -> Unit) = texts.forEachIndexed { i, text ->
                    if (cancelled()) throw CancellationException("translation cancelled")
                    // The translator's sentence loop has no cancellation parameter; the scope
                    // carries the predicate to the decode loop on this thread.
                    each(i, MarianCancellation.scope(cancelled) { m.translate(text) })
                }
            }
        }
    }

    /** The way the last text took, and the language it went to. */
    @Volatile private var last: Pair<String, List<String>>? = null

    /**
     * Loads what texts in [source] will need, so that the first one does not wait for it. Null is
     * "any language": then the last one used is likely, or the only one there is a model for.
     */
    fun warm(source: String?, target: String) = App.bg.execute {
        runSafely {
            val route = if (source != null) route(source, target)
                else last?.takeIf { it.first == target }?.second ?: sources(target).singleOrNull()?.let { route(it, target) }
            // Models can be deleted meanwhile; the first text reports what is missing.
            if (route != null && route.all(Models::installed) && (!needsRuntime(route) || Models.runtimeInstalled)) Runtime.use { route.forEach(::translator) }
        }.onFailure { if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "translation warm-up: ${it.javaClass.simpleName}") }
    }

    /**
     * Recent translations (route + text), so a screen seen again translates at once. RAM only, kept
     * for the "Keep results in memory" time like online results, and cleared with the history.
     */
    private class Hit(val at: Long, val text: String)
    private val cache = LruCache<String, Hit>(2000)
    /** Counts clears, so a translation that started before one cannot store its result after it. */
    private val cacheGen = java.util.concurrent.atomic.AtomicInteger()
    /** Guards the generation check and the stores that follow it against a clear in between. */
    private val cacheLock = Any()
    fun clearCache() = synchronized(cacheLock) { cacheGen.incrementAndGet(); cache.clear() }

    /**
     * Expired entries are also dropped by a sweep, not only when the same text is read again:
     * screen text must not stay in memory past the "Keep results in memory" time while the
     * overlay is idle. The sweep runs when the oldest entry expires.
     */
    private val sweep = org.quesel.ExpirySweep {
        val ttl = Prefs.cacheMinutes * 60_000L
        val now = SystemClock.elapsedRealtime()
        synchronized(cacheLock) {
            cache.removeIf { now - it.at >= ttl }
            cache.minOfOrNull { it.at }?.plus(ttl)
        }
    }
    /** Drops expired translations now: the cache time was shortened. */
    fun sweepCache() = sweep.now()
    private fun cached(k: String): String? = synchronized(cacheLock) {
        val hit = cache.get(k) ?: return null
        if (SystemClock.elapsedRealtime() - hit.at < Prefs.cacheMinutes * 60_000L) return hit.text
        cache.remove(k)
        null
    }

    /** Keeps [text] unless the cache was cleared since [gen]. */
    private fun store(k: String, text: String, gen: Int) {
        if (Prefs.cacheMinutes <= 0) return
        val now = SystemClock.elapsedRealtime()
        synchronized(cacheLock) { if (cacheGen.get() == gen) cache.put(k, Hit(now, text)) }
        sweep.arm(now + Prefs.cacheMinutes * 60_000L)
    }

    /**
     * Translates the texts; [each] receives each result as soon as it is finished (progressive
     * overlays), in any order. [cancelled] stops a superseded job between the engine's chunks,
     * texts and pivot hops, and inside the decode loops.
     */
    fun translate(texts: List<String>, route: List<String>, cancelled: () -> Boolean = { false },
                  each: ((Int, String) -> Unit)? = null): List<String> {
        if (cancelled()) throw CancellationException("translation cancelled")
        if (needsRuntime(route) && !Models.runtimeInstalled) throw NeedsModelException(listOf(Models.RUNTIME), App.instance.getString(R.string.ml_runtime_not_downloaded))
        val key = route.joinToString(">") + "\u0000"
        val gen = cacheGen.get()
        val out = arrayOfNulls<String>(texts.size)
        val todo = ArrayList<Int>()
        texts.forEachIndexed { i, t -> (if (Untranslatable.keep(t)) t else cached(key + t))?.let { out[i] = it } ?: todo.add(i) }
        out.forEachIndexed { i, r -> if (r != null) each?.invoke(i, r) }
        if (todo.isEmpty()) return out.map { requireNotNull(it) { App.instance.getString(R.string.ml_untranslated_text) } }
        return Runtime.use {
            val ts = route.map { pack ->
                if (cancelled()) throw CancellationException("translation cancelled")
                translator(pack)
            }
            Models.pack(route.last())?.tgt?.let { last = it to route }
            val targetLocale = Models.pack(route.last())?.tgt?.let { java.util.Locale.forLanguageTag(it) } ?: java.util.Locale.ROOT
            val prepared = todo.map { Casing.prepare(texts[it]) }
            var cur = prepared.map { it.text }
            // The hops of a pivot route before the last one have nothing to show yet.
            for (t in ts.dropLast(1)) {
                val next = arrayOfNulls<String>(cur.size)
                t.translate(cur, cancelled) { j, text -> next[j] = text }
                cur = next.map { requireNotNull(it) { App.instance.getString(R.string.ml_untranslated_text) } }
            }
            if (cancelled()) throw CancellationException("translation cancelled")
            ts.last().translate(cur, cancelled) { j, text ->
                val i = todo[j]
                val done = prepared[j].restore(text, targetLocale)
                store(key + texts[i], done, gen)
                out[i] = done
                each?.invoke(i, done)
            }
            out.map { requireNotNull(it) { App.instance.getString(R.string.ml_untranslated_text) } }
        }
    }
}
