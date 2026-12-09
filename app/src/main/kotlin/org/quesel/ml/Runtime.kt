package org.quesel.ml

import org.quesel.core.ocr.Ncnn
import org.quesel.core.ocr.NcnnNet

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.quesel.App
import org.quesel.Prefs
import java.io.File
import java.io.IOException

class NeedsModelException(val packIds: List<String>, msg: String) : IOException(msg)

/**
 * ONNX Runtime host: loads the on-demand native engine once, keeps sessions only while they are
 * being used and closes them after the configured idle time (RAM goes back to ~baseline).
 */
object Runtime {
    @Volatile private var loaded = false
    private val sessions = HashMap<String, OrtSession>()
    private val extras = HashMap<String, Any>()
    private val nets = HashMap<String, NcnnNet>()

    /** Inference threads: the setting, or half the cores (2-4). */
    fun threads() = Prefs.threads.takeIf { it > 0 } ?: (java.lang.Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

    /**
     * A cached ncnn network; re-arms the idle timer. On the CPU with [threads] threads (the
     * recognizer runs one single-threaded network call per worker, several lines at once).
     * [recognizer]: a recognition network, whose threads Bench can override; the detector always
     * gets [threads].
     */
    @Synchronized
    fun ncnn(param: File, bin: File, threads: Int, recognizer: Boolean = true): NcnnNet {
        touch()
        nets[param.path]?.let { return it }
        val t = if (recognizer) recThreadsOverride ?: threads else threads
        return NcnnNet(param, bin, t).also { nets[param.path] = it }
    }
    @Volatile var recThreadsOverride: Int? = null
    // Closing the networks (a translation model is ~250 MB) is slow: never on the UI thread.
    private val unload = Runnable { App.bg.execute { unloadAll() } }

    val available get() = loaded || Models.runtimeInstalled

    @Synchronized
    fun env(): OrtEnvironment {
        if (!loaded) {
            val lib = Models.runtimeFile()
            // Native code: only the file whose hash was checked against the pinned one.
            if (!lib.exists() || !Models.runtimeInstalled) throw NeedsModelException(listOf(Models.RUNTIME), "The local AI engine is not downloaded")
            // The JNI bridge in the APK links against libonnxruntime.so by soname; loading it here
            // first makes the dynamic linker reuse this copy.
            System.load(lib.absolutePath)
            loaded = true
        }
        return OrtEnvironment.getEnvironment().also { if (!telemetryOff) { it.setTelemetry(false); telemetryOff = true } }
    }
    private var telemetryOff = false
    private val lowRam by lazy {
        val am = App.instance.getSystemService(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        am.isLowRamDevice || mi.totalMem < 6L * 1024 * 1024 * 1024
    }

    /** Returns a cached session for a model file; (re)arms the idle-unload timer. */
    @Synchronized
    /** [bigInputs]: inputs whose size changes a lot between calls (OCR detection on whole screens). */
    fun session(file: File, bigInputs: Boolean = false): OrtSession {
        touch()
        sessions[file.path]?.let { return it }
        val env = env()
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT)
            val t = threads()
            setIntraOpNumThreads(t)
            setInterOpNumThreads(1)
            // Shapes change on every call (screen sizes, line widths, token counts): memory patterns
            // are cached per shape, so they only cost RAM. For big inputs the CPU arena would also
            // keep the largest intermediate buffers (hundreds of MB for a full screen) forever.
            setMemoryPatternOptimization(false)
            // Weights are allocated exactly instead of in (rounded-up) arena chunks.
            addConfigEntry("session.use_device_allocator_for_initializers", "1")
            addConfigEntry("session.disable_prepacking", "1")
            // Elsewhere the arena saves ~35 % translation latency for ~130 MB; spend that only with RAM to spare.
            if (bigInputs || lowRam) setCPUArenaAllocator(false)
            when (Prefs.accel) {
                "xnnpack" -> runCatching { addXnnpack(mapOf("intra_op_num_threads" to t.toString())); setIntraOpNumThreads(1) }
                "nnapi" -> runCatching { addNnapi() }
            }
        }
        return env.createSession(file.path, opts).also { sessions[file.path] = it; opts.close() }
    }

    /** Per-model parsed side data (dictionaries, tokenizers), dropped together with sessions. */
    @Synchronized
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> extra(key: String, make: () -> T): T = extras.getOrPut(key, make) as T

    private var busy = 0

    /** Run inference inside this so idle unloading never closes a session that is in use. */
    fun <T> use(block: () -> T): T {
        synchronized(this) { busy++ }
        try { return block() } finally { synchronized(this) { busy-- }; touch() }
    }

    fun touch() {
        App.main.removeCallbacks(unload)
        App.main.postDelayed(unload, Prefs.idleUnloadSec.coerceAtLeast(5) * 1000L)
    }

    @Synchronized
    fun unloadAll() {
        App.main.removeCallbacks(unload)
        if (busy > 0) { touch(); return }
        sessions.values.forEach { runCatching { it.close() } }
        nets.values.forEach { runCatching { it.close() } }
        extras.values.forEach { if (it is java.io.Closeable) runCatching { it.close() } }
        LangId.clearCache()
        val hadNets = nets.isNotEmpty()
        sessions.clear(); extras.clear(); nets.clear()
        // Hand the freed native pages back to the system now, not at the next allocation.
        if (hadNets) Ncnn.purge()
    }

    val loadedCount @Synchronized get() = sessions.size + nets.size
}
