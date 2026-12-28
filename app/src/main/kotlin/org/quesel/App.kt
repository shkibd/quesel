package org.quesel

import android.app.Application
import android.os.Handler
import android.os.Looper
import org.quesel.core.ocr.OcrTiming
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
        // Release builds must not pay for the OCR timing counters; core cannot see BuildConfig.
        OcrTiming.enabled = BuildConfig.DEBUG
        Prefs.sp.all.isEmpty().let { fresh -> Prefs.migrate(fresh); org.quesel.ml.ModelUpdates.appStarted(fresh) }
        org.quesel.ui.SettingsVault.submit(ApiKeys::bindLegacy) // queued before any address edit or import
        // Screen text, answers and the history key leave memory when the screen goes off, also
        // while the accessibility service is not bound (share and text-selection use the caches).
        org.quesel.capture.ScreenOffPurge.register(this)
        // Models installed before files were stamped with their hash are checked once.
        io.execute { verifyInstalledModelsOnStart() }
        io.execute { org.quesel.net.Net.persistCounters() } // Data used: the first reading sets the base
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        trimMemory(level)
    }

    companion object {
        lateinit var instance: App
            private set

        val main = Handler(Looper.getMainLooper())

        /**
         * Work the user is waiting for (a selection's OCR, a translation after a tap, the results
         * panel's reads): default priority, two threads, so a tap's answer is not scheduled
         * behind the background CPU work below. Tasks that only feed a later answer stay off it.
         */
        val work: ExecutorService = idlePool("quesel-work", 2)

        /**
         * CPU work nobody waits for (the pre-read, Live Translate, cache trims, model
         * verification): two low-priority threads, gone after 30 s without work.
         */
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
