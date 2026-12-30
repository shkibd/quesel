package org.quesel.ui.lens

import android.graphics.Rect
import android.os.SystemClock
import android.text.format.Formatter
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Work
import org.quesel.core.work.DeadlineAnswer
import org.quesel.runSafely
import org.quesel.capture.ScreenText
import org.quesel.capture.Shot
import org.quesel.core.net.Feature
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.SecurePane
import org.quesel.core.ocr.TextGeometry
import org.quesel.core.ocr.TextLine
import org.quesel.core.ocr.OcrUploadPolicy
import org.quesel.core.vision.CloudCrop
import org.quesel.ml.LocalOcr
import org.quesel.ml.QueselOcr
import org.quesel.ml.argb
import org.quesel.ml.TallOcr
import org.quesel.net.CloudOcr
import org.quesel.net.Net
import org.quesel.ui.LensActivity
import org.quesel.ui.scriptHint
import org.quesel.ui.toPixelRect
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Reads the screen: the apps' own text (exact, tens of milliseconds) and the on-device OCR
 * pass started when the overlay opens. Selections answer from that reading first and fall back
 * to reading the selection itself when it missed something (very small text).
 */
class ScreenReader(private val activity: LensActivity, private val frames: FrameStore) {
    companion object { internal const val PRE_READ_WAIT_MS = 5_000L }
    /** Whole-screen lines read for this overlay; null until the first read answers. */
    var lines: List<TextLine>? = null
        private set
    /** The diagnostics of the run that produced [lines]; null before the first read. */
    var counts: LocalOcr.Counts? = null
        private set

    /** One whole-screen read: the lines and the diagnostics of the run that produced them. */
    internal class Read(val lines: List<TextLine>, val counts: LocalOcr.Counts)

    private var screenRead: CompletableFuture<Read>? = null
    /** Owns the pre-read task: cancelling it stops the native OCR loop, not only its result. */
    private var preReadWork: Work? = null
    /** The text the apps on screen provided at capture time ("Use the apps' own text"). */
    private var appRead: CompletableFuture<ScreenText.Read>? = null
    /** Set once the blocked-cloud note has been shown; once per overlay session is enough. */
    private var cloudBlockedNoted = false

    val isReading: Boolean get() = screenRead?.isDone == false

    fun reset() { lines = null; counts = null }

    /**
     * Whether this whole-screen read may use Cloud Vision: the source is Online with a key, the
     * capture is not a long one, and the network rules allow the OCR feature. Decided once per
     * read, before any picture is encoded for upload.
     */
    private fun cloudAllowed(long: Boolean): Boolean =
        !long && activity.online && CloudOcr.ready && Net.allowed(Feature.OCR)

    /**
     * Shows the blocked-cloud notice once, as a Snackbar in the visible overlay (never raising
     * the panel), when Online with a key would use Cloud Vision but the network rules keep it
     * local. A long capture always reads locally and is not a policy block.
     */
    fun noteCloudBlocked(long: Boolean) {
        if (cloudBlockedNoted || long || !activity.online || !CloudOcr.ready || Net.allowed(Feature.OCR)) return
        if (activity.isFinishing || activity.isDestroyed) return
        activity.notify(activity.getString(R.string.ov_cloud_ocr_blocked))
        cloudBlockedNoted = true
    }

    /** Starts reading the whole screen on device in the background as soon as the overlay opens. */
    fun preRead() {
        preReadWork?.cancel()
        appRead = ScreenText.take()?.also(activity::keepAppListed)?.thenApplyAsync({ r -> shownText(r) }, App.io)
        // A long capture, or a screen the network rules keep local, will be read locally even
        // when Online is on and a key is set, so it is worth the pre-read; a screen that may go
        // to Cloud Vision is not, unless its words are to be ready for a tap.
        val long = !OcrUploadPolicy.cloudEligible(frames.kind)
        if (frames.frame == null || !Prefs.preRead || !LocalOcr.ready || (cloudAllowed(long) && !Prefs.textReady)) return
        val work = activity.workRoot.child()
        preReadWork = work
        val future = CompletableFuture<Read>()
        work.own(future)
        screenRead = future
        activity.syncReading()
        future.whenComplete { _, _ -> App.ui { if (!activity.isDestroyed) activity.syncReading() } }
        // The outlines of a screen with pictures get ready first (see ObjectPass.first).
        activity.objects.first.whenComplete { _, _ -> frames.runEager { readScreen(work, future) } }
    }

    private fun readScreen(work: Work, future: CompletableFuture<Read>) {
        val t0 = SystemClock.elapsedRealtime()
        val counts = LocalOcr.Counts()
        try {
            // A dismissed overlay must stop the OCR itself, not only drop the result: the
            // native loop would otherwise keep reading the whole screen in the background.
            if (!work.isCancelled) future.complete(Read(
                withAppText(frames.withPixels { TallOcr.run(it, 1600, appSkip, { work.isCancelled }, counts) }), counts))
            Shot.mark("pre-read ${SystemClock.elapsedRealtime() - t0} ms")
        } catch (e: Exception) { future.completeExceptionally(e) }
    }

    /**
     * [r] without the windows the screenshot shows blacked out: in split screen or picture-in-
     * picture a FLAG_SECURE app is captured black, yet its accessibility text would still be read.
     * When the check cannot run, no app text is used; OCR still reads what the screenshot shows.
     * The rest is checked against the picture, and gets its places there ([ScreenText.Read.on]).
     */
    private fun shownText(r: ScreenText.Read): ScreenText.Read {
        if (r.isEmpty) return r
        val drop = runSafely {
            frames.useFrame { f ->
                // A small software copy is enough to tell a black pane, and cheap from a hardware frame.
                val small = frames.scaledCrop(f, Rect(0, 0, f.width, f.height), 480)
                try {
                    SecurePane.blackedOut(small.argb(), small.width.toFloat() / f.width, r.windows)
                } finally {
                    small.recycle()
                }
            }
        }.getOrNull() ?: return ScreenText.Read.EMPTY
        if (org.quesel.BuildConfig.DEBUG && drop.isNotEmpty()) android.util.Log.d("Quesel", "app text dropped from ${drop.size} blacked-out windows")
        val shown = r.without(drop)
        // Without the pixels (the overlay was closed meanwhile) nobody asks for it either.
        return runSafely { frames.withPixels { shown.on(it) } }.getOrDefault(shown)
    }

    /** Whether the pre-read future finished successfully. */
    fun preReadDone(): Boolean = screenRead?.let { it.isDone && !it.isCompletedExceptionally && !it.isCancelled } == true

    /** Runs [block] when the pre-read has ended, however it ended, or at once without one; on any thread. */
    fun afterPreRead(block: () -> Unit) { screenRead?.whenComplete { _, _ -> block() } ?: block() }

    /**
     * Passes on what is read in advance, off the main thread and in this order: the apps' own text,
     * then the whole screen's. Starts nothing and shows nothing; without a read in advance only the
     * apps' text comes, or nothing.
     */
    fun inAdvance(next: (List<TextLine>) -> Unit) {
        val screen = screenRead
        val app = (appRead ?: CompletableFuture.completedFuture(null))
            .handleAsync({ r, _ -> if (r != null && r.lines.isNotEmpty() && screen?.isDone != true) next(r.lines) }, App.work)
        screen?.thenAcceptBothAsync(app, { read, _ -> next(read.lines) }, App.work)
    }

    /** The picture the accessibility tree reported at [x], [y], when it has arrived. */
    fun imageAt(x: Float, y: Float): android.graphics.RectF? = appRead?.getNow(null)?.imageAt(x, y)

    /** The apps' own text, whole paragraphs only, if it has arrived (it takes tens of milliseconds); null if there is none. */
    fun appLines(): List<TextLine>? = appRead?.getNow(null)?.solid?.takeIf { it.isNotEmpty() }

    /** OCR skips boxes the apps' own text already covers (asked after detection, when it has usually arrived). */
    val appSkip: (Quad) -> Boolean = { q -> appLines()?.let { ScreenText.covered(it, q) } == true }

    /** [ocr] lines with the apps' own text in front of them (waits briefly for it; background only). */
    fun withAppText(ocr: List<TextLine>): List<TextLine> {
        val app = appRead?.let { runSafely { it.get(1, TimeUnit.SECONDS) }.getOrNull() }?.solid.orEmpty()
        return ScreenText.merge(app, ocr)
    }

    /**
     * The pre-read's lines and counts when it ends before [deadline] and [isCurrent] still
     * holds; null otherwise (no pre-read, a failed one, or one still running at the deadline).
     *
     * Both ends settle once, on [App.work]: the caller's next step may read the selection
     * itself, and that belongs on the interactive pool, never inline on the pre-read's
     * background worker and never on the main thread. The timeout is owned by [work] on the
     * main thread, so [App.bg] busy with the read itself cannot postpone the signal; the
     * explicit handoff keeps the timeout from running its continuation on the main thread.
     */
    internal fun linesWithin(work: Work, deadline: Long = SystemClock.elapsedRealtime() + PRE_READ_WAIT_MS,
                             isCurrent: () -> Boolean): CompletableFuture<Read?> {
        val pre = screenRead ?: return CompletableFuture.completedFuture(null)
        if (pre.isDone) return CompletableFuture.completedFuture(if (isCurrent()) runSafely { pre.getNow(null) }.getOrNull() else null)
        val out = CompletableFuture<Read?>()
        val answer = DeadlineAnswer<Read>(SystemClock::elapsedRealtime, deadline) { out.complete(it) }
        pre.whenComplete { read, error ->
            App.work.execute { if (error == null && read != null && isCurrent()) answer.complete(read) else answer.fail() }
        }
        val timeout = work.postDelayed((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)) {
            App.work.execute { answer.expire() }
        }
        pre.whenComplete { _, _ -> work.remove(timeout) }
        return out
    }

    /** Whether the read that produced [lines] looked mostly unreadable (a script is likely missing). */
    fun mostlyUnreadable(): Boolean = counts?.mostlyUnreadable == true

    fun withScreenText(partial: Boolean = false, next: (List<TextLine>) -> Unit) {
        lines?.let { next(it); return }
        val f = frames.frame ?: return
        val t0 = SystemClock.elapsedRealtime()
        // What this read uploaded, counted on its own thread: other requests at the same time do not count.
        val sentBytes = java.util.concurrent.atomic.AtomicLong()
        // A long screenshot is always read on device: its height, however ordinary, must not
        // bring the overlay's online path into play (FEATURES.md). The network rules are asked
        // once, before any picture is encoded: Offline mode or a blocked or metered OCR feature
        // keeps the whole read local instead of preparing an upload Net would refuse.
        val long = !OcrUploadPolicy.cloudEligible(frames.kind)
        val cloudReady = activity.online && CloudOcr.ready
        val cloud = cloudAllowed(long)
        fun setupHint() {
            if (!activity.online || cloudReady) return
            activity.results.removeAllViews()
            activity.onlineSetupHint(activity.getString(R.string.ov_online_ocr_hint_using_device))
        }
        setupHint()
        val pre = screenRead?.takeIf { !cloud && !it.isCompletedExceptionally && !it.isCancelled }
        fun got(read: Read, how: String) {
            lines = read.lines
            counts = read.counts
            Shot.mark("screen OCR ${read.lines.size} lines")
            val engine = activity.getString(if (cloud) R.string.ov_google_cloud_vision else R.string.ov_on_device_ocr)
            activity.renderer.answered(if (cloudReady && long)
                activity.resources.getQuantityString(R.plurals.ov_ocr_status_long, read.lines.size, engine, read.lines.size, how)
                else activity.resources.getQuantityString(R.plurals.ov_ocr_status, read.lines.size, engine, read.lines.size, how))
            if (!cloud && read.counts.mostlyUnreadable) activity.scriptHint()
            next(read.lines)
        }
        // Read in advance: answer at once. getNow never blocks; a read that failed in between
        // falls through to the normal path (get() would throw on the UI thread).
        if (pre != null && pre.isDone) runSafely { pre.getNow(null) }.getOrNull()?.let {
            noteCloudBlocked(long)
            got(it, activity.getString(R.string.ov_read_in_advance)); return
        }
        // The apps' own text: the whole answer when nothing can read pictures, otherwise shown
        // at once (when [partial] is wanted) while the pictures are read.
        val app = appRead?.getNow(null)?.lines?.takeIf { it.isNotEmpty() }
        if (app != null && !cloud && !LocalOcr.ready) { noteCloudBlocked(long); got(Read(app, counts ?: LocalOcr.Counts()), activity.getString(R.string.ov_apps_own_text)); return }
        if (app != null && partial) { activity.renderer.status(activity.resources.getQuantityString(R.plurals.ov_app_text_reading, app.size, app.size)); next(app) }
        val label = when {
            cloud -> R.string.ov_reading_text_online
            long -> R.string.ov_reading_long_device
            app != null -> R.string.ov_reading_text_pictures
            else -> R.string.ov_reading_text_device
        }
        activity.workCtl.workFuture(activity.getString(label), { w ->
            // A superseded read must neither encode the frame nor upload it.
            if (w.isCancelled) throw CancellationException("screen read superseded")
            if (cloud) {
                val jpeg = frames.jpegOf(f, null, CloudCrop.MAX_SIDE, 90)
                if (w.isCancelled) throw CancellationException("screen read superseded")
                // A whole-screen read that is superseded while the body is prepared must not
                // wait for, or send, an upload nobody will use.
                val cloudLines = Net.countSent(sentBytes) {
                    CloudOcr.run(jpeg, CloudCrop.backScale(f.width, f.height), cancelled = { w.isCancelled })
                }
                CompletableFuture.completedFuture(Read(withAppText(cloudLines), LocalOcr.Counts()))
            } else linesWithin(w) { !w.isCancelled }.thenApplyAsync({ read -> read ?: run {
                // The read failed or timed out: read the frame again, on the interactive pool so
                // the OCR does not wait behind background work and never runs on the main thread
                // the timeout is settled on.
                val c = LocalOcr.Counts()
                Read(withAppText(frames.withPixels { TallOcr.run(it, 1600, appSkip, { w.isCancelled }, c) }), c)
            } }, App.work)
        }) { r ->
            r.onSuccess { read ->
                // "Reading text" is over, and it replaced the hint shown before it.
                activity.results.removeAllViews()
                setupHint()
                got(read, activity.getString(R.string.ov_ms_sent, SystemClock.elapsedRealtime() - t0,
                    Formatter.formatShortFileSize(activity, sentBytes.get())))
            }.onFailure { activity.fail(it) { withScreenText(partial, next) } }
        }
        // The notice is a Snackbar, so it is visible even when the panel stays down.
        noteCloudBlocked(long)
    }

    /** Lines worth translating: not in the captured status bar, and containing real words. */
    fun translatable(input: List<TextLine>): List<TextLine> = TextGeometry.translatable(input, activity.statusBarH)

    /**
     * [lines] read from [area] (a region of the frame) cut to what the selection border [sel]
     * shows: lines at least 60 % inside it vertically, cut to the characters inside it.
     */
    fun inside(lines: List<TextLine>, area: Rect, sel: Rect): List<TextLine> =
        TextGeometry.inside(lines, area.toPixelRect(), sel.toPixelRect())

    fun release() {
        preReadWork?.cancel()
        preReadWork = null
        screenRead?.cancel(true)
        screenRead = null
        // The accessibility read runs briefly on App.io but would still merge text into a
        // closing overlay's state; cancel it with the rest.
        appRead?.cancel(true)
        appRead = null
        // The overlay session's reads are over: free Quesel OCR's pooled buffers (models stay loaded).
        QueselOcr.trimAsync()
    }

}
