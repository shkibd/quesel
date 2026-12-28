package org.quesel.ml

import android.os.SystemClock
import org.quesel.core.ml.LruCache
import org.quesel.core.ml.PackKind
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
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
    fun suggest(src: String?, tgt: String) = routes.suggest(src, tgt)
    /** Every language there is a model for, downloaded or not. */
    val languages: Set<String> by lazy { MtLanguages.sources(Models.packs.filter { it.kindType == PackKind.MT }.map { MtLanguages.Pack(it.src, it.tgt) }).toSet() }

    /** Whether [route] needs the downloadable ONNX Runtime (Opus-MT packs do, Bergamot does not). */
    fun needsRuntime(route: List<String>) = route.any { Models.pack(it)?.bergamot != true }

    private interface Translator { fun translate(texts: List<String>, cancelled: () -> Boolean): List<String> }

    private fun translator(id: String): Translator = Runtime.extra("mt:$id") {
        if (Models.pack(id)?.bergamot == true) {
            val m = BergamotModel(Models.dir(id))
            object : Translator, java.io.Closeable {
                override fun translate(texts: List<String>, cancelled: () -> Boolean) = m.translate(texts, cancelled)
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
                override fun translate(texts: List<String>, cancelled: () -> Boolean) = texts.map {
                    if (cancelled()) throw CancellationException("translation cancelled")
                    // The translator's sentence loop has no cancellation parameter; the scope
                    // carries the predicate to the decode loop on this thread.
                    MarianCancellation.scope(cancelled) { m.translate(it) }
                }
            }
        }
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

    /**
     * Translates each text in order; [each] receives results as they finish (progressive
     * overlays). Texts are sent in small batches (one model call each), in the given order, so
     * the first lines show early and the batch still amortises the call. [cancelled] stops a
     * superseded job between batches, texts and pivot hops, and inside the decode loops.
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
            val targetLocale = Models.pack(route.last())?.tgt?.let { java.util.Locale.forLanguageTag(it) } ?: java.util.Locale.ROOT
            var n = 4
            var k = 0
            while (k < todo.size) {
                if (cancelled()) throw CancellationException("translation cancelled")
                val part = todo.subList(k, minOf(todo.size, k + n))
                val prepared = part.map { Casing.prepare(texts[it]) }
                var cur = prepared.map { it.text }
                for (t in ts) {
                    if (cancelled()) throw CancellationException("translation cancelled")
                    cur = t.translate(cur, cancelled)
                }
                cur = cur.mapIndexed { j, t -> prepared[j].restore(t, targetLocale) }
                val now = SystemClock.elapsedRealtime()
                if (Prefs.cacheMinutes > 0) {
                    synchronized(cacheLock) {
                        if (cacheGen.get() == gen) part.forEachIndexed { j, i -> cache.put(key + texts[i], Hit(now, cur[j])) }
                    }
                    sweep.arm(now + Prefs.cacheMinutes * 60_000L)
                }
                part.forEachIndexed { j, i -> out[i] = cur[j]; each?.invoke(i, cur[j]) }
                k += part.size; n = 16 // first lines early, then bigger batches
            }
            out.map { requireNotNull(it) { App.instance.getString(R.string.ml_untranslated_text) } }
        }
    }
}
