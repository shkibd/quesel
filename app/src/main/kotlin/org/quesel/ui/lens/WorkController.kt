package org.quesel.ui.lens

import org.quesel.App
import org.quesel.Work
import org.quesel.net.Cancellation
import org.quesel.runSafely
import org.quesel.ui.LensActivity
import org.quesel.ui.SelectionAreas
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException

/**
 * The overlay's one background-work helper: a task runs on the frame-pinned user-waiting pool
 * inside the current [Generation], its result is delivered only while that generation is alive, and a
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
        activity.frames.onWork {
            val r = runSafely { task(work) }
            App.ui { if (!work.isCancelled && !activity.isDestroyed) { busy(false, null); done(r) } }
        }
    }

    /**
     * [work] whose answer may arrive after its worker task: [task] returns a future and the
     * busy state ends when that future does. The worker thread is released at the return, so a
     * task waiting for the screen pre-read does not hold one of the two background threads;
     * the caller's own cancellation still discards a result that is no longer wanted.
     */
    fun <T : Any> workFuture(label: String?, task: (Work) -> CompletableFuture<T>,
                             watch: List<SelectionAreas.Area> = emptyList(), done: (Result<T>) -> Unit) {
        val work = activity.gen.next()
        activity.busyAreas = watch
        busy(true, label)
        activity.frames.onWork {
            runSafely { task(work) }.onSuccess { future ->
                future.whenComplete { value, error ->
                    val result = when {
                        error != null -> Result.failure(unwrap(error))
                        value != null -> Result.success(value)
                        // A future completed with null despite T: treat it as the failure it is.
                        else -> Result.failure(IllegalStateException())
                    }
                    App.ui { if (!work.isCancelled && !activity.isDestroyed) { busy(false, null); done(result) } }
                }
            }.onFailure { e ->
                App.ui { if (!work.isCancelled && !activity.isDestroyed) { busy(false, null); done(Result.failure(e)) } }
            }
        }
    }

    /** The cause a future wraps, so a retry card says what happened, not "CompletionException". */
    private fun unwrap(e: Throwable): Throwable =
        if (e is CompletionException || e is ExecutionException) e.cause ?: e else e

    /**
     * [work] for a task that can stop early: [task] gets a check for whether its result is still
     * wanted, so a superseded upload does not continue after the user chose another provider or
     * closed the overlay. A result that arrives too late goes to [dropped] instead (on the UI
     * thread), so a task that registered something, such as a chat hand-over, can undo it.
     */
    fun <T> guarded(label: String?, task: (cancellation: Cancellation) -> T,
                    watch: List<SelectionAreas.Area> = emptyList(), dropped: (T) -> Unit = {},
                    done: (Result<T>) -> Unit) {
        val work = activity.gen.next()
        activity.busyAreas = watch
        busy(true, label)
        activity.frames.onWork {
            val cancellation = Cancellation { work.isCancelled || activity.frames.released }
            val r = runSafely { task(cancellation) }
            App.ui {
                if (!work.isCancelled && !activity.isDestroyed) { busy(false, null); done(r) }
                else r.onSuccess(dropped)
            }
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
        // A new run never shows the previous answer: its card, the Copy action that belongs to
        // it and its text would otherwise sit under the new rectangle while this run works.
        if (on) { activity.results.removeAllViews(); if (label != null) activity.renderer.note(label) } // inflates the panel
        if (activity.sheetReady) activity.progress.visibility = if (on) android.view.View.VISIBLE else android.view.View.INVISIBLE
        activity.lens.busy = on; activity.busyNow = on; syncReading()
    }

    /** The reading light/scan: only in Text mode, while the screen is still being read. */
    fun syncReading() {
        activity.lens.reading = activity.lens.modes.text && !activity.lens.modes.translate &&
            (activity.busyNow || activity.reader.isReading)
    }
}
