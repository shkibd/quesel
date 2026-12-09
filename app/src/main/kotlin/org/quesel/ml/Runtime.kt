package org.quesel.ml

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.core.ocr.Ncnn
import org.quesel.core.ocr.NcnnNet
import java.io.File

class NeedsModelException(val packIds: List<String>, msg: String) : java.io.IOException(msg)

/**
 * ONNX Runtime and ncnn host: the native engine loads on demand, sessions and networks are
 * kept while used and closed after the idle time. Obtain them only inside [use]: the idle
 * timer closes everything else.
 */
object Runtime {
    @Volatile private var loaded = false
    private val sessions = HashMap<String, OrtSession>()
    private val extras = HashMap<String, Any>()
    private val nets = HashMap<String, NcnnNet>()

    /** Inference threads: the setting, or half the cores (2-4). */
    fun threads() = Prefs.threads.takeIf { it > 0 } ?: (java.lang.Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

    /**
     * A cached ncnn network; re-arms the idle timer. [recognizer]: a recognition network, whose
     * threads a test sweep can override; the detector always gets [threads]. Only inside [use].
     */
    @Synchronized
    fun ncnn(param: File, bin: File, threads: Int, recognizer: Boolean = true): NcnnNet {
        check(busy > 0 || !BuildConfig.DEBUG) { "Runtime.ncnn outside Runtime.use" }
        touch()
        nets[param.path]?.let { return it }
        val t = if (recognizer) DebugOptions.recThreads ?: threads else threads
        return NcnnNet(param, bin, t).also { nets[param.path] = it }
    }
    // Closing the networks (a translation model is ~250 MB) is slow: never on the UI thread;
    // UI code calls unloadAsync(), which hops to the background pool.
    private val unload = Runnable { App.bg.execute { unloadAll() } }
    fun unloadAsync() { App.main.removeCallbacks(unload); App.bg.execute { unloadAll() } }
    val available get() = loaded || Models.runtimeInstalled

    @Synchronized
    fun env(): OrtEnvironment {
        if (!loaded) {
            val lib = Models.runtimeFile()
            // Native code: only the file whose hash was checked against the pinned one.
            if (!lib.exists() || !Models.runtimeInstalled) throw NeedsModelException(listOf(Models.RUNTIME), "The local AI engine is not downloaded")
            // The APK's JNI bridge links against the soname: loading this copy first makes the linker reuse it.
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
    /** Returns a cached session for a model file; (re)arms the idle-unload timer. Only inside [use]. */
    @Synchronized
    fun session(file: File): OrtSession {
        check(busy > 0 || !BuildConfig.DEBUG) { "Runtime.session outside Runtime.use" }
        touch()
        sessions[file.path]?.let { return it }
        val env = env()
        val opts = OrtSession.SessionOptions()
        try {
            opts.apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT)
                val t = threads()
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
            return env.createSession(file.path, opts).also { sessions[file.path] = it }
        } finally {
            opts.close() // createSession copies what it needs; a failed load must not leak it
        }
    }

    /** Per-model parsed side data (dictionaries, tokenizers), dropped together with sessions. */
    @Synchronized
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> extra(key: String, make: () -> T): T = extras.getOrPut(key, make) as T
    private var busy = 0
    private var pendingUnload = false // a trim-memory unload arrived while a run was busy

    /** Run inference inside this so idle unloading never closes a session that is in use. */
    fun <T> use(block: () -> T): T {
        synchronized(this) { busy++ }
        try {
            return block()
        } finally {
            val unloadNow = synchronized(this) { busy--; busy == 0 && pendingUnload }
            if (unloadNow) unloadAll() else touch()
        }
    }

    fun touch() {
        App.main.removeCallbacks(unload)
        App.main.postDelayed(unload, Prefs.idleUnloadSec.coerceAtLeast(5) * 1000L)
    }

    @Synchronized
    fun unloadAll() {
        App.main.removeCallbacks(unload)
        if (busy > 0) { pendingUnload = true; return }
        pendingUnload = false
        // Teardown is best effort: one close failing must not keep the other models in memory.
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
