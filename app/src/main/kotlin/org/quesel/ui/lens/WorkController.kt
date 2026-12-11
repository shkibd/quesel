package org.quesel.ui.lens

import org.quesel.App
import org.quesel.Work
import org.quesel.runSafely
import org.quesel.ui.LensActivity
import org.quesel.ui.SelectionAreas

/**
 * The overlay's one background-work helper: a task runs on the frame-pinned worker pool inside
 * the current [Generation], its result is delivered only while that generation is alive, and a
 * replacement or teardown cannot let a stale answer change the screen. [busy] owns the progress
 * indicator and the reading light in the same place.
 */
class WorkController(private val activity: LensActivity) {
    /**
     * Runs [task] with the generation's own [Work]: it can watch cancellation, own futures it
     * starts and post callbacks that are removed when the selection is replaced or the overlay
     * closes. No caller predicts a generation number.
     */
    fun <T> work(label: String?, task: (Work) -> T, watch: List<SelectionAreas.Area> = emptyList(),
                 done: (Result<T>) -> Unit) {
        val work = activity.gen.next()
        activity.busyAreas = watch
        busy(true, label)
        activity.frames.onWorker {
            val r = runSafely { task(work) }
            App.ui { if (!work.isCancelled && !activity.isDestroyed) { busy(false, null); done(r) } }
        }
    }

    /**
     * [work] for a task that can stop early: [task] gets a check for whether its result is still
     * wanted, so a superseded upload does not continue after the user chose another provider or
     * closed the overlay.
     */
    fun <T> guarded(label: String?, task: (isCurrent: () -> Boolean) -> T,
                    watch: List<SelectionAreas.Area> = emptyList(), done: (Result<T>) -> Unit) {
        val work = activity.gen.next()
        activity.busyAreas = watch
        busy(true, label)
        activity.frames.onWorker {
            val r = runSafely { task { !work.isCancelled && !activity.frames.released } }
            App.ui { if (!work.isCancelled && !activity.isDestroyed) { busy(false, null); done(r) } }
        }
    }

    /**
     * A check that the same area, with the same region and action, is still current and the mode
     * is unchanged. A download prompt's retry uses it so its captured selection is not applied to
     * another area or to a selection the user has since changed.
     */
    fun guard(): () -> Boolean {
        val area = activity.areas.current
        val rect = area?.let { android.graphics.RectF(it.rectF) }
        val action = area?.action
        val mode = activity.lens.modes
        return {
            !activity.frames.released && activity.areas.current === area && activity.lens.modes == mode &&
                (area == null || (area.action == action && area.rectF == rect))
        }
    }

    fun busy(on: Boolean, label: String?) {
        if (on && label != null) { activity.results.removeAllViews(); activity.renderer.note(label) } // inflates the panel
        if (activity.sheetReady) activity.progress.visibility = if (on) android.view.View.VISIBLE else android.view.View.INVISIBLE
        activity.lens.busy = on; activity.busyNow = on; syncReading()
    }

    /** The reading light/scan: only in Text mode, while the screen is still being read. */
    fun syncReading() {
        activity.lens.reading = activity.lens.modes.text && !activity.lens.modes.translate &&
            (activity.busyNow || activity.reader.isReading)
    }
}
