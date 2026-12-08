package org.quesel

import android.app.Application
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * Process-wide state. Nothing here starts work on its own: no network, no timers, no jobs.
 * Everything heavy is created lazily on first use.
 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        Prefs.migrate()
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(org.quesel.ui.Theming.nightMode())
        // Models installed before files were stamped with their hash are checked once.
        io.execute { runCatching { org.quesel.ml.Models.verifyInstalled() } }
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
