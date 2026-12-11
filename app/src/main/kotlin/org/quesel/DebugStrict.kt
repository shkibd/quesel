package org.quesel

import android.os.StrictMode

/**
 * Debug builds log UI-thread disk and network access and leaked closeables (second audit 5.4):
 * the rules forbid them, and a log line finds a slip before a person feels the stutter. Only a
 * log, never a crash: the platform's and libraries' own violations would otherwise stop the app.
 */
internal object DebugStrict {
    fun install() {
        if (!BuildConfig.DEBUG) return
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build())
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectLeakedRegistrationObjects().penaltyLog().build())
    }
}
