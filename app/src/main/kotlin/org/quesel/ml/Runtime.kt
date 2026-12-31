package org.quesel.ml

import ai.onnxruntime.OrtSession
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.core.ocr.Ncnn
import org.quesel.core.ocr.NcnnNet
import org.quesel.runSafely
import java.io.File

/** [language]: the one there is no translation model for. */
class NeedsModelException(val packIds: List<String>, msg: String, val language: String? = null, val manyLanguages: List<String> = emptyList()) : java.io.IOException(msg)

/**
 * ONNX Runtime and ncnn host: the native engine loads on demand, sessions and networks are
 * kept while used and closed after the idle time. Obtain them only inside [use]: the idle
 * timer closes everything else.
 */
object Runtime {
    // Swapped by unloadAll under [lock]; a caller inside use holds busy > 0, so it never sees a
    // cache that is being closed.
    @Volatile private var sessions = ModelCache<OrtSession>()
    @Volatile private var extras = ModelCache<Any>()
    @Volatile private var nets = ModelCache<NcnnNet>()

    /**
     * Guards [busy] and the cache swap only, so a UI read of [loadedCount] or a teardown never
     * waits for a model load or close. The model caches have their own leaf locks.
     */
    private val lock = Any()

    /** Inference threads: the setting, or half the cores (2-4). */
    fun threads() = Prefs.threads.takeIf { it > 0 } ?: (java.lang.Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

    /**
     * A cached ncnn network; re-arms the idle timer. [recognizer]: a recognition network, whose
     * threads a test sweep can override; the detector always gets [threads]. [fp16] fixes the
     * network's precision instead of the global knobs. Only inside [use].
     */
    fun ncnn(param: File, bin: File, threads: Int, recognizer: Boolean = true, fp16: Boolean? = null): NcnnNet {
        check(busy > 0 || !BuildConfig.DEBUG) { "Runtime.ncnn outside Runtime.use" }
        touch()
        return nets.get(param.path) {
            val t = if (recognizer) DebugOptions.recThreads ?: threads else threads
            if (fp16 == null) NcnnNet(param, bin, t) else NcnnNet(param, bin, t, fp16)
        }
    }

    /**
     * A cached ncnn network whose `.param` text is already in memory (a bundled rewrite). [key]
     * names it in the same [nets] cache as the file-backed networks, so idle unload closes it and
     * purges ncnn memory like any other; it must not be a file path (the bundle uses
     * "ncnn-lat:...", which is never absolute). [recognizer] as in the file overload.
     */
    fun ncnn(param: ByteArray, key: String, bin: File, threads: Int, recognizer: Boolean = true): NcnnNet {
        check(busy > 0 || !BuildConfig.DEBUG) { "Runtime.ncnn outside Runtime.use" }
        touch()
        return nets.get(key) {
            val t = if (recognizer) DebugOptions.recThreads ?: threads else threads
            NcnnNet(param, bin, t)
        }
    }
    // Closing the networks (a translation model is ~250 MB) is slow and never on the UI thread: UI code calls unloadAsync().
    private val unload = Runnable { App.bg.execute { unloadAll() } }
    fun unloadAsync() { App.main.removeCallbacks(unload); App.bg.execute { unloadAll() } }
    val available get() = Ort.loaded || Models.runtimeInstalled

    /** Returns a cached session for a model file; (re)arms the idle-unload timer. Only inside [use]. */
    fun session(file: File): OrtSession {
        check(busy > 0 || !BuildConfig.DEBUG) { "Runtime.session outside Runtime.use" }
        touch()
        return sessions.get(file.path) { Ort.create(file) }
    }

    /** Per-model parsed side data (dictionaries, tokenizers), dropped together with sessions. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> extra(key: String, make: () -> T): T {
        check(busy > 0 || !BuildConfig.DEBUG) { "Runtime.extra outside Runtime.use" }
        touch()
        return extras.get(key) { make() } as T
    }
    @Volatile private var busy = 0
    private var pendingUnload = false // a trim-memory unload arrived while a run was busy

    /** Run inference inside this so idle unloading never closes a session that is in use. */
    fun <T> use(block: () -> T): T {
        synchronized(lock) { busy++ }
        try {
            return block()
        } finally {
            val unloadNow = synchronized(lock) { busy--; busy == 0 && pendingUnload }
            if (unloadNow) unloadAll() else touch()
        }
    }

    fun touch() {
        App.main.removeCallbacks(unload)
        App.main.postDelayed(unload, Prefs.idleUnloadSec.coerceAtLeast(5) * 1000L)
    }

    fun unloadAll() {
        App.main.removeCallbacks(unload)
        var oldSessions: ModelCache<OrtSession>? = null
        var oldNets: ModelCache<NcnnNet>? = null
        var oldExtras: ModelCache<Any>? = null
        synchronized(lock) {
            if (busy > 0) { pendingUnload = true; return }
            pendingUnload = false
            // Swap the caches: a caller that starts right after this gets fresh instances. The old
            // ones are read and closed outside the lock. No creation runs while busy is 0.
            oldSessions = sessions; oldNets = nets; oldExtras = extras
            sessions = ModelCache(); nets = ModelCache(); extras = ModelCache()
        }
        val closingSessions = oldSessions?.values() ?: emptyList()
        val closingNets = oldNets?.values() ?: emptyList()
        val closingExtras = oldExtras?.values() ?: emptyList()
        // Teardown is best effort and outside every lock: one close failing must not keep the
        // other models in memory, and closing a session can be slow.
        closingSessions.forEach { runSafely { it.close() } }
        closingNets.forEach { runSafely { it.close() } }
        closingExtras.forEach { if (it is java.io.Closeable) runSafely { it.close() } }
        LangId.clearCache()
        QueselOcr.unload()
        // Hand the freed native pages back to the system now, not at the next allocation.
        if (closingNets.isNotEmpty()) Ncnn.purge()
    }

    /** Models now in memory; includes the translation engines kept in [extras], not their dictionaries. */
    val loadedCount get() = sessions.count() + nets.count() + extras.values().count { it is java.io.Closeable } + QueselOcr.loadedCount
}
