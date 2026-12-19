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
import org.quesel.runSafely
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.LineMerge
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.ReadFilter
import org.quesel.core.ocr.Script
import org.quesel.core.ocr.TextLine
import org.quesel.core.ocr6t.Ocr6tBridge
import org.quesel.core.ocr6t.Ocr6tEngine
import org.quesel.core.ocr6t.Ocr6tManifest
import org.quesel.core.ocr6t.Ocr6tManifestEntry
import org.quesel.core.ocr6t.Ocr6tStageTimes
import org.quesel.core.settings.OcrSpeed

/**
 * The ocr6t engine behind [LocalOcr]: one engine for the current profile, created, reinitialised
 * and closed only on worker threads, and serialised with the other calls through [lock]. The
 * model root is `<noBackupFilesDir>/models/ocr6t` with models/, profiles/ and MANIFEST.tsv as
 * exported; profiles stay with the models so a model drop is one unit.
 */
object Ocr6tOcr {
    /** Directory under the app's models root; [Models.prune] keeps it. */
    const val MODEL_DIR = "ocr6t"

    /** Longest side handed to the engine without downscaling: a 1440x3200 screenshot whole. */
    private const val MIN_INPUT_SIDE = 4096

    private class ManifestSnapshot(val length: Long, val modified: Long, val entries: List<Ocr6tManifestEntry>?)

    private val lock = ReentrantLock()
    private var engine: Ocr6tEngine? = null
    private var engineProfile: String? = null
    private var engineGeneration = -1L
    private var engineProfileStamp = ""
    private var engineHadMissing = false
    private val generation = AtomicLong(0)
    @Volatile private var loaded = false
    @Volatile private var manifestCache: ManifestSnapshot? = null
    @Volatile private var lastMissingModels: List<String> = emptyList()
    @Volatile var lastStages: Ocr6tStageTimes? = null
        private set

    val modelRoot: File get() = File(App.instance.noBackupFilesDir, "models/$MODEL_DIR")

    /** Optional readers absent from the last successful read (the engine's missing_models). */
    val lastMissing: List<String> get() = lastMissingModels

    /** Engines in memory, for the settings header's loaded-model count. */
    val loadedCount: Int get() = if (loaded) 1 else 0

    /**
     * ocr6t has no catalogue packs: the whole model folder is one downloadable item ([MODEL_DIR])
     * when a download source is configured, and nothing is offered otherwise.
     */
    fun packs(enabled: Set<Script>, speed: OcrSpeed): List<String> =
        if (Ocr6tDownload.enabled) listOf(MODEL_DIR) else emptyList()

    /** Required model directories and the profile file that are absent or not installed. */
    fun missing(speed: OcrSpeed): List<String> {
        val root = modelRoot
        val entries = manifestEntries()
        val profile = Ocr6tBridge.profilePath(speed)
        if (entries == null) return Ocr6tBridge.REQUIRED_MODEL_DIRS + profile
        return Ocr6tManifest.missing(root, entries, profile, Ocr6tBridge.REQUIRED_MODEL_DIRS) { f, sha ->
            ModelStamps.current(f, sha)
        }
    }

    private fun manifestEntries(): List<Ocr6tManifestEntry>? {
        val file = File(modelRoot, "MANIFEST.tsv")
        if (!file.isFile) return null
        val length = file.length()
        val modified = file.lastModified()
        manifestCache?.takeIf { it.length == length && it.modified == modified }?.let { return it.entries }
        val parsed = runSafely { Ocr6tManifest.parse(file.readText()) }.getOrNull()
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
                val scaled = Ocr6tBridge.scaled(img.width, img.height, maxOf(maxSide, MIN_INPUT_SIDE))
                val input = Ocr6tBridge.scaleImage(img, scaled)
                if (cancelled()) return@locked emptyList()
                val raw = try {
                    active.run(input)
                } catch (e: IOException) {
                    val missing = missing(speed)
                    if (missing.isNotEmpty()) throw NeedsModelException(LocalOcr.missing(), App.instance.getString(R.string.ml_ocr_needs_download))
                    throw e
                }
                if (cancelled()) return@locked emptyList()
                val converted = Ocr6tBridge.convert(raw, scaled, skip)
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
                val s = raw.stages
                val detMs = (s.decodeMs + s.detPreMs + s.detInferMs + s.detPostMs).toLong()
                val readMs = (s.cropMs + s.clsMs + s.loadMs + s.recMs).toLong()
                LocalOcr.lastRun = LocalOcr.RunStats(
                    detMs, readMs, s.totalMs.toLong(), 0, 0,
                    listOf("ocr6t:${Ocr6tBridge.profileFor(speed)}"), false,
                )
                if (BuildConfig.DEBUG) {
                    android.util.Log.d("Quesel", "ocr6t ${img.width}x${img.height} profile ${Ocr6tBridge.profileFor(speed)}: " +
                        "${converted.size} lines, total $detMs/$readMs/${s.totalMs.toLong()} ms")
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
        runSafely { locked { closeLocked() } }.onFailure {
            if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "ocr6t close failed: ${it.message}")
        }
    }

    /** Frees the engine's cached buffers after a session; waits for a run in flight on a worker. */
    fun trimNow() {
        requireWorker()
        runSafely { locked { engine?.trim() } }.onFailure {
            if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "ocr6t trim failed: ${it.message}")
        }
    }

    /** Queues [trimNow] onto the background pool; safe from the main thread. */
    fun trimAsync() {
        App.bg.execute { trimNow() }
    }

    private fun ensureLocked(speed: OcrSpeed): Ocr6tEngine {
        val profileName = Ocr6tBridge.profileFor(speed)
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
            Ocr6tEngine.open(profileFile, modelsDir)
        } catch (e: UnsatisfiedLinkError) {
            // A missing or broken libquesel_ocr6t.so is an engine that cannot run, not a crash.
            throw IOException("ocr6t native library unavailable", e)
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

    private fun closeLocked() {
        val current = engine
        engine = null
        engineProfile = null
        engineGeneration = -1L
        engineProfileStamp = ""
        engineHadMissing = false
        loaded = false
        if (current != null) current.close()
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
        check(!isMainThread()) { "ocr6t engine work must run off the main thread" }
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
