package org.quesel

import android.content.ComponentCallbacks2

/**
 * Short of memory: free the models and their caches now instead of after the idle time, and a
 * screenshot no overlay took. RUNNING_LOW/CRITICAL no longer arrive on API 34+ (the app is
 * killed instead), but minSdk 30 still gets them. Not on UI_HIDDEN: closing the overlay must
 * keep the models for a quick reopen.
 */
@Suppress("DEPRECATION")
internal fun App.trimMemory(level: Int) {
    if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
        App.bg.execute {
            org.quesel.ml.Runtime.unloadAll()
            org.quesel.ml.LocalMt.clearCache()
            org.quesel.ml.LangId.clearCache()
            org.quesel.net.Net.clearCache()
            org.quesel.net.CloudOcr.clearCache()
        }
        org.quesel.capture.Shot.dropStale()
    }
}
