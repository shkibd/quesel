package org.quesel.ml

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Sha256
import java.io.File

/**
 * ONNX Runtime host: the native library loads on first use with the pinned hash checked, and
 * sessions use the app's thread and accelerator settings. [Runtime] keeps the sessions and
 * closes them after the idle time.
 */
object Ort {
    /** Whether the native library was loaded into this process. */
    @Volatile var loaded = false
        private set
    private val loadLock = Any()
    /** Serializes the cold path: two simultaneous callers must hash the 36 MB file only once. */
    private val initLock = Any()
    @Volatile private var telemetryOff = false

    private val lowRam by lazy {
        val am = App.instance.getSystemService(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        am.isLowRamDevice || mi.totalMem < 6L * 1024 * 1024 * 1024
    }

    /**
     * The environment, loading the native library on first use. Hashing the ~36 MB library is
     * disk work: only from a [Runtime.use] block, never on the UI thread. [initLock] makes a
     * simultaneous cold start hash it once; [loadLock] is never held around the hash.
     */
    fun env(): OrtEnvironment {
        if (!loaded) {
            val fresh = synchronized(initLock) { if (loaded) null else load() }
            // Outside both Ort locks: ModelStamps has its own monitor, and a loader there must
            // never wait on an Ort lock (AGENTS.md lock order).
            fresh?.let { (lib, sha) -> if (lib.exists()) ModelStamps.stamp(lib, sha) }
        }
        return OrtEnvironment.getEnvironment().also { if (!telemetryOff) { it.setTelemetry(false); telemetryOff = true } }
    }

    /**
     * Makes the library read-only, hashes it and loads it; the caller holds [initLock]. The file
     * is read-only before it is hashed and mapped: the bytes the hash covers must be the bytes
     * the linker loads, and Android 14+ refuses writable native libraries.
     */
    private fun load(): Pair<File, String> {
        val lib = Models.runtimeFile()
        val sha = Models.runtimeSha ?: throw missing()
        // chmod, hashing and the install check read the file and can take the stamp and Runtime
        // locks: do all of that before loadLock, so this lock is never held around them.
        if (!lib.setReadOnly() || lib.canWrite()) {
            if (!lib.exists()) throw missing()
            throw NeedsModelException(listOf(Models.RUNTIME), App.instance.getString(R.string.ml_runtime_writable))
        }
        val size = lib.length()
        val got = try { Sha256.of(lib) } catch (e: java.io.FileNotFoundException) { throw missing() }
        if (!got.equals(sha, true)) {
            // A corrupted or swapped library must not stay "installed": offer the download again.
            lib.setWritable(true)
            lib.delete()
            Models.invalidate()
            throw NeedsModelException(listOf(Models.RUNTIME), App.instance.getString(R.string.ml_runtime_corrupt))
        }
        var vanished = false
        synchronized(loadLock) {
            if (!loaded) {
                if (!lib.exists() || lib.length() != size || lib.canWrite()) vanished = true
                else try {
                    // The APK's JNI bridge links against the soname: loading this copy first makes the linker reuse it.
                    System.load(lib.absolutePath)
                    loaded = true
                } catch (e: UnsatisfiedLinkError) {
                    // A delete can rename the file after the check; that is a missing model,
                    // not a broken ABI. A real linker failure with the file present still crashes.
                    if (lib.exists()) throw e
                    vanished = true
                }
            }
        }
        if (vanished) {
            Models.invalidate()
            throw missing()
        }
        // These are the verified bytes: record them so the UI and the start-up check do not
        // hash an unstamped upgrade a second time.
        return lib to sha
    }

    private fun missing() = NeedsModelException(listOf(Models.RUNTIME), App.instance.getString(R.string.ml_runtime_not_downloaded))

    /** One session for [file], with the app's optimisation, thread and accelerator settings. */
    fun create(file: File): OrtSession {
        val env = env()
        val opts = OrtSession.SessionOptions()
        try {
            opts.apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT)
                val t = Runtime.threads()
                setIntraOpNumThreads(t)
                setInterOpNumThreads(1)
                // Shapes change on every call: cached memory patterns only cost RAM.
                setMemoryPatternOptimization(false)
                addConfigEntry("session.use_device_allocator_for_initializers", "1")
                addConfigEntry("session.disable_prepacking", "1")
                // Elsewhere the arena saves ~35 % translation latency for ~130 MB; spend that only with RAM to spare.
                if (lowRam) setCPUArenaAllocator(false)
                when (Prefs.accel) { // optional providers: a phone that cannot add one keeps CPU inference
                    org.quesel.core.settings.Accel.XNNPACK -> try {
                        addXnnpack(mapOf("intra_op_num_threads" to t.toString()))
                        setIntraOpNumThreads(1)
                    } catch (e: Exception) {
                        if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "XNNPACK unavailable: ${e.message}")
                    }
                    org.quesel.core.settings.Accel.NNAPI -> try { addNnapi() } catch (e: Exception) {
                        if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "NNAPI unavailable: ${e.message}")
                    }
                    org.quesel.core.settings.Accel.CPU -> Unit
                }
            }
            return env.createSession(file.path, opts)
        } finally {
            opts.close() // createSession copies what it needs; a failed load must not leak it
        }
    }
}
