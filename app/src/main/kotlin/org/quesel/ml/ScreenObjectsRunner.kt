package org.quesel.ml

import android.os.SystemClock
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.runSafely
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.vision.ObjectDetector
import org.quesel.core.vision.ScreenObjects
import org.quesel.ui.LensActivity
import org.quesel.ui.dp

/**
 * Marks the objects on the frozen screen once when the overlay opens: the tiled whole-screen
 * PicoDet pass on [App.bg], under [Runtime.use], published to the lens only while this overlay
 * lives. It never downloads: without the pack, smart selection offers it and this pass stays off.
 * Started after the opening OCR has been scheduled, so the read is not delayed.
 */
object ScreenObjectsRunner {
    fun start(activity: LensActivity) {
        if (!Prefs.smartSelect || !Prefs.markObjects || !SmartSelect.ready) return
        // The overlay's own generation: closing it (or a new frame) drops a late result.
        val work = activity.workRoot.child()
        activity.frames.onWorker {
            if (work.isCancelled) return@onWorker
            val t0 = SystemClock.elapsedRealtime()
            val result = runSafely {
                activity.frames.withPixels { img ->
                    Runtime.use {
                        val detector = ObjectDetector(Runtime.ncnn(
                            Models.file(SmartSelect.PACK, "picodet.param"),
                            Models.file(SmartSelect.PACK, "picodet.bin"),
                            threads = Runtime.threads(),
                            recognizer = false,
                        ))
                        val tiles = ScreenObjects.tiles(img.width, img.height).size
                        val found = ScreenObjects.detect(detector, img, minSide = activity.dp(48).toFloat(),
                            cancelled = { work.isCancelled })
                        if (!work.isCancelled) {
                            if (BuildConfig.DEBUG) android.util.Log.d("Quesel",
                                "objects: $tiles tiles, ${SystemClock.elapsedRealtime() - t0} ms, ${found.size} markers")
                            if (found.isNotEmpty()) work.post {
                                if (!activity.isDestroyed) activity.lens.objectMarks.set(found)
                            }
                            if (found.isNotEmpty() && ObjectOutlines.ready) outline(activity, work, img, found)
                        }
                    }
                }
            }
            if (result.isFailure) {
                if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "object markers failed", result.exceptionOrNull())
            }
        }
    }

    /** Prototype: replaces the boxes' glow with outlines that follow each object, when the outline networks are present. */
    private fun outline(activity: LensActivity, work: org.quesel.Work, img: ArgbImage, found: List<ScreenObjects.Marker>) {
        val t0 = SystemClock.elapsedRealtime()
        val result = runSafely { ObjectOutlines.trace(img, found) { work.isCancelled } }
        val loops = result.getOrNull()
        if (BuildConfig.DEBUG) {
            if (result.isFailure) android.util.Log.w("Quesel", "object outlines failed", result.exceptionOrNull())
            else android.util.Log.d("Quesel", "outlines: ${found.size} objects, ${SystemClock.elapsedRealtime() - t0} ms")
        }
        if (loops == null || work.isCancelled) return
        work.post { if (!activity.isDestroyed) activity.lens.objectMarks.setOutlines(found, loops) }
    }
}
