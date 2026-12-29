package org.quesel.ml

import org.quesel.App

/** JNI entry points of libbergamot.so (tools/bergamot/api/bergamot_jni.cpp). */
internal object BergamotJni {
    @Volatile private var loaded = false
    /** This ABI has no usable library; a retry cannot change that. */
    @Volatile private var missing = false
    @Volatile private var probing = false

    /** Loads and identifies the library once; false when this ABI has no engine. */
    @Synchronized
    fun load(): Boolean {
        if (loaded || missing) return loaded
        return try {
            System.loadLibrary("bergamot")
            version()
            loaded = true
            true
        } catch (e: UnsatisfiedLinkError) {
            missing = true
            false
        }
    }

    /**
     * Whether the engine is usable. A main-thread caller starts the load on [App.bg] and answers
     * from what is known while it runs: every ABI the app packages ships the engine, and false
     * would hide the installed packs from the first live-translate tap in the overlay.
     */
    fun isAvailable(mainThread: Boolean): Boolean {
        if (loaded || missing) return loaded
        if (!mainThread) return load()
        if (!probing) {
            probing = true
            App.bg.execute { try { load() } finally { probing = false } }
        }
        return Models.abi != null
    }

    @JvmStatic external fun create(config: String, threads: Int): Long
    /** Gets the translations of one call as they are finished, in any order; [done] returns false to get no more. */
    fun interface Each { fun done(index: Int, text: String): Boolean }
    /** Returns when every text is finished; [each] runs on the calling thread. */
    @JvmStatic external fun translate(handle: Long, texts: Array<String>, each: Each)
    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic external fun version(): String
}
