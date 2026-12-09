package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.graphics.RectF
import android.os.SystemClock
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.ocr.AppText
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture

/**
 * The text the apps on screen already know, read from the accessibility tree at the moment of
 * capture ("Use the apps' own text"). Exact characters and positions in a few tens of
 * milliseconds, where reading the pixels takes a second or more; text inside pictures, canvases
 * and games is not there and is still read with OCR (see [merge]). Nothing is sent anywhere; the
 * lines live in memory only.
 *
 * Lines come out in screen pixels, the same space as the screenshot, in the same [TextLine]
 * shape the OCR produces, so text selection, copying and translation use them unchanged.
 */
object ScreenText {
    /**
     * One read. A read that no overlay has taken yet may be superseded by a newer start or a
     * clear; a read that was taken belongs to an open overlay and must always finish in full.
     */
    private class Pending {
        val future = CompletableFuture<Read>()
        @Volatile var cancelled = false
    }

    @Volatile private var pending: Pending? = null
    @Volatile private var startedAt = 0L

    /** What one capture's read found: the apps' text lines and picture nodes, in screen pixels. */
    class Read(val lines: List<TextLine>, val images: List<RectF>) {
        /** Smallest picture containing the point, or null. */
        fun imageAt(x: Float, y: Float): RectF? = images.filter { it.contains(x, y) }.minByOrNull { it.width() * it.height() }
    }

    /** Starts reading what is on screen now; called together with the screenshot. */
    fun start(svc: AccessibilityService) {
        if (!Prefs.appText && !Prefs.smartSelect) { clear(); return }
        val metrics = svc.resources.displayMetrics
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        // WindowManager and its metrics are read here, on the main thread; the walk only gets values.
        val (topBar, bottomBar) = ScreenTextReader.bars(svc)
        val p = Pending()
        // Only an untaken read is superseded: a taken one is being used by an open overlay.
        pending?.cancelled = true
        pending = p
        startedAt = SystemClock.elapsedRealtime()
        // The whole walk is binder calls: never on the main thread.
        App.io.execute {
            val t0 = SystemClock.elapsedRealtime()
            val r = runCatching { ScreenTextReader.read(svc, width, height, topBar, bottomBar) { !p.cancelled } }
                .getOrElse { Read(emptyList(), emptyList()) } // a failed read only means OCR runs
            Shot.mark("app text ${r.lines.size} lines, ${r.images.size} images in ${SystemClock.elapsedRealtime() - t0} ms")
            if (p.cancelled) p.future.completeExceptionally(CancellationException("screen text read superseded"))
            else p.future.complete(r)
        }
    }

    /** Drops the read of a capture that failed or was cancelled: nothing will take it. */
    fun clear() {
        pending?.cancelled = true
        pending = null
    }

    /** The read started for the current capture, now owned by the caller (null if none). */
    fun take(): CompletableFuture<Read>? {
        val p = pending ?: return null
        pending = null
        if (SystemClock.elapsedRealtime() - startedAt >= 10_000) {
            p.cancelled = true
            return null
        }
        return p.future
    }

    /** Whether [a]'s box covers at least [frac] of [b]'s. */
    fun covers(a: TextLine, b: TextLine, frac: Float) = AppText.covers(a, b, frac)

    /** Whether the app's own text already covers this detected box (as [merge] decides): no need to read it. */
    fun covered(app: List<TextLine>, box: Quad) = AppText.covered(app, box)

    /** The apps' own lines plus the OCR lines over places they do not cover (pictures). */
    fun merge(app: List<TextLine>, ocr: List<TextLine>) = AppText.merge(app, ocr)
}
