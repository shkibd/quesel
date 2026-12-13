package org.quesel.ml

import android.os.SystemClock
import org.quesel.core.ml.PackKind
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.mt.Casing
import org.quesel.core.mt.MarianCancellation
import org.quesel.core.mt.MarianConfig
import org.quesel.core.mt.MarianTranslator
import org.quesel.core.mt.MarianVocab
import org.quesel.core.mt.SentencePiece
import java.util.concurrent.CancellationException

/** On-device translation: routes between language pairs, loads the models and caches results. */
object LocalMt {
    /** Packs that can run on this phone (Bergamot needs its bundled engine for this ABI). */
    private fun usable(p: Pack) = p.kindType == PackKind.MT && (!p.bergamot || BergamotModel.available)

    /**
     * Translation route: direct pair, or pivot through English; returns pack ids, or null.
     * Firefox Translations (Bergamot) packs come first in the catalogue, so they are preferred.
     */
    fun route(src: String?, tgt: String): List<String>? {
        fun has(s: String, t: String): String? {
            Models.packs.firstOrNull { usable(it) && it.src == s && it.tgt == t && Models.installed(it.id) }?.let { return it.id }
            // Traditional text with only the Simplified source pack installed still translates
            // through it rather than not at all; the Hant pack is preferred when present.
            if (s == "zh-Hant") Models.packs.firstOrNull { usable(it) && it.src == "zh" && it.tgt == t && Models.installed(it.id) }?.let { return it.id }
            return null
        }
        val anyEn = Models.packs.firstOrNull { usable(it) && it.src == "*" && it.tgt == "en" && Models.installed(it.id) }?.id
        if (src != null) has(src, tgt)?.let { return listOf(it) }
        val toEn = if (src == "en") null else (src?.let { has(it, "en") } ?: anyEn)
        if (tgt == "en") return toEn?.let { listOf(it) }
        val fromEn = has("en", tgt) ?: return null
        return if (src == "en") listOf(fromEn) else toEn?.let { listOf(it, fromEn) }
    }

    /** Source languages with an installed route to [tgt] (not "any language" packs). */
    fun sources(tgt: String): Set<String> =
        Models.packs.filter { usable(it) && it.src != "*" && it.src != tgt && Models.installed(it.id) }
            .mapNotNull { it.src }.filterTo(HashSet()) { route(it, tgt) != null }

    /** Packs to suggest for download when no route exists (both halves of a pivot). */
    fun suggest(src: String?, tgt: String): List<String> {
        fun pack(s: String?, t: String) = Models.packs.firstOrNull { usable(it) && it.src == s && it.tgt == t }?.id
        pack(src, tgt)?.let { return listOf(it) }
        val toEn = if (src == "en") null else pack(src, "en") ?: "mt-mul-en"
        val fromEn = if (tgt == "en") null else pack("en", tgt)
        return listOfNotNull(toEn, fromEn).filter { !Models.installed(it) }
    }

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
     * overlay is idle. One sweep is pending at a time; it re-arms while entries are left.
     */
    private val sweepPending = java.util.concurrent.atomic.AtomicBoolean()
    private fun scheduleSweep() {
        if (!sweepPending.compareAndSet(false, true)) return
        App.main.postDelayed({ App.bg.execute(::sweep) }, Prefs.cacheMinutes * 60_000L + 1_000L)
    }
    private fun sweep() {
        sweepPending.set(false)
        val ttl = Prefs.cacheMinutes * 60_000L
        val now = SystemClock.elapsedRealtime()
        val left = synchronized(cacheLock) { cache.removeIf { now - it.at >= ttl } }
        if (left > 0 && ttl > 0) scheduleSweep()
    }
    private fun cached(k: String): String? = cache.get(k)?.takeIf { SystemClock.elapsedRealtime() - it.at < Prefs.cacheMinutes * 60_000L }?.text
        ?: run { cache.remove(k); null }

    /**
     * Nothing to translate: numbers, prices, times, links, e-mail addresses, symbols. A link
     * includes a bare host with a port or path, as a browser's address bar shows it.
     */
    // Possessive quantifiers and at most 16 labels: a 10 kB OCR line of dots and dashes must not
    // recurse the regex engine, and no real host name has that many labels.
    private val link = Regex("""\s*(https?://\S+|www\.\S+|\S+@\S+\.\S+|[\w-]++(?:\.[\w-]++){1,16}+(?::\d++)?/\S*|[\w-]++(?:\.[\w-]++){1,16}+:\d++)\s*""")
    private fun asIs(t: String) = t.none { it.isLetter() } || link.matches(t)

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
        texts.forEachIndexed { i, t -> (if (asIs(t)) t else cached(key + t))?.let { out[i] = it } ?: todo.add(i) }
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
                    scheduleSweep()
                }
                part.forEachIndexed { j, i -> out[i] = cur[j]; each?.invoke(i, cur[j]) }
                k += part.size; n = 16 // first lines early, then bigger batches
            }
            out.map { requireNotNull(it) { App.instance.getString(R.string.ml_untranslated_text) } }
        }
    }
}
