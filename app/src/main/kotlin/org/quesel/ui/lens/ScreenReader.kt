package org.quesel.ui.lens

import android.graphics.Rect
import android.os.SystemClock
import android.text.format.Formatter
import org.quesel.App
import org.quesel.Prefs
import org.quesel.capture.ScreenText
import org.quesel.capture.Shot
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextGeometry
import org.quesel.core.ocr.TextLine
import org.quesel.ml.LocalOcr
import org.quesel.ml.TallOcr
import org.quesel.net.CloudOcr
import org.quesel.net.Net
import org.quesel.ui.LensActivity
import org.quesel.ui.toPixelRect
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Reads the screen: the apps' own text (exact, tens of milliseconds) and the on-device OCR
 * pass started when the overlay opens. Selections answer from that reading first and fall back
 * to reading the selection itself when it missed something (very small text).
 */
class ScreenReader(private val activity: LensActivity, private val frames: FrameStore) {
    /** Whole-screen lines read for this overlay; null until the first read answers. */
    var lines: List<TextLine>? = null
        private set

    private var screenRead: CompletableFuture<List<TextLine>>? = null
    /** The text the apps on screen provided at capture time ("Use the apps' own text"). */
    private var appRead: CompletableFuture<ScreenText.Read>? = null

    val isReading: Boolean get() = screenRead?.isDone == false

    fun reset() { lines = null }

    /** Starts reading the whole screen on device in the background as soon as the overlay opens. */
    fun preRead() {
        appRead = ScreenText.take()
        if (frames.frame == null || !Prefs.preRead || !LocalOcr.ready || (activity.online && CloudOcr.ready)) return
        val future = CompletableFuture<List<TextLine>>()
        screenRead = future
        activity.syncReading()
        future.whenComplete { _, _ -> App.ui { if (!activity.isDestroyed) activity.syncReading() } }
        frames.runEager {
            val t0 = SystemClock.elapsedRealtime()
            try {
                future.complete(withAppText(frames.withPixels { TallOcr.run(it, 1600, appSkip) }))
                Shot.mark("pre-read ${SystemClock.elapsedRealtime() - t0} ms")
            } catch (e: Throwable) { future.completeExceptionally(e) }
        }
    }

    /** Whether the pre-read future finished successfully. */
    fun preReadDone(): Boolean = screenRead?.let { it.isDone && !it.isCompletedExceptionally && !it.isCancelled } == true

    /** Runs [block] when the pre-read ends; the caller checks on the UI thread that it still wants it. */
    fun thenPreRead(block: (List<TextLine>) -> Unit) { screenRead?.thenAccept { block(it) } }

    /** The picture the accessibility tree reported at [x], [y], when it has arrived. */
    fun imageAt(x: Float, y: Float): android.graphics.RectF? = appRead?.getNow(null)?.imageAt(x, y)

    /** The apps' own text if it has arrived (it takes tens of milliseconds); null if there is none. */
    fun appLines(): List<TextLine>? = appRead?.getNow(null)?.lines?.takeIf { it.isNotEmpty() }

    /** OCR skips boxes the apps' own text already covers (asked after detection, when it has usually arrived). */
    val appSkip: (Quad) -> Boolean = { q -> appLines()?.let { ScreenText.covered(it, q) } == true }

    /** [ocr] lines with the apps' own text in front of them (waits briefly for it; background only). */
    fun withAppText(ocr: List<TextLine>): List<TextLine> {
        val app = appRead?.let { runCatching { it.get(1, TimeUnit.SECONDS) }.getOrNull() }?.lines.orEmpty()
        return ScreenText.merge(app, ocr)
    }

    /**
     * The pre-read lines, waiting briefly if the read is still running; null when there are none
     * or the wait was superseded. A superseded selection must not hold a background thread for
     * the pre-read's worst-case timeout.
     */
    fun advanceLines(isCurrent: () -> Boolean = { true }): List<TextLine>? {
        val future = screenRead ?: return null
        if (future.isDone) return runCatching { future.get() }.getOrNull()
        val end = SystemClock.elapsedRealtime() + 5_000
        while (SystemClock.elapsedRealtime() < end) {
            if (!isCurrent()) return null
            try {
                return future.get(100, TimeUnit.MILLISECONDS)
            } catch (e: TimeoutException) {
                // Keep waiting: the pre-read is still running.
            } catch (e: InterruptedException) {
                // The overlay is closing and the wait was cut short: nothing is left to answer.
                return null
            } catch (e: CancellationException) {
                return null
            } catch (e: ExecutionException) {
                return null
            }
        }
        return null
    }

    fun withScreenText(partial: Boolean = false, next: (List<TextLine>) -> Unit) {
        lines?.let { next(it); return }
        val f = frames.frame ?: return
        val t0 = SystemClock.elapsedRealtime(); val sent0 = Net.sent.get()
        // A long screenshot would be shrunk to unreadable text by the online API: read it on device.
        val tall = f.height > f.width * 5 / 2
        val cloudReady = activity.online && CloudOcr.ready
        val cloud = cloudReady && !tall
        if (activity.online && !cloudReady) {
            activity.results.removeAllViews()
            activity.onlineSetupHint("Online text recognition needs a Google Cloud API key with the Vision API enabled. Using on-device recognition.")
        }
        val pre = screenRead?.takeIf { !cloud && !it.isCompletedExceptionally && !it.isCancelled }
        fun got(read: List<TextLine>, how: String) {
            lines = read
            Shot.mark("screen OCR ${read.size} lines")
            activity.renderer.status((if (cloud) "Google Cloud Vision" else "On-device OCR") + " · ${read.size} lines · $how" +
                if (cloudReady && tall) " · long image read on device" else "")
            if (!cloud && LocalOcr.mostlyUnreadable) activity.scriptHint()
            next(read)
        }
        // Read in advance: answer at once.
        if (pre != null && pre.isDone) { got(pre.get(), "read in advance"); return }
        // The apps' own text: the whole answer when nothing can read pictures, otherwise shown
        // at once (when [partial] is wanted) while the pictures are read.
        val app = appLines()
        if (app != null && !cloud && !LocalOcr.ready) { got(app, "the apps' own text"); return }
        if (app != null && partial) { activity.renderer.status("The apps' own text · ${app.size} lines · reading pictures…"); next(app) }
        activity.work(if (cloud) "Reading text online…" else if (tall) "Reading the long screenshot on device…"
            else if (app != null) "Reading text in pictures…" else "Reading text on device…", {
            if (cloud) {
                val side = 1600; val s = minOf(1f, side / maxOf(f.width, f.height).toFloat())
                withAppText(CloudOcr.run(frames.jpegOf(f, null, side, 90), 1f / s))
            } else advanceLines() ?: withAppText(frames.withPixels { TallOcr.run(it, 1600, appSkip) })
        }) { r ->
            r.onSuccess { read ->
                got(read, "${SystemClock.elapsedRealtime() - t0} ms · ${Formatter.formatShortFileSize(activity, Net.sent.get() - sent0)} sent")
            }.onFailure { activity.fail(it) { withScreenText(partial, next) } }
        }
    }

    /** Lines worth translating: not in the captured status bar, and containing real words. */
    fun translatable(input: List<TextLine>): List<TextLine> = TextGeometry.translatable(input, activity.statusBarH)

    /**
     * [lines] read from [area] (a region of the frame) cut to what the selection border [sel]
     * shows: lines at least 60 % inside it vertically, cut to the characters inside it.
     */
    fun inside(lines: List<TextLine>, area: Rect, sel: Rect): List<TextLine> =
        TextGeometry.inside(lines, area.toPixelRect(), sel.toPixelRect())

    fun release() { screenRead?.cancel(true); screenRead = null }

}
