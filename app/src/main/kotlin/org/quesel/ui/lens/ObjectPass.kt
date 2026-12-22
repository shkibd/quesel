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

/**
 * The objects on this overlay's frozen screen. While nothing is selected, a background pass looks
 * for them and gives the lens the outlines to glow; a selection, a mode or closing the overlay
 * stops it, and it goes on where it was once the overlay is idle again. A tap asks [at] and
 * reuses what the pass has found. Nothing is downloaded or uploaded here.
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
    private var opened = false
    private var done = false
    private var pass: Work? = null

    /** Allows the pass once the opening read has ended, so that the text is never later because of it. */
    fun start() = activity.reader.afterPreRead {
        App.ui { if (!activity.isDestroyed) { opened = true; mark() } }
    }

    /** Starts the pass or goes on with it, when the overlay is idle and there is something left to find. */
    fun mark() {
        val outlines = screen ?: return
        if (!opened || done || pass?.isCancelled == false || !wanted()) return
        // A selection, a mode and closing the overlay all end the current generation, and this with it.
        val work = activity.gen.current().child()
        pass = work
        val minSide = activity.dp(48).toFloat()
        frames.onWorker {
            val result = runSafely { look(outlines, work, minSide) }
            if (BuildConfig.DEBUG && result.isFailure) android.util.Log.w("Quesel", "object outlines failed", result.exceptionOrNull())
            // After a failure too: trying again on the same screen would only fail again.
            if (result.getOrDefault(true)) work.post { done = true }
        }
    }

    /** Leaves the processor to a tap; [mark] goes on later. */
    fun pause() { pass?.cancel() }

    private fun wanted() = Prefs.smartSelect && Prefs.markObjects && activity.lens.selection == null &&
        !activity.lens.modes.text && !activity.lens.modes.translate && Outlines.ready

    /** True when the whole screen has been looked at, false when stopped before. */
    private fun look(outlines: ScreenOutlines, work: Work, minSide: Float): Boolean = frames.withPixels { img ->
        val t0 = SystemClock.elapsedRealtime()
        var more = outlines.open(img)
        if (more) Runtime.use {
            val net = Outlines.net()
            var early = outlines.cluesAsked
            while (more && !work.isCancelled) {
                more = outlines.step(net, img)
                // Most objects are known by now; looking for the rest takes longer than getting here did.
                if (more && !early && outlines.cluesAsked) {
                    early = true
                    show(outlines, work, minSide)
                    if (BuildConfig.DEBUG) android.util.Log.d("Quesel", "objects: first after ${SystemClock.elapsedRealtime() - t0} ms")
                }
            }
        }
        if (BuildConfig.DEBUG) android.util.Log.d("Quesel",
            "objects: ${if (more) "stopped" else "done"} after ${outlines.asked} questions, ${SystemClock.elapsedRealtime() - t0} ms")
        if (!more) show(outlines, work, minSide)
        !more
    }

    private fun show(outlines: ScreenOutlines, work: Work, minSide: Float) {
        val found = outlines.marks(minSide)
        work.post { if (!activity.isDestroyed) activity.lens.objectMarks.set(found) }
    }

    /**
     * The object at frame pixel ([x], [y]), or null when nothing there looks like one or the
     * networks are not installed. Worker threads only. The answer improves until [deadline]
     * (elapsed real time) or until [stopped].
     */
    fun at(x: Float, y: Float, deadline: Long, stopped: () -> Boolean): ObjectOutline? {
        if (width == 0 || !Outlines.ready || stopped()) return null
        val more = { SystemClock.elapsedRealtime() < deadline && !stopped() }
        screen?.let { s -> return frames.withPixels { img -> Runtime.use { s.at(Outlines.net(), img, x, y, more) } } }
        val part = EdgeTam.window(width, height, x, y)
        val img = frames.pixelsFast(Rect(part.left, part.top, part.left + part.width, part.top + part.height))
        return Runtime.use { ScreenOutlines(img.width, img.height).at(Outlines.net(), img, x - part.left, y - part.top, more) }
            ?.movedBy(part.left, part.top)
    }

    private fun isWhole(r: Region) = r.width == width && r.height == height
}
