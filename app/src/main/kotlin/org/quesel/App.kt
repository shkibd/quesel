package org.quesel

import android.app.Application
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService

/**
 * Process-wide state. Nothing here polls, prefetches or downloads on its own; the only work at
 * start is a one-off model stamp verification on the IO pool, so heavy state is lazy otherwise.
 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        DebugStrict.install()
        Prefs.migrate()
        // Models installed before files were stamped with their hash are checked once.
        io.execute {
            // A failed verification only leaves files unstamped; their next use hashes and checks
            // them, so this is not user-visible: log it in debug builds and carry on.
            runCatching { org.quesel.ml.Models.verifyInstalled() }.onFailure {
                if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "model verification: ${it.message}")
            }
            org.quesel.ml.LocalOcr.invalidate()
            org.quesel.ml.LocalOcr.ready // warms the cached install check off the main thread
        }
    }

    /**
     * Short of memory: free the models now instead of after the idle time, and a screenshot that
     * no overlay took. Not on UI_HIDDEN: closing the overlay must keep them for a quick reopen.
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            bg.execute { org.quesel.ml.Runtime.unloadAll() }
            org.quesel.capture.Shot.dropStale()
        }
    }

    companion object {
        lateinit var instance: App
            private set

        val main = Handler(Looper.getMainLooper())

        /** CPU work (ML, parsing): two low-priority threads, gone after 30 s without work. */
        val bg: ExecutorService = idlePool("quesel-bg", 2, background = true)

        /**
         * Disk and network, so a slow request never blocks local ML. Bounded at 16 threads (a fast
         * scroll through History queued one per thumbnail); tasks beyond that wait. Nothing on it
         * may wait for another task of this pool.
         */
        val io: ExecutorService = idlePool("quesel-io", 16, idleSeconds = 60)

        fun ui(block: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block) }
    }
}
