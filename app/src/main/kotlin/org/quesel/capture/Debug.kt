package org.quesel.capture

import android.util.Log
import org.quesel.BuildConfig

/** A failure the user may notice: debug builds say what failed; release builds stay quiet. */
internal fun warn(what: String, detail: Any? = null) {
    if (BuildConfig.DEBUG) Log.w("Quesel", if (detail == null) what else "$what: $detail")
}

/** [runCatching] for a failure that changes what the user sees: it is at least logged in debug builds. */
internal inline fun <T> logged(what: String, block: () -> T): Result<T> =
    runCatching(block).onFailure { warn(what, it) }
