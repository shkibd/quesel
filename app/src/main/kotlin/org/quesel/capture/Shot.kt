package org.quesel.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import org.quesel.core.capture.CaptureKind
import org.quesel.core.capture.CaptureMode
import org.quesel.ui.LensActivity

/**
 * Hand-over point for the in-memory screenshot (never written to disk). A capture parks its
 * bitmap here; the overlay [take]s it and from then on owns and recycles it, so a later capture
 * can never recycle the frame an open overlay is still reading.
 */
object Shot {
    @Volatile var bitmap: Bitmap? = null
        private set
    @Volatile var at = 0L
        private set

    /** Until when a stopped overlay must not close itself (the finger may still be on the edge). */
    @Volatile var graceUntil = 0L

    /** The app on screen when [bitmap] was captured; empty when unknown. Travels with the frame. */
    private var source = ""
    /** How the frame was captured; the scrolling capture's page is read on device only. */
    private var kind = CaptureKind.SCREEN

    /** A taken frame, the app it shows (empty when unknown) and how it was captured. */
    class Frame(val bitmap: Bitmap, val source: String, val kind: CaptureKind)

    /** The parked frame and its source app, now owned by the caller. */
    @Synchronized fun take(): Frame? = bitmap?.let { Frame(it, source, kind) }
        .also { bitmap = null; source = ""; kind = CaptureKind.SCREEN }

    /** Parks [b]; [source] is the app on screen at capture time, or null when it is not known. */
    @Synchronized fun set(b: Bitmap, source: String? = null, kind: CaptureKind = CaptureKind.SCREEN) {
        val old = bitmap
        bitmap = b; this.source = source.orEmpty(); this.kind = kind
        at = android.os.SystemClock.elapsedRealtime()
        if (old != null && old !== b) old.recycle()
    }

    /** Debug-build latency trace from trigger to first frame (logcat tag "Quesel"). */
    @Volatile var t0 = 0L
    fun mark(what: String) {
        if (org.quesel.BuildConfig.DEBUG && t0 != 0L) android.util.Log.d("Quesel", "$what +${android.os.SystemClock.elapsedRealtime() - t0} ms")
    }

    /** Drops the parked frame with the app and capture kind it describes: nothing of it stays. */
    @Synchronized fun clear() { bitmap?.recycle(); bitmap = null; source = ""; kind = CaptureKind.SCREEN }

    /** Frees a parked frame no overlay took within a few seconds (low memory). */
    @Synchronized fun dropStale() { if (bitmap != null && android.os.SystemClock.elapsedRealtime() - at > 10_000) clear() }

    fun open(c: Context, b: Bitmap, mode: CaptureMode? = null, source: String? = null,
             kind: CaptureKind = CaptureKind.SCREEN) {
        set(b, source, kind)
        c.startActivity(Intent(c, LensActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("mode", mode?.pref))
    }
}
