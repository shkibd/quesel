package org.quesel

import android.app.Application
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * Process-wide state. Nothing here polls, prefetches or downloads on its own; the only work at
 * start is a one-off model stamp verification on the IO pool, so heavy state is lazy otherwise.
 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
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

        /** Background pool for ML / IO. Small and bounded: low-priority daemon threads. */
        val bg: ExecutorService = Executors.newFixedThreadPool(2, ThreadFactory { r ->
            Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                r.run()
            }, "quesel-bg").apply { isDaemon = true }
        })

        /** Separate pool for network so a slow request never blocks local ML. */
        val io: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, "quesel-io").apply { isDaemon = true } }

        fun ui(block: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block) }
    }
}
