package org.quesel.ml

import android.os.Looper
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.R
import org.quesel.atNormalPriority
import org.quesel.runSafely
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.LineMerge
import org.quesel.core.ocr.Ncnn
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.ReadFilter
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.TextLine
import org.quesel.core.queselocr.QueselOcrBridge
import org.quesel.core.queselocr.QueselOcrEngine
import org.quesel.core.queselocr.QueselOcrManifest
import org.quesel.core.queselocr.QueselOcrManifestEntry
import org.quesel.core.queselocr.QueselOcrPart
import org.quesel.core.queselocr.QueselOcrStageTimes
import org.quesel.core.settings.OcrSpeed

/**
 * The Quesel OCR engine behind [LocalOcr]: one engine for the current profile, created, reinitialised
 * and closed only on worker threads, and serialised with the other calls through [lock]. The
 * model root is `<noBackupFilesDir>/models/quesel-ocr` with models/, profiles/ and MANIFEST.tsv as
 * exported; profiles stay with the models so a model drop is one unit.
 */
object QueselOcr {
    /** Directory under the app's models root; [Models.prune] keeps it. */
    const val MODEL_DIR = "quesel-ocr"

    /** Longest side handed to the engine without downscaling: a 1440x3200 screenshot whole. */
    private const val MIN_INPUT_SIDE = 4096

    private class ManifestSnapshot(val length: Long, val modified: Long, val entries: List<QueselOcrManifestEntry>?)

    private val lock = ReentrantLock()
    private var engine: QueselOcrEngine? = null
    private var engineProfile: String? = null
    private var engineGeneration = -1L
    private var engineProfileStamp = ""
    private var engineHadMissing = false
    private val generation = AtomicLong(0)
    @Volatile private var loaded = false
    @Volatile private var manifestCache: ManifestSnapshot? = null
    @Volatile private var lastMissingModels: List<String> = emptyList()
    @Volatile var lastStages: QueselOcrStageTimes? = null
        private set

    val modelRoot: File get() = File(App.instance.noBackupFilesDir, "models/$MODEL_DIR")

    /** Optional readers absent from the last successful read (the engine's missing_models). */
    val lastMissing: List<String> get() = lastMissingModels

    /** Engines in memory, for the settings header's loaded-model count. */
    val loadedCount: Int get() = if (loaded) 1 else 0

    /**
     * Quesel OCR has no catalogue packs: the whole model folder is one downloadable item ([MODEL_DIR]).
     */
    fun packs(enabled: Set<Script>, speed: OcrSpeed): List<String> = listOf(MODEL_DIR)

    /** Required model directories and the profile file that are absent or not installed. */
    fun missing(speed: OcrSpeed): List<String> {
        val root = modelRoot
        val entries = manifestEntries()
        val profile = QueselOcrBridge.profilePath(speed)
        if (entries == null) return QueselOcrBridge.REQUIRED_MODEL_DIRS + profile
        return QueselOcrManifest.missing(root, entries, profile, QueselOcrBridge.REQUIRED_MODEL_DIRS) { f, sha ->
            ModelStamps.current(f, sha)
        }
    }

    private fun manifestEntries(): List<QueselOcrManifestEntry>? {
        val file = File(modelRoot, "MANIFEST.tsv")
        if (!file.isFile) return null
        val length = file.length()
        val modified = file.lastModified()
        manifestCache?.takeIf { it.length == length && it.modified == modified }?.let { return it.entries }
        val parsed = runSafely { QueselOcrManifest.parse(file.readText()) }.getOrNull()
        manifestCache = ManifestSnapshot(length, modified, parsed)
        return parsed
    }

    /** The model folder or its manifest changed (import, removal): next engine use reloads. */
    fun onModelsChanged() {
        generation.incrementAndGet()
        manifestCache = null
        lastMissingModels = emptyList()
    }

    /** Called from [LocalOcr.warm]: opens the engine on the background pool, never on the main thread. */
    fun warm() {
        App.bg.execute {
            runSafely {
                requireWorker()
                if (!LocalOcr.ready) return@runSafely
                Runtime.use {
                    locked { ensureLocked(Prefs.ocrSpeed) }
                }
            }
        }
    }

    /**
     * Reads [img] and returns quads in its coordinates, as Classic does. The caller's [maxSide]
     * is raised to [MIN_INPUT_SIDE]: the engine resizes for detection itself (the profiles' short
     * side), and its readers crop from the image it is given, so a 1280 px screenshot would lose
     * the detail small text needs. Only a larger image is downscaled, to bound native memory.
     * [purge] is ignored per run: the engine keeps its buffer pool for the overlay session and
     * [trimNow]/[trimAsync] shrink it when the session's reads are finished.
     */
    fun run(
        img: ArgbImage,
        maxSide: Int = 1280,
        skip: ((Quad) -> Boolean)? = null,
        cancelled: () -> Boolean = { false },
        counts: LocalOcr.Counts? = null,
        purge: Boolean = true,
    ): List<TextLine> {
        requireWorker()
        if (cancelled()) return emptyList()
        if (!LocalOcr.ready) throw NeedsModelException(LocalOcr.missing(), App.instance.getString(R.string.ml_ocr_needs_download))
        return Runtime.use {
            locked {
                if (cancelled()) return@locked emptyList()
                val speed = Prefs.ocrSpeed
                val active = ensureLocked(speed)
                val scaled = QueselOcrBridge.scaled(img.width, img.height, maxOf(maxSide, MIN_INPUT_SIDE))
                val input = QueselOcrBridge.scaleImage(img, scaled)
                if (cancelled()) return@locked emptyList()
                val raw = try {
                    atNormalPriority { active.run(input, cancelled) }
                } catch (e: IOException) {
                    val missing = missing(speed)
                    if (missing.isNotEmpty()) throw NeedsModelException(LocalOcr.missing(), App.instance.getString(R.string.ml_ocr_needs_download))
                    throw e
                }
                if (raw == null || cancelled()) return@locked emptyList()
                val converted = QueselOcrBridge.convert(raw, scaled, skip)
                val missing = normalizeMissing(raw.missingModels)
                lastStages = raw.stages
                lastMissingModels = missing
                engineHadMissing = missing.isNotEmpty()
                val unread = converted.count { line ->
                    val b = line.quad.bounds()
                    (b[2] - b[0]) > 3 * (b[3] - b[1]) && (b[3] - b[1]) > 14 &&
                        line.text.count { it.isLetterOrDigit() } < 2
                }
                counts?.put(unread, converted.size)
                counts?.missingParts = QueselOcrPart.needed(missing, raw.lines.map { it.confidence }).map(QueselOcrDownload::id)
                val s = raw.stages
                val detMs = (s.decodeMs + s.detPreMs + s.detInferMs + s.detPostMs).toLong()
                val readMs = (s.cropMs + s.clsMs + s.loadMs + s.recMs).toLong()
                LocalOcr.lastRun = LocalOcr.RunStats(
                    detMs, readMs, s.totalMs.toLong(), 0, 0,
                    listOf("quesel-ocr:${QueselOcrBridge.profileFor(speed)}"), false,
                )
                if (BuildConfig.DEBUG) {
                    android.util.Log.d("Quesel", "Quesel OCR ${img.width}x${img.height} profile ${QueselOcrBridge.profileFor(speed)}: " +
                        "${converted.size} lines, total $detMs/$readMs/${s.totalMs.toLong()} ms, missing $missing, " +
                        "confidence ${raw.lines.joinToString(" ") { "%.2f".format(it.confidence) }}")
                }
                // Same post-processing as Classic so callers see the same line contract; the
                // engine profiles already filter low-confidence lines, ReadFilter is harmless
                // there and keeps the shared seam's behaviour identical.
                val kept = converted.filter { ReadFilter.keep(it.text, it.confidence) }
                LocalOcr.rows(LineMerge.merge(kept)).flatten()
            }
        }
    }

    /** Closes the engine, from a worker thread; a call on the main thread is queued to the background pool. */
    fun unload() {
        if (isMainThread()) {
            App.bg.execute { closeWorker() }
        } else {
            closeWorker()
        }
    }

    private fun closeWorker() {
        requireWorker()
        runSafely { if (locked { closeLocked() }) Ncnn.purge() }.onFailure {
            if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "Quesel OCR close failed: ${it.message}")
        }
    }

    /** Frees the engine's cached buffers after a session; waits for a run in flight on a worker. */
    fun trimNow() {
        requireWorker()
        runSafely { locked { engine?.trim() } }.onFailure {
            if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "Quesel OCR trim failed: ${it.message}")
        }
    }

    /** Queues [trimNow] onto the background pool; safe from the main thread. */
    fun trimAsync() {
        App.bg.execute { trimNow() }
    }

    private fun ensureLocked(speed: OcrSpeed): QueselOcrEngine {
        val profileName = QueselOcrBridge.profileFor(speed)
        val root = modelRoot
        val profileFile = File(root, "profiles/$profileName.txt")
        val modelsDir = File(root, "models")
        val profileStamp = profileStamp(profileFile)
        val gen = generation.get()

        if (engine != null && engineProfile != profileName) closeLocked()
        val existing = engine
        if (existing != null) {
            if (engineGeneration != gen) {
                if (engineProfileStamp == profileStamp && engineHadMissing) {
                    try {
                        existing.reinit()
                    } catch (e: IOException) {
                        closeLocked()
                        val missing = missing(speed)
                        if (missing.isNotEmpty()) throw NeedsModelException(LocalOcr.missing(), App.instance.getString(R.string.ml_ocr_needs_download))
                        throw e
                    }
                    engineGeneration = gen
                    engineProfileStamp = profileStamp
                    engineHadMissing = false
                    lastMissingModels = emptyList()
                    lastStages = null
                } else {
                    // Profile file or model set changed: close the old engine before the new one.
                    closeLocked()
                }
            }
        }
        engine?.let { return it }
        val opened = try {
            atNormalPriority { QueselOcrEngine.open(profileFile, modelsDir) }
        } catch (e: UnsatisfiedLinkError) {
            // A missing or broken libquesel_ocr.so is an engine that cannot run, not a crash.
            throw IOException("Quesel OCR native library unavailable", e)
        } catch (e: IOException) {
            val missing = missing(speed)
            if (missing.isNotEmpty()) throw NeedsModelException(LocalOcr.missing(), App.instance.getString(R.string.ml_ocr_needs_download))
            throw e
        }
        engine = opened
        engineProfile = profileName
        engineGeneration = gen
        engineProfileStamp = profileStamp
        engineHadMissing = false
        loaded = true
        lastMissingModels = emptyList()
        lastStages = null
        return opened
    }

    /** Whether there was an engine to close. */
    private fun closeLocked(): Boolean {
        val current = engine
        engine = null
        engineProfile = null
        engineGeneration = -1L
        engineProfileStamp = ""
        engineHadMissing = false
        loaded = false
        current?.close()
        return current != null
    }

    private fun profileStamp(file: File): String =
        if (file.isFile) "${file.length()}:${file.lastModified()}" else "missing"

    private fun normalizeMissing(paths: List<String>): List<String> = paths.map { raw ->
        val p = raw.replace('\\', '/').trimEnd('/')
        when {
            p.startsWith("models/") -> p.removePrefix("models/")
            p.contains("/models/") -> p.substringAfterLast("/models/")
            else -> p
        }
    }

    private fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    private fun requireWorker() {
        check(!isMainThread()) { "Quesel OCR engine work must run off the main thread" }
    }

    private inline fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
