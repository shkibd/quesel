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
        io.execute { verifyInstalledModelsOnStart() }
    }

    /**
     * Short of memory: free the models and their caches now instead of after the idle time, and a
     * screenshot no overlay took. RUNNING_LOW/CRITICAL no longer arrive on API 34+ (the app is
     * killed instead), but minSdk 30 still gets them. Not on UI_HIDDEN: closing the overlay must
     * keep the models for a quick reopen.
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND || level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            bg.execute {
                org.quesel.ml.Runtime.unloadAll()
                org.quesel.ml.LocalMt.clearCache()
                org.quesel.ml.LangId.clearCache()
                org.quesel.net.Net.clearCache()
                org.quesel.net.CloudOcr.clearCache()
            }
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
