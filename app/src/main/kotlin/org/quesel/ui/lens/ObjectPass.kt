package org.quesel.ui.lens

import android.graphics.Rect
import android.os.SystemClock
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.Work
import org.quesel.core.capture.CaptureKind
import org.quesel.core.geom.Box
import org.quesel.core.geom.Region
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.vision.ObjectOutline
import org.quesel.core.vision.ScreenOutlines
import org.quesel.ml.Outlines
import org.quesel.ml.Runtime
import org.quesel.runSafely
import org.quesel.ui.LensActivity
import org.quesel.ui.dp
import java.util.concurrent.CompletableFuture

/**
 * The objects on this overlay's frozen screen. The network that finds them runs once, as soon as the
 * overlay opens, and its outlines glow. Once the text is read too, the second network prepares for
 * taps that the first has no answer to. A selection, a mode or closing the overlay stops this, and
 * it goes on where it was once the overlay is idle again. A tap asks [at], which reuses what has
 * been found. Nothing is downloaded or uploaded here.
 *
 * All of it runs on the fast cores ([Outlines.onFastCores]): a tap may wait for it, and the opening
 * read keeps the other cores busy.
 *
 * The state belongs to the main thread; [ScreenOutlines] is shared with the workers.
 */
internal class ObjectPass(private val activity: LensActivity) {
    private val frames get() = activity.frames
    private val width = activity.frames.frame?.width ?: 0
    private val height = activity.frames.frame?.height ?: 0
    /** The whole screen's outlines; null for a shape the network cannot see whole (landscape, a long screenshot). */
    private val screen: ScreenOutlines? =
        if (frames.kind == CaptureKind.SCREEN && width > 0 && isWhole(ScreenOutlines.window(width, height, 0f, 0f))) ScreenOutlines(width, height) else null
    /** Set once the opening read has ended: what only some taps need waits for it, so as not to delay the text. */
    @Volatile private var textRead = false
    @Volatile private var tapped = false
    private var started = false
    private var done = false
    private var pass: Work? = null
    /** Whether the lens has the outlines; set with them, because a tap can still stop them on their way there. */
    @Volatile private var shown = false
    /**
     * Done once the opening read may start: finding the objects goes first, because side by side
     * both take as long as one after the other and a tap would wait for both.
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
        if (activity.lens.selection == null) activity.lens.objectMarks.clearInside()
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
            if (work.isCancelled && !tapped) return@use false
            Outlines.load()
            val net = Outlines.net()
            outlines.prepare(net, img)
            if (pictures && Prefs.markObjects && !shown && !work.isCancelled) {
                val found = outlines.marks(img, minSide, net.workers)
                work.post { if (!activity.isDestroyed) { activity.lens.objectMarks.set(found); shown = true } }
                if (BuildConfig.DEBUG) android.util.Log.d("Quesel", "objects: ${found.size} after ${SystemClock.elapsedRealtime() - t0} ms")
            }
            // Inside withPixels: the read finds the copy of the screen still there.
            startRead()
            if (!textRead || work.isCancelled) return@use false
            Outlines.load(taps = true)
            outlines.warm(net, img)
            if (BuildConfig.DEBUG) android.util.Log.d("Quesel", "objects: ready for any tap after ${SystemClock.elapsedRealtime() - t0} ms")
            !work.isCancelled
        }
    }

    /** Lets the opening read go; a tap that waited for the same work gets its answer first. */
    private fun startRead() {
        if (first.isDone) return
        if (tapped) App.main.postDelayed({ first.complete(Unit) }, TAP_FIRST_MS) else first.complete(Unit)
    }

    /**
     * The object at frame pixel ([x], [y]), or null when nothing there looks like one or the
     * networks are not installed. Worker threads only.
     */
    fun at(x: Float, y: Float, stopped: () -> Boolean): ObjectOutline? {
        if (width == 0 || !Outlines.ready || stopped()) return null
        return Outlines.onFastCores { ask(x, y) { !stopped() } }
    }

    /** The object that [circle] (frame pixels) was drawn around, or null as for [at]. Worker threads only. */
    fun inside(circle: Box, stopped: () -> Boolean): ObjectOutline? {
        if (width == 0 || !Outlines.ready || stopped()) return null
        return Outlines.onFastCores {
            around(circle.centerX, circle.centerY) { s, img, left, top ->
                s.inside(Outlines.net(), img, Box(circle.left - left, circle.top - top, circle.right - left, circle.bottom - top)) { !stopped() }
            }
        }
    }

    /**
     * Marks the smaller objects in the circled [region] (frame pixels), of which [chosen] is the one
     * it is about. What the look at the whole screen found comes first; a closer look at the region
     * alone then finds what was too small there. [work] is the circle's: the next gesture ends it.
     */
    fun parts(region: Box, chosen: Box?, work: Work) {
        if (width == 0 || !Prefs.markObjects || !Outlines.ready) return
        val minSide = activity.dp(12).toFloat()
        frames.onWork {
            if (work.isCancelled) return@onWork
            runSafely {
                Outlines.onFastCores {
                    fun show(found: List<ObjectOutline>) = work.post { if (!activity.isDestroyed) activity.lens.objectMarks.inside(region, found) }
                    val far = screen?.let { s -> frames.withPixels { img -> Runtime.use { s.parts(Outlines.net(), img, region, chosen, minSide) } } }.orEmpty()
                    if (far.isNotEmpty()) show(far)
                    val part = around(region)
                    if (work.isCancelled || screen != null && part.width * part.height > CLOSER * width * height) return@onFastCores
                    val img = frames.pixelsFast(Rect(part.left, part.top, part.left + part.width, part.top + part.height))
                    fun moved(b: Box) = Box(b.left - part.left, b.top - part.top, b.right - part.left, b.bottom - part.top)
                    val near = Runtime.use { ScreenOutlines(img.width, img.height).parts(Outlines.net(), img, moved(region), chosen?.let(::moved), minSide) }
                        .map { it.movedBy(part.left, part.top) }
                    if (BuildConfig.DEBUG) android.util.Log.d("Quesel", "objects: ${far.size}, closer ${near.size} in the circle")
                    // The closer look is the better one, but may miss what only the whole picture explains.
                    val all = near + far.filter { f -> near.none { it.box.iou(f.box) > SAME || it.box.contains(f.box.centerX, f.box.centerY) || f.box.contains(it.box.centerX, it.box.centerY) } }
                    if (all.isNotEmpty()) show(all)
                }
            }.onFailure { if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "objects in the circle failed", it) }
        }
    }

    /** The part of the frame to look at for [region]: with some of what is around it, in a shape the network sees undistorted. */
    private fun around(region: Box): Region {
        val h = maxOf(region.height * MORE, region.width * MORE * SHAPE).toInt().coerceAtMost(height)
        val w = maxOf(region.width * MORE, h / SHAPE).toInt().coerceAtMost(width)
        return Region((region.centerX - w / 2f).toInt().coerceIn(0, width - w), (region.centerY - h / 2f).toInt().coerceIn(0, height - h), w, h)
    }

    private fun ask(x: Float, y: Float, wanted: () -> Boolean): ObjectOutline? =
        around(x, y) { s, img, left, top -> s.at(Outlines.net(), img, x - left, y - top, wanted) }

    /** Runs [find] on the whole screen, or on the part around ([x], [y]) of an image too long or too wide for the networks. */
    private fun around(x: Float, y: Float, find: (ScreenOutlines, ArgbImage, Int, Int) -> ObjectOutline?): ObjectOutline? {
        screen?.let { s -> return frames.withPixels { img -> Runtime.use { find(s, img, 0, 0) } } }
        val part = ScreenOutlines.window(width, height, x, y)
        val img = frames.pixelsFast(Rect(part.left, part.top, part.left + part.width, part.top + part.height))
        return Runtime.use { find(ScreenOutlines(img.width, img.height), img, part.left, part.top) }?.movedBy(part.left, part.top)
    }

    private fun isWhole(r: Region) = r.width == width && r.height == height

    private companion object {
        const val TAP_FIRST_MS = 150L
        /** A circle around more than this share of the screen gains nothing from a closer look. */
        const val CLOSER = 0.6f
        const val MORE = 1.15f
        /** Height by width, between what the network takes as it is. */
        const val SHAPE = 1.6f
        const val SAME = 0.6f
    }
}
