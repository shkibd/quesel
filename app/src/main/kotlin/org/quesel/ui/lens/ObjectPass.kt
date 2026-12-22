package org.quesel.ui.lens

import android.graphics.Rect
import android.os.SystemClock
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.Work
import org.quesel.core.capture.CaptureKind
import org.quesel.core.geom.Region
import org.quesel.core.vision.EdgeTam
import org.quesel.core.vision.ObjectOutline
import org.quesel.core.vision.ScreenOutlines
import org.quesel.ml.Outlines
import org.quesel.ml.Runtime
import org.quesel.runSafely
import org.quesel.ui.LensActivity
import org.quesel.ui.dp
import java.util.concurrent.CompletableFuture

/**
 * The objects on this overlay's frozen screen. The networks' once-per-screen work runs as soon as
 * the overlay opens, so that a tap finds it done. Then, while nothing is selected, a pass looks for
 * the objects and gives the lens the outlines to glow; a selection, a mode or closing the overlay
 * stops it, and it goes on where it was once the overlay is idle again. A tap asks [at] and
 * reuses what the pass has found. Nothing is downloaded or uploaded here.
 *
 * All of it runs on the fast cores ([Outlines.onFastCores]): a tap waits for the once-per-screen
 * work, and the opening read keeps the other cores busy.
 *
 * The state belongs to the main thread; [ScreenOutlines] is shared with the workers.
 */
internal class ObjectPass(private val activity: LensActivity) {
    private val frames get() = activity.frames
    private val width = activity.frames.frame?.width ?: 0
    private val height = activity.frames.frame?.height ?: 0
    /** The whole screen's outlines; null for a shape the network cannot see whole (landscape, a long screenshot). */
    private val screen: ScreenOutlines? =
        if (frames.kind == CaptureKind.SCREEN && width > 0 && isWhole(EdgeTam.window(width, height, 0f, 0f))) ScreenOutlines(width, height) else null
    /** Set once the opening read has ended. The clues are asked about beside it, which finds most objects; the search for more waits, so as not to delay the text further. */
    @Volatile private var textRead = false
    @Volatile private var tapped = false
    private var started = false
    private var done = false
    private var pass: Work? = null
    /**
     * Done once the opening read may start: a picture's once-per-screen work goes first, because
     * side by side both take as long as one after the other and a tap would wait for both.
     */
    val first = CompletableFuture<Unit>()

    /** Called once the overlay is set up, its start mode included. */
    fun start() {
        started = true
        mark()
        if (pass == null) first.complete(Unit)
        activity.reader.afterPreRead { App.ui { if (!activity.isDestroyed) { textRead = true; mark() } } }
    }

    /** Starts the pass or goes on with it, when the overlay is idle and there is something left to do. */
    fun mark() {
        val outlines = screen ?: return
        if (!started || done || pass?.isCancelled == false || !wanted()) return
        // A selection, a mode and closing the overlay all end the current generation, and this with it.
        val work = activity.gen.current().child()
        pass = work
        tapped = false
        val early = !textRead
        val minSide = activity.dp(48).toFloat()
        frames.onWork {
            val result = runSafely { Outlines.onFastCores { look(outlines, work, minSide) } }
            startRead() // also after a failure
            if (BuildConfig.DEBUG && result.isFailure) android.util.Log.w("Quesel", "object outlines failed", result.exceptionOrNull())
            work.post {
                pass = null
                // After a failure too: trying again on the same screen would only fail again.
                done = result.getOrDefault(true)
                if (early && textRead) mark() // the read ended meanwhile
            }
        }
    }

    /** Leaves the processor to a tap; [mark] goes on later. What the tap needs too is still finished. */
    fun pause() {
        tapped = true
        pass?.cancel()
    }

    private fun wanted() = Prefs.smartSelect && activity.lens.selection == null &&
        !activity.lens.modes.text && !activity.lens.modes.translate && Outlines.ready

    /** True when there is nothing left to do on this screen, false when stopped or waiting for the opening read. */
    private fun look(outlines: ScreenOutlines, work: Work, minSide: Float): Boolean = frames.withPixels { img ->
        val t0 = SystemClock.elapsedRealtime()
        val pictures = outlines.open(img)
        // Without pictures a tap still asks (an app icon), but the text of such a screen goes first.
        if (!pictures && !textRead) return@withPixels false
        Runtime.use {
            Outlines.load()
            val net = Outlines.net()
            if (!outlines.prepare(net, img) { work.isCancelled && !tapped }) return@use false
            if (BuildConfig.DEBUG) android.util.Log.d("Quesel", "objects: ready for a tap after ${SystemClock.elapsedRealtime() - t0} ms")
            if (!pictures || !Prefs.markObjects) return@use true
            // Inside withPixels: the read finds the copy of the screen still there.
            startRead()
            var more = true
            var shown = outlines.asked
            // Until the text is read, only the clues: on a page full of text that takes seconds.
            while (more && !work.isCancelled && (textRead || !outlines.cluesAsked)) {
                more = outlines.step(net, img)
                val pause = !more || (!textRead && outlines.cluesAsked)
                if (pause || outlines.asked - shown >= SHOW_EVERY) { shown = outlines.asked; show(outlines, work, minSide) }
            }
            if (BuildConfig.DEBUG) android.util.Log.d("Quesel",
                "objects: ${if (more) "stopped" else "done"} after ${outlines.asked} questions, ${SystemClock.elapsedRealtime() - t0} ms")
            !more
        }
    }

    /** Lets the opening read go; a tap that waited for the same work gets its answer first. */
    private fun startRead() {
        if (first.isDone) return
        if (tapped) App.main.postDelayed({ first.complete(Unit) }, TAP_FIRST_MS) else first.complete(Unit)
    }

    private fun show(outlines: ScreenOutlines, work: Work, minSide: Float) {
        val found = outlines.marks(minSide)
        work.post { if (!activity.isDestroyed) activity.lens.objectMarks.set(found) }
    }

    /**
     * The object at frame pixel ([x], [y]), or null when nothing there looks like one or the
     * networks are not installed. Worker threads only. The answer improves until [deadline]
     * (elapsed real time) or until [stopped]; on a slow phone it may come a question later.
     */
    fun at(x: Float, y: Float, deadline: Long, stopped: () -> Boolean): ObjectOutline? {
        if (width == 0 || !Outlines.ready || stopped()) return null
        return Outlines.onFastCores { ask(x, y) { SystemClock.elapsedRealtime() < deadline && !stopped() } }
    }

    private fun ask(x: Float, y: Float, more: () -> Boolean): ObjectOutline? {
        screen?.let { s -> return frames.withPixels { img -> Runtime.use { s.at(Outlines.net(), img, x, y, more) } } }
        val part = EdgeTam.window(width, height, x, y)
        val img = frames.pixelsFast(Rect(part.left, part.top, part.left + part.width, part.top + part.height))
        return Runtime.use { ScreenOutlines(img.width, img.height).at(Outlines.net(), img, x - part.left, y - part.top, more) }
            ?.movedBy(part.left, part.top)
    }

    private fun isWhole(r: Region) = r.width == width && r.height == height

    private companion object {
        /** Questions between two looks at what there is to mark: new objects light up as they are found. */
        const val SHOW_EVERY = 3
        const val TAP_FIRST_MS = 150L
    }
}
