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
    @JvmStatic external fun translate(handle: Long, texts: Array<String>): Array<String>
    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic external fun version(): String
}
