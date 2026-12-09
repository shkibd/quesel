package org.quesel.ml

import org.quesel.core.ocr.Ncnn
import org.quesel.core.ocr.NcnnNet

import android.graphics.Bitmap
import android.graphics.Rect
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.mt.MarianConfig
import org.quesel.core.mt.MarianTranslator
import org.quesel.core.mt.MarianVocab
import org.quesel.core.mt.SentencePiece
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.PaddleDict
import org.quesel.core.ocr.PaddleOcr
import org.quesel.core.ocr.ScriptMerge
import org.quesel.core.ocr.ScriptReadGate
import org.quesel.core.ocr.TextLine
import org.quesel.net.Engines
import java.io.IOException

/** Software ARGB pixels of (a region of) a possibly hardware-backed bitmap. */
fun Bitmap.argb(region: Rect? = null): ArgbImage {
    val r = region ?: Rect(0, 0, width, height)
    val sw = if (config == Bitmap.Config.HARDWARE || r.width() != width || r.height() != height) {
        val sub = if (r.width() == width && r.height() == height) this else Bitmap.createBitmap(this, r.left, r.top, r.width(), r.height())
        sub.copy(Bitmap.Config.ARGB_8888, false).also { if (sub !== this) sub.recycle() }
    } else this
    val px = IntArray(sw.width * sw.height)
    sw.getPixels(px, 0, sw.width, 0, 0, sw.width, sw.height)
    val img = ArgbImage(sw.width, sw.height, px)
    if (sw !== this) sw.recycle()
    return img
}

object LocalOcr {
    private const val LATIN = "latin"
    private const val CJK = "cjk"

    /** The PP-OCRv6 recognizer this speed mode uses, or null for Balanced (PP-OCRv5 scripts). */
    private fun v6RecPack() = when (Prefs.ocrSpeed) {
        "fast" -> "ocr-rec-v6-tiny"
        "accurate" -> "ocr-rec-v6-small"
        else -> null
    }

    private fun detPack() = if (Prefs.ocrSpeed == "fast") "ocr-det-v6-tiny" else "ocr-det"

    /**
     * PP-OCRv6 reads Latin and Chinese; the v5 Latin and CJK packs would only repeat its work,
     * so they step aside. Every other enabled script keeps its own v5 recognizer: v6 returns
     * blanks for Cyrillic, Greek, Korean and the rest, and [ScriptMerge] then prefers the v5 line.
     */
    private fun scriptPacks() = Models.packs.filter { p ->
        p.kind == "ocr-rec" && p.script in Prefs.ocrScripts &&
            (v6RecPack() == null || (p.script != LATIN && p.script != CJK))
    }

    /** One recognizer over [det], with the dictionary its pack ships (v5 YAML or v6 ppocr_keys text). */
    private fun recognizer(det: NcnnNet, p: Pack): PaddleOcr {
        val dict = Runtime.extra("dict:${p.id}") {
            val text = Models.file(p.id, "rec.txt")
            if (text.exists()) PaddleDict.parseTxt(text.readText())
            else PaddleDict.parseYaml(Models.file(p.id, "rec.yml").readText())
        }
        return PaddleOcr(det, NcnnLat.load(p.id, "rec.param", Models.file(p.id, "rec.bin"), 1), dict,
            if (detPack().startsWith("ocr-det-v6")) PaddleOcr.DetPost.V6 else PaddleOcr.DetPost.V5)
    }

    /** Pack ids still needed before local OCR can run. */
    fun missing(): List<String> = buildList {
        val det = detPack()
        if (!Models.installed(det)) add(det)
        val v6 = v6RecPack()
        if (v6 != null) {
            if (!Models.installed(v6)) add(v6)
        } else {
            val rec = scriptPacks()
            if (rec.none { Models.installed(it.id) }) add(rec.firstOrNull()?.id ?: "ocr-latin")
        }
    }

    /**
     * [missing] hits the filesystem (a stat and a stamp read per model file), so the answer is
     * cached: it changes only with the OCR settings or when a model is installed or removed.
     */
    @Volatile private var readyKey: String? = null
    @Volatile private var readyValue = false
    val ready get(): Boolean {
        val key = Prefs.ocrSpeed + '\u0000' + Prefs.ocrScripts
        if (key != readyKey) { readyValue = missing().isEmpty(); readyKey = key }
        return readyValue
    }
    /** Forgets the cached [ready] answer (models changed on disk). */
    fun invalidate() { readyKey = null }

    /**
     * Detects + recognizes text. Lines from every enabled, installed script model are scored and
     * the most confident reading per line wins (multi-script screens work without a language pick).
     * Coordinates are in [img] pixels.
     */
    /** From the last [run]: boxes that looked like text but read as (almost) nothing, and all boxes. */
    @Volatile var unread = 0; @Volatile var readable = 0
    val mostlyUnreadable get() = unread >= 3 && unread * 4 >= readable

    /** Timings and reader calls of the last [run], for debug acceptance tests. */
    class RunStats(val detMs: Long, val readMs: Long, val totalMs: Long, val latinCalls: Int, val cyrillicCalls: Int,
                   val readers: List<String> = emptyList(), val gated: Boolean = false)
    @Volatile var lastRun: RunStats? = null

    /**
     * Detection and one recognizer per enabled script (ncnn networks are cached by [Runtime]).
     * The recognizers, and with them their tensors, are made per run on purpose: kept per thread
     * they held 15-30 MB through the idle window and measured no faster.
     */
    private fun engines(): List<Pair<String, PaddleOcr>> {
        val detId = detPack()
        val det = NcnnLat.load(detId, "det.param", Models.file(detId, "det.bin"), Runtime.threads(), recognizer = false)
        val out = ArrayList<Pair<String, PaddleOcr>>()
        val v6 = v6RecPack()?.let { Models.pack(it) }?.takeIf { Models.installed(it.id) }
        // Tagged Latin: it stands in for the Latin script pack. ScriptMerge still looks at the
        // text itself, so its Chinese reading is scored as CJK.
        if (v6 != null) out += LATIN to recognizer(det, v6)
        for (p in scriptPacks().filter { Models.installed(it.id) }) out += (p.script ?: LATIN) to recognizer(det, p)
        // No script enabled (or none installed yet): read with Latin rather than nothing.
        if (out.isEmpty()) Models.pack("ocr-latin")?.takeIf { Models.installed(it.id) }?.let { out += LATIN to recognizer(det, it) }
        return out
    }

    /**
     * Loads the models ahead of use (called when the edge hold starts), so the first reading
     * after opening does not pay for loading them. No-op when they are already loaded.
     */
    fun warm() {
        if (!ready) return
        App.bg.execute { runCatching { Runtime.use { engines() } } }
    }

    // Worker layout knobs (debug sweeps in Bench): null = default.
    @Volatile var workersOverride: Int? = null
    @Volatile var powersaveMode = 0

    /** Reads [quads] with [r]'s networks, spread over [Runtime.threads] workers. */
    fun recognize(r: PaddleOcr, img: ArgbImage, quads: List<org.quesel.core.ocr.Quad>,
                  cancelled: () -> Boolean = { false }): List<TextLine> =
        ReadPool.read(r, img, quads, workersOverride ?: Runtime.threads(), powersaveMode, cancelled)

    /** The engines for a debug sweep. */
    fun enginesForBench() = engines()

    /**
     * [skip]: boxes not worth reading, e.g. where the app's own text already is (checked after
     * detection, so a late answer still helps).
     */
    fun run(img: ArgbImage, maxSide: Int = 1280, skip: ((org.quesel.core.ocr.Quad) -> Boolean)? = null,
            cancelled: () -> Boolean = { false }): List<TextLine> {
        if (cancelled()) return emptyList()
        val m = missing(); if (m.isNotEmpty()) throw NeedsModelException(m, "Local text recognition needs a download")
        // The user waits for this, but callers run it on App.bg at background priority.
        val tid = android.os.Process.myTid(); val priority = android.os.Process.getThreadPriority(tid)
        if (priority > 0) runCatching { android.os.Process.setThreadPriority(0) }
        try { return runAtPriority(img, maxSide, skip, cancelled) } finally { if (priority > 0) runCatching { android.os.Process.setThreadPriority(priority) } }
    }

    private fun runAtPriority(img: ArgbImage, maxSide: Int, skip: ((org.quesel.core.ocr.Quad) -> Boolean)?,
                              cancelled: () -> Boolean): List<TextLine> {
        return Runtime.use {
            val recs = engines()
            if (cancelled()) return@use emptyList()
            val t0 = android.os.SystemClock.elapsedRealtime()
            val found = recs[0].second.detect(img, maxSide).also { Ncnn.purge() }
            if (cancelled()) return@use emptyList()
            val quads = if (skip == null) found else found.filterNot(skip)
            val t1 = android.os.SystemClock.elapsedRealtime()
            if (quads.isEmpty()) {
                if (!cancelled()) lastRun = RunStats(t1 - t0, 0, t1 - t0, 0, 0)
                return@use emptyList()
            }
            // Balanced, Latin + Cyrillic, full screen (1600) or selection (1280), both measured: the
            // gate skips a reader on boxes where its reading cannot win ScriptMerge.
            val latin = recs.firstOrNull { it.first == LATIN }?.second
            val cyrillic = recs.firstOrNull { it.first == "cyrillic" }?.second
            val gated = if (v6RecPack() == null && (maxSide == 1600 || maxSide == 1280) && recs.size == 2 && latin != null && cyrillic != null)
                ScriptReadGate.read(quads) { cyr, boxes ->
                    if (boxes.isEmpty() || cancelled()) emptyList() else recognize(if (cyr) cyrillic else latin, img, boxes, cancelled)
                }
            else null
            val best = if (gated != null) ScriptMerge.merge(listOf(LATIN to gated.latin, "cyrillic" to gated.cyrillic))
            else {
                val per = ArrayList<Pair<String, List<TextLine>>>(recs.size)
                for ((script, r) in recs) {
                    if (cancelled()) return@use emptyList()
                    per += script to recognize(r, img, quads, cancelled)
                }
                ScriptMerge.merge(per)
            }
            // A superseded run must not overwrite the stats (and so the "unreadable" hint) of the run that replaced it.
            if (cancelled()) return@use emptyList()
            val t2 = android.os.SystemClock.elapsedRealtime()
            lastRun = RunStats(t1 - t0, t2 - t1, t2 - t0, gated?.latinCalls ?: if (latin != null) quads.size else 0, // ungated: every box
                gated?.cyrillicCalls ?: if (cyrillic != null) quads.size else 0, recs.map { it.first }, gated != null)
            if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "ocr ${img.width}x${img.height}: det ${t1 - t0} ms, rec ${quads.size}/${found.size} boxes x ${recs.size} ${t2 - t1} ms" +
                (gated?.let { " · gate calls lat ${it.latinCalls} cyr ${it.cyrillicCalls}" } ?: "") +
                " · det net ${(recs[0].second.detNet as? NcnnNet)?.stats()} · rec net ${recs.joinToString { (it.second.recNet as? NcnnNet)?.stats() ?: "" }}" +
                " · pool ${ReadPool.reads.getAndSet(0)} reads, wall ${ReadPool.wallNanos.getAndSet(0) / 1_000_000} ms, busy ${ReadPool.busyNanos.getAndSet(0) / 1_000_000} ms" +
                " · prep ${PaddleOcr.prepNanos.getAndSet(0) / 1_000_000} ms, decode ${PaddleOcr.decodeNanos.getAndSet(0) / 1_000_000} ms")
            // Text-shaped boxes that no enabled model could read: usually a script whose pack is off.
            unread = best.count { l -> val b = l.quad.bounds(); (b[2] - b[0]) > 3 * (b[3] - b[1]) && (b[3] - b[1]) > 14 &&
                l.text.count { it.isLetterOrDigit() } < 2 }
            readable = best.size
            Ncnn.purge()
            // Icons and textures produce short low-confidence "text"; keep real reads only.
            // Pieces of one visual line (wide word spacing) become one line.
            rows(org.quesel.core.ocr.LineMerge.merge(best.filter { it.confidence >= 0.5f && (it.text.trim().length > 2 || it.confidence >= 0.85f) })).flatten()
        }
    }

    /** Groups lines into visual rows (vertical centres overlapping), rows top-down, each row left-right. */
    fun rows(lines: List<TextLine>): List<List<TextLine>> {
        if (lines.isEmpty()) return emptyList()
        // Bounds once per line: the old comparators allocated a FloatArray per comparison.
        val keyed = lines.map { RowLine(it, it.quad.bounds()) }.sortedBy { (it.bounds[1] + it.bounds[3]) / 2 }
        val out = ArrayList<MutableList<RowLine>>()
        for (k in keyed) {
            val b = k.bounds; val c = (b[1] + b[3]) / 2; val h = b[3] - b[1]
            val row = out.lastOrNull()?.takeIf { r -> val rb = r[0].bounds; kotlin.math.abs((rb[1] + rb[3]) / 2 - c) < 0.5f * minOf(h, rb[3] - rb[1]) }
            if (row != null) row.add(k) else out.add(mutableListOf(k))
        }
        out.forEach { r -> r.sortWith(compareBy { it.bounds[0] }) }
        return out.map { r -> r.map { it.line } }
    }

    private class RowLine(val line: TextLine, val bounds: FloatArray)
}

object LangId {
    private fun code(language: String) = if (language == "iw") "he" else if (language == "in") "id" else language

    private fun hypotheses(text: String): TextLanguage? = if (!org.quesel.Prefs.textClassifier) null else runCatching {
        val tc = App.instance.getSystemService(TextClassificationManager::class.java).textClassifier
        tc.detectLanguage(TextLanguage.Request.Builder(text.take(500)).build())
    }.getOrNull()

    /** Languages by text (it cannot change): screen text, so small; cleared with the models and the history. */
    private const val NONE = ""
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>) = size > 300
    }
    fun clearCache() = synchronized(cache) { cache.clear() }

    /** On-device language identification by the platform TextClassifier (no model shipped). */
    fun detect(text: String): String? {
        if (!org.quesel.Prefs.textClassifier) return null // turned off: do not answer from the cache
        val key = text.take(500); synchronized(cache) { cache[key] }?.let { return it.ifEmpty { null } }
        val res = hypotheses(text)
        val language = if (res == null || res.localeHypothesisCount == 0) null else res.getLocale(0).let { loc ->
            if (res.getConfidenceScore(loc) < 0.3f) null else code(loc.toLocale().language)
        }
        synchronized(cache) { cache[key] = language ?: NONE }
        return language
    }

    /**
     * The likeliest of [candidates] for [text], however unsure: for text too short to identify
     * (a one-word caption) when only some languages can be translated. Falls back to the only
     * candidate written in the text's script, as Polish is the only Latin choice among pl and ru.
     */
    fun likeliest(text: String, candidates: Set<String>): String? {
        if (candidates.isEmpty()) return null
        hypotheses(text)?.let { res ->
            (0 until res.localeHypothesisCount).map { res.getLocale(it) }
                .firstOrNull { code(it.toLocale().language) in candidates && res.getConfidenceScore(it) > 0.01f }
                ?.let { return code(it.toLocale().language) }
        }
        val script = ScriptMerge.dominant(text) ?: return null
        return candidates.filter { scriptOf(it) == script }.singleOrNull()
    }

    /** The script a language is written in, for the languages the translation packs cover. */
    private fun scriptOf(lang: String): String = when (lang) {
        "ru", "uk", "be", "bg", "mk", "sr", "kk", "ky", "mn", "tg" -> "cyrillic"
        "el" -> "greek"
        "ar", "fa", "ur", "ug" -> "arabic"
        "hi", "mr", "ne" -> "devanagari"
        "ko" -> "korean"
        "ja", "zh", "zh-Hant" -> "cjk"
        "th" -> "thai"
        else -> "latin"
    }
}

object LocalMt {
    /** Packs that can run on this phone (Bergamot needs its bundled engine for this ABI). */
    private fun usable(p: Pack) = p.kind == "mt" && (p.engine != "bergamot" || BergamotModel.available)

    /**
     * Translation route: direct pair, or pivot through English; returns pack ids, or null.
     * Firefox Translations (Bergamot) packs come first in the catalogue, so they are preferred.
     */
    fun route(src: String?, tgt: String): List<String>? {
        fun has(s: String, t: String) = Models.packs.firstOrNull { usable(it) && it.src == s && it.tgt == t && Models.installed(it.id) }?.id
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
    fun needsRuntime(route: List<String>) = route.any { Models.pack(it)?.engine != "bergamot" }

    private interface Translator { fun translate(texts: List<String>): List<String> }

    private fun translator(id: String): Translator = Runtime.extra("mt:$id") {
        if (Models.pack(id)?.engine == "bergamot") {
            val m = BergamotModel(Models.dir(id))
            object : Translator, java.io.Closeable {
                override fun translate(texts: List<String>) = m.translate(texts)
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
            object : Translator { override fun translate(texts: List<String>) = texts.map { m.translate(it) } }
        }
    }

    /**
     * Recent translations (route + text), so a screen seen again translates at once. RAM only, kept
     * for the "Keep results in memory" time like online results, and cleared with the history.
     */
    private class Hit(val at: Long, val text: String)
    private val cache = object : LinkedHashMap<String, Hit>(256, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Hit>) = size > 2000
    }
    fun clearCache() = synchronized(cache) { cache.clear() }
    private fun cached(k: String): String? = cache[k]?.takeIf { System.currentTimeMillis() - it.at < Prefs.cacheMinutes * 60_000L }?.text
        ?: run { cache.remove(k); null }

    /**
     * Nothing to translate: numbers, prices, times, links, e-mail addresses, symbols. A link
     * includes a bare host with a port or path, as a browser's address bar shows it.
     */
    private val link = Regex("""\s*(https?://\S+|www\.\S+|\S+@\S+\.\S+|[\w-]+(\.[\w-]+)+(:\d+)?/\S*|[\w-]+(\.[\w-]+)+:\d+)\s*""")
    private fun asIs(t: String) = t.none { it.isLetter() } || link.matches(t)

    /**
     * Translates each text in order; [each] receives results as they finish (progressive
     * overlays). Texts are sent in small batches (one model call each), in the given order, so
     * the first lines show early and the batch still amortises the call.
     */
    fun translate(texts: List<String>, route: List<String>, each: ((Int, String) -> Unit)? = null): List<String> {
        if (needsRuntime(route) && !Models.runtimeInstalled) throw NeedsModelException(listOf(Models.RUNTIME), "The local AI engine is not downloaded")
        val key = route.joinToString(">") + "\u0000"
        val out = arrayOfNulls<String>(texts.size)
        val todo = ArrayList<Int>()
        synchronized(cache) {
            texts.forEachIndexed { i, t -> (if (asIs(t)) t else cached(key + t))?.let { out[i] = it } ?: todo.add(i) }
        }
        out.forEachIndexed { i, r -> if (r != null) each?.invoke(i, r) }
        if (todo.isEmpty()) return out.map { it!! }
        return Runtime.use {
            val ts = route.map { translator(it) }
            val targetLocale = Models.pack(route.last())?.tgt?.let { java.util.Locale.forLanguageTag(it) } ?: java.util.Locale.ROOT
            var n = 4
            var k = 0
            while (k < todo.size) {
                val part = todo.subList(k, minOf(todo.size, k + n))
                val prepared = part.map { org.quesel.core.mt.Casing.prepare(texts[it]) }
                var cur = prepared.map { it.text }
                for (t in ts) cur = t.translate(cur)
                cur = cur.mapIndexed { j, t -> prepared[j].restore(t, targetLocale) }
                val now = System.currentTimeMillis()
                if (Prefs.cacheMinutes > 0) synchronized(cache) { part.forEachIndexed { j, i -> cache[key + texts[i]] = Hit(now, cur[j]) } }
                part.forEachIndexed { j, i -> out[i] = cur[j]; each?.invoke(i, cur[j]) }
                k += part.size; n = 16 // first lines early, then bigger batches
            }
            out.map { it!! }
        }
    }
}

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
        if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "languages: main $main, " + texts.indices.joinToString { "«${texts[it].take(24)}»=${own[it]}" })
        return own.map { it ?: main } to main
    }

    /** [engine] overrides the configured translator (chosen in the overlay); no fallback then. */
    /** [source] is a fixed source language (chosen in the overlay); null identifies each text. */
    fun translate(texts: List<String>, target: String = Prefs.targetLang, engine: String? = null,
                  source: String? = null, each: ((Int, String) -> Unit)? = null): Out {
        val (langs, main) = if (source == null) languages(texts, target) else texts.map { source } to source
        if (langs.all { it == target }) return Out(texts, "none", main)
        val chain = engine?.let { listOf(it) } ?: listOf(Prefs.translateEngine, Prefs.translateFallback).filter { it != "none" }.distinct()
        var err: Exception? = null
        for (engine in chain) {
            try {
                return if (engine == "local") Out(translateLocal(texts, langs, main, target, each), "local", main)
                else Out(Engines.translateCloud(engine, texts, target, main).also { r -> if (each != null) r.forEachIndexed(each) }, engine, main)
            } catch (e: Exception) { err = e }
        }
        throw err ?: IOException("No translation engine enabled")
    }

    /** Each language group through its own route; text already in [target] stays as it is. */
    private fun translateLocal(texts: List<String>, langs: List<String?>, main: String?, target: String,
                               each: ((Int, String) -> Unit)?): List<String> {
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
            "No offline model for ${main?.let { java.util.Locale(it).displayLanguage } ?: "this language"} → ${java.util.Locale(target).displayLanguage}")
        for (lang in order) {
            // Short or similar-language text is often identified wrongly (Polish as Slovak or
            // Czech): without a model for its language, it goes the screen's main language's way.
            val route = routes[lang] ?: routes[main] ?: LocalMt.route(main, target) ?: continue
            val idx = groups.getValue(lang)
            LocalMt.translate(idx.map { texts[it] }, route) { j, t -> out[idx[j]] = t; each?.invoke(idx[j], t) }
        }
        return out
    }
}
