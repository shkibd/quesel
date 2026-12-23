package org.quesel.ml

import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.runSafely
import org.quesel.core.settings.OcrEngine
import org.quesel.core.settings.OcrSpeed
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.DetPost
import org.quesel.core.ocr.LineMerge
import org.quesel.core.ocr.Ncnn
import org.quesel.core.ocr.NcnnNet
import org.quesel.core.ocr.ReadFilter
import org.quesel.core.ocr.PaddleDetector
import org.quesel.core.ocr.PaddleDict
import org.quesel.core.ocr.PaddleRecognizer
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.ScriptMerge
import org.quesel.core.ocr.ScriptReadGate
import org.quesel.core.ocr.TextLine

/** On-device text recognition: PP-OCR detection, one recognizer per enabled script, line merging. */
object LocalOcr {
    /** The PP-OCRv6 recognizer this speed mode uses, or null for Balanced (PP-OCRv5 scripts). */
    private fun v6RecPack(speed: OcrSpeed) = when (speed) {
        OcrSpeed.FAST -> "ocr-rec-v6-tiny"
        OcrSpeed.ACCURATE -> "ocr-rec-v6-small"
        OcrSpeed.BALANCED -> null
    }

    /** The text detector the current speed mode uses. */
    val detector get() = detPack(Prefs.ocrSpeed)
    private fun detPack(speed: OcrSpeed) = if (speed == OcrSpeed.FAST) "ocr-det-v6-tiny" else "ocr-det"

    /**
     * PP-OCRv6 reads Latin and Chinese; the v5 Latin and CJK packs would only repeat its work,
     * so they step aside. Every other enabled script keeps its own v5 recognizer: v6 returns
     * blanks for Cyrillic, Greek, Korean and the rest, and [ScriptMerge] then prefers the v5 line.
     */
    private fun scriptPacks(speed: OcrSpeed, enabled: Set<Script>): List<Pack> {
        val v6 = v6RecPack(speed) != null
        return Models.recognizers.filter { p ->
            p.script in enabled && (!v6 || (p.script != Script.LATIN && p.script != Script.CJK))
        }
    }

    /** One recognizer with the dictionary its pack ships (v5 YAML or v6 ppocr_keys text). */
    private fun recognizer(p: Pack): PaddleRecognizer {
        val dict = Runtime.extra("dict:${p.id}") {
            val text = Models.file(p.id, "rec.txt")
            if (text.exists()) PaddleDict.parseTxt(text.readText())
            else PaddleDict.parseYaml(Models.file(p.id, "rec.yml").readText())
        }
        return PaddleRecognizer(NcnnLat.load(p.id, "rec.param", Models.file(p.id, "rec.bin"), 1), dict)
    }

    /**
     * Pack ids worth offering: the detector, the speed mode's recognizer and every enabled
     * script pack. The settings header and the download prompt use this list as a hint; the
     * OCR gate is [required], so a selected-but-missing script never blocks the installed ones.
     */
    fun missing(): List<String> =
        if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) {
            if (QueselOcr.missing(Prefs.ocrSpeed).isEmpty()) emptyList()
            else QueselOcr.packs(Prefs.ocrScriptSet, Prefs.ocrSpeed)
        } else packs(Prefs.ocrScriptSet).filter { !Models.installed(it) }

    /**
     * Every pack OCR uses with [enabled] at the current speed, installed or not: the detector,
     * the speed mode's recognizer and the script packs. Reads only the catalogue. Quesel OCR has its
     * own model folder and offers one download when the build provides a source.
     */
    fun packs(enabled: Set<Script>, speed: OcrSpeed = Prefs.ocrSpeed): List<String> {
        if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) return QueselOcr.packs(enabled, speed)
        return buildList {
            add(detPack(speed))
            val v6 = v6RecPack(speed)
            if (v6 != null) add(v6)
            val scripts = scriptPacks(speed, enabled)
            for (p in scripts) add(p.id)
            // No script selected: OCR falls back to Latin, so that pack must be there too.
            if (v6 == null && scripts.isEmpty()) add("ocr-latin")
        }
    }
    private fun missing(speed: OcrSpeed, enabled: Set<Script>) = packs(enabled, speed).filter { !Models.installed(it) }

    /**
     * The minimal set OCR needs to run at all: the detector and one usable recognizer. A
     * selected script whose pack is missing is only a hint; the installed scripts still read.
     */
    private fun required(speed: OcrSpeed, enabled: Set<Script>): List<String> = buildList {
        val det = detPack(speed)
        if (!Models.installed(det)) add(det)
        val v6 = v6RecPack(speed)
        if (v6 != null) {
            if (!Models.installed(v6)) add(v6)
        } else {
            val scripts = scriptPacks(speed, enabled)
            // engines() falls back to the Latin pack when no enabled script is installed.
            if (scripts.none { Models.installed(it.id) } && !Models.installed("ocr-latin"))
                add(scripts.firstOrNull()?.id ?: "ocr-latin")
        }
    }

    /**
     * [required] hits the filesystem (a stat and a stamp read per model file), so the answer is
     * cached as one immutable key/value snapshot: it changes only with the OCR settings or when
     * a model is installed or removed. The slow check runs outside the lock so a UI caller only
     * ever waits for a reference swap, never for model hashing.
     */
    private class Ready(val key: Int, val value: Boolean)
    private val readyLock = Any()
    private var readyGeneration = 0
    @Volatile private var readyCache: Ready? = null
    val ready get(): Boolean {
        val engine = Prefs.ocrEngine
        val speed = Prefs.ocrSpeed
        val enabled = if (engine == OcrEngine.QUESEL_OCR) emptySet() else Prefs.ocrScriptSet
        // An Int key: the engine, the speed ordinal and (for Classic) a bitmask of the enabled
        // scripts. Script has 8 values, so the mask is 8 bits.
        val key = ((engine.ordinal * OcrSpeed.entries.size + speed.ordinal) shl 8) or
            scriptMask(enabled)
        readyCache?.takeIf { it.key == key }?.let { return it.value }
        val generation = synchronized(readyLock) { readyGeneration }
        val value = if (engine == OcrEngine.QUESEL_OCR) QueselOcr.missing(speed).isEmpty()
            else required(speed, enabled).isEmpty()
        return synchronized(readyLock) {
            readyCache?.takeIf { it.key == key }?.let { return it.value }
            // A model change during the check wins; its invalidation schedules a fresh check.
            if (generation == readyGeneration) readyCache = Ready(key, value)
            value
        }
    }

    private fun scriptMask(enabled: Set<Script>): Int {
        var mask = 0
        for (script in enabled) mask = mask or (1 shl script.ordinal)
        return mask
    }

    /** Forgets the cached [ready] answer (models changed on disk) and rebuilds it off the UI thread. */
    fun invalidate() {
        synchronized(readyLock) { readyGeneration++; readyCache = null }
        App.bg.execute { ready }
    }

    /**
     * One run's diagnostics: boxes that looked like text but read as (almost) nothing, and all
     * boxes. The caller passes its own object, so overlapping runs (a pre-read and a selection)
     * never report each other's numbers.
     */
    class Counts {
        var unread = 0
            private set
        var readable = 0
            private set
        val mostlyUnreadable get() = unread >= 3 && unread * 4 >= readable

        internal fun put(unread: Int, readable: Int) {
            this.unread = unread
            this.readable = readable
        }

        /** Adds one tile's counts: [TallOcr] sums the tiles of a long page into one run. */
        internal fun add(other: Counts) {
            unread += other.unread
            readable += other.readable
        }
    }

    /** Timings and reader calls of the last [run], for debug acceptance tests. */
    class RunStats(val detMs: Long, val readMs: Long, val totalMs: Long, val latinCalls: Int, val cyrillicCalls: Int,
                   val readers: List<String> = emptyList(), val gated: Boolean = false)
    @Volatile var lastRun: RunStats? = null
        internal set

    /**
     * Detection and one recognizer per enabled script (ncnn networks are cached by [Runtime]).
     * The recognizers, and with them their tensors, are made per run on purpose: kept per thread
     * they held 15-30 MB through the idle window and measured no faster.
     */
    class Engines(val detector: PaddleDetector, val recognizers: List<Pair<Script, PaddleRecognizer>>)

    private fun engines(): Engines = engines(Prefs.ocrSpeed, Prefs.ocrScriptSet)

    private fun engines(speed: OcrSpeed, enabled: Set<Script>): Engines {
        val detId = detPack(speed)
        val det = NcnnLat.load(detId, "det.param", Models.file(detId, "det.bin"), Runtime.threads(), recognizer = false)
        val post = if (detId.startsWith("ocr-det-v6")) DetPost.V6 else DetPost.V5
        val out = ArrayList<Pair<Script, PaddleRecognizer>>()
        val v6 = v6RecPack(speed)?.let { Models.pack(it) }?.takeIf { Models.installed(it.id) }
        // Tagged Latin: it stands in for the Latin script pack. ScriptMerge still looks at the
        // text itself, so its Chinese reading is scored as CJK.
        if (v6 != null) out += Script.LATIN to recognizer(v6)
        for (p in scriptPacks(speed, enabled)) {
            if (Models.installed(p.id)) out += (p.script ?: Script.LATIN) to recognizer(p)
        }
        // No script enabled (or none installed yet): read with Latin rather than nothing.
        if (out.isEmpty()) Models.pack("ocr-latin")?.takeIf { Models.installed(it.id) }?.let { out += Script.LATIN to recognizer(it) }
        return Engines(PaddleDetector(det, post), out)
    }

    /**
     * Loads the models ahead of use (called when the edge hold starts), so the first reading
     * after opening does not pay for loading them. No-op when they are already loaded.
     */
    fun warm() {
        Outlines.warm()
        if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) { QueselOcr.warm(); return }
        if (!ready) return
        // A file can be removed between the check and the load; that is the same "download
        // needed" case the next run reports, so a failed warm-up is not user-visible.
        App.bg.execute { runSafely { Runtime.use { engines(Prefs.ocrSpeed, Prefs.ocrScriptSet) } } }
    }

    /** Reads [quads] with [r]'s networks, spread over [Runtime.threads] workers. */
    internal fun recognize(r: PaddleRecognizer, img: ArgbImage, quads: List<Quad>,
                           cancelled: () -> Boolean = { false }): List<TextLine> =
        ReadPool.read(r, img, quads, DebugOptions.workers ?: Runtime.threads(), DebugOptions.powersave, cancelled)

    /** The engines for a debug sweep. */
    internal fun enginesForBench() = engines()

    /**
     * Detects + recognizes text. Lines from every enabled, installed script model are scored and
     * the most confident reading per line wins (multi-script screens work without a language pick).
     * Coordinates are in [img] pixels.
     *
     * [skip]: boxes not worth reading, e.g. where the app's own text already is (checked after
     * detection, so a late answer still helps). [counts]: this run's diagnostics, if the caller
     * wants them. [purge]: hand the native pages freed by this run back to the system; Live
     * Translate turns it off per frame and purges once when it stops.
     */
    fun run(img: ArgbImage, maxSide: Int = 1280, skip: ((Quad) -> Boolean)? = null,
            cancelled: () -> Boolean = { false }, counts: Counts? = null, purge: Boolean = true): List<TextLine> {
        if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) return QueselOcr.run(img, maxSide, skip, cancelled, counts, purge)
        if (cancelled()) return emptyList()
        val speed = Prefs.ocrSpeed
        val enabled = Prefs.ocrScriptSet
        if (required(speed, enabled).isNotEmpty())
            throw NeedsModelException(missing(speed, enabled), App.instance.getString(R.string.ml_ocr_needs_download))
        // The user waits for this, but sub-tasks such as a pre-read or Live Translate run it on a
        // background-priority thread. The priority is advisory: a ROM that refuses the change
        // still reads correctly.
        val tid = android.os.Process.myTid(); val priority = android.os.Process.getThreadPriority(tid)
        if (priority > 0) runSafely { android.os.Process.setThreadPriority(0) }
        try { return runAtPriority(img, maxSide, skip, cancelled, speed, enabled, counts, purge) } finally { if (priority > 0) runSafely { android.os.Process.setThreadPriority(priority) } }
    }

    private fun runAtPriority(img: ArgbImage, maxSide: Int, skip: ((Quad) -> Boolean)?,
                              cancelled: () -> Boolean, speed: OcrSpeed, enabled: Set<Script>, counts: Counts?,
                              purge: Boolean): List<TextLine> {
        return Runtime.use {
            // The pack can disappear between the gate and loading (removed in Settings while
            // Live Translation runs): report a download, not an unreadable model.
            val engines = try { engines(speed, enabled) } catch (e: java.io.IOException) {
                val m = missing(speed, enabled)
                if (m.isNotEmpty()) throw NeedsModelException(m, App.instance.getString(R.string.ml_ocr_needs_download))
                throw e
            }
            val recs = engines.recognizers
            if (recs.isEmpty()) throw NeedsModelException(missing(speed, enabled), App.instance.getString(R.string.ml_ocr_needs_download))
            if (cancelled()) return@use emptyList()
            val t0 = android.os.SystemClock.elapsedRealtime()
            // No purge between detection and recognition: the pages the detector freed are the
            // right size for the recognizer's tensors, so it reuses them. [purge] returns them
            // after the recognition; the idle purge in Runtime is the last resort.
            val found = engines.detector.detect(img, maxSide)
            if (cancelled()) return@use emptyList()
            val quads = if (skip == null) found else found.filterNot(skip)
            val t1 = android.os.SystemClock.elapsedRealtime()
            if (quads.isEmpty()) {
                if (!cancelled()) {
                    // A blank screen must not keep the previous screen's unreadable-text hint.
                    counts?.put(0, 0)
                    lastRun = RunStats(t1 - t0, 0, t1 - t0, 0, 0)
                }
                return@use emptyList()
            }
            // Balanced, Latin + Cyrillic, full screen (1600) or selection (1280), both measured: the
            // gate skips a reader on boxes where its reading cannot win ScriptMerge.
            val latin = recs.firstOrNull { it.first == Script.LATIN }?.second
            val cyrillic = recs.firstOrNull { it.first == Script.CYRILLIC }?.second
            val gated = if (v6RecPack(speed) == null && (maxSide == 1600 || maxSide == 1280) && recs.size == 2 && latin != null && cyrillic != null)
                ScriptReadGate.read(quads) { cyr, boxes ->
                    if (boxes.isEmpty() || cancelled()) emptyList() else recognize(if (cyr) cyrillic else latin, img, boxes, cancelled)
                }
            else null
            val best = if (gated != null) ScriptMerge.merge(listOf(Script.LATIN to gated.latin, Script.CYRILLIC to gated.cyrillic))
            else {
                val per = ArrayList<Pair<Script, List<TextLine>>>(recs.size)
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
                gated?.cyrillicCalls ?: if (cyrillic != null) quads.size else 0, recs.map { it.first.id }, gated != null)
            if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "ocr ${img.width}x${img.height}: det ${t1 - t0} ms, rec ${quads.size}/${found.size} boxes x ${recs.size} ${t2 - t1} ms" +
                (gated?.let { " · gate calls lat ${it.latinCalls} cyr ${it.cyrillicCalls}" } ?: "") +
                " · det net ${(engines.detector.net as? NcnnNet)?.stats()} · rec net ${recs.joinToString { (it.second.net as? NcnnNet)?.stats() ?: "" }}" +
                " · pool ${ReadTiming.reads.getAndSet(0)} reads, wall ${ReadTiming.wallNanos.getAndSet(0) / 1_000_000} ms, busy ${ReadTiming.busyNanos.getAndSet(0) / 1_000_000} ms" +
                " · prep ${PaddleRecognizer.prepNanos.getAndSet(0) / 1_000_000} ms, decode ${PaddleRecognizer.decodeNanos.getAndSet(0) / 1_000_000} ms")
            // Text-shaped boxes that no enabled model could read: usually a script whose pack is off.
            val unread = best.count { l -> val b = l.quad.bounds(); (b[2] - b[0]) > 3 * (b[3] - b[1]) && (b[3] - b[1]) > 14 &&
                l.text.count { it.isLetterOrDigit() } < 2 }
            counts?.put(unread, best.size)
            if (purge) Ncnn.purge()
            // Icons and textures produce short or ring-shaped low-confidence "text"; keep real
            // reads only. Pieces of one visual line (wide word spacing) become one line.
            rows(LineMerge.merge(best.filter { ReadFilter.keep(it.text, it.confidence) })).flatten()
        }
    }

    /** Groups lines into visual rows (vertical centres overlapping), rows top-down, each row left-right. */
    fun rows(lines: List<TextLine>): List<List<TextLine>> {
        if (lines.isEmpty()) return emptyList()
        // Bounds once per line: the old comparators allocated a FloatArray per comparison.
        val keyed = lines.mapTo(ArrayList(lines.size)) { RowLine(it, it.quad.bounds()) }
        keyed.sortBy { it.center }
        val out = ArrayList<MutableList<RowLine>>()
        for (k in keyed) {
            val row = out.lastOrNull()?.takeIf { r ->
                val first = r.first()
                kotlin.math.abs(first.center - k.center) < 0.5f * minOf(k.height, first.height)
            }
            if (row != null) row.add(k) else out.add(mutableListOf(k))
        }
        out.forEach { r -> r.sortBy { it.left } }
        return out.map { r -> r.map { it.line } }
    }

    private class RowLine(val line: TextLine, bounds: FloatArray) {
        val left = bounds[0]
        val center = (bounds[1] + bounds[3]) / 2
        val height = bounds[3] - bounds[1]
    }
}
