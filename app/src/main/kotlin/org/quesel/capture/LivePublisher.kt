package org.quesel.capture

import org.quesel.App
import org.quesel.core.ui.OverlaySlots
import org.quesel.ui.LensView

/**
 * Publishes translated blocks to the live overlay while they arrive. Assigning a block redraws
 * the whole full-screen overlay, so the blocks that finish within one animation frame are shown
 * together by one callback instead of one redraw per block.
 */
internal class LivePublisher(
    count: Int,
    private val current: () -> Boolean,
    private val postFrame: (Runnable) -> Unit,
    private val show: (List<LensView.Overlay>) -> Unit,
) {
    private val shown = OverlaySlots<LensView.Overlay>(count)
    private var posted = false
    private var finished = false

    /** Adds block [i]; a partial set is drawn at the next frame, the finished set by the caller. */
    fun publish(i: Int, block: LensView.Overlay) {
        App.ui {
            if (finished || !current()) return@ui
            shown.put(i, block)
            if (posted) return@ui
            posted = true
            postFrame {
                posted = false
                if (!finished && current()) show(shown.snapshot())
            }
        }
    }

    /**
     * Takes back every block published so far (their engine failed; a fallback may follow) and
     * clears the overlay at once. Queued after the publishes it follows, on the same thread.
     */
    fun reset() {
        App.ui {
            shown.clear()
            if (!finished && current()) show(emptyList())
        }
    }

    /** Drops a pending partial redraw: the caller now applies the frame's final answer (or none). */
    fun finish() { App.ui { finished = true } }

    /**
     * Ends the partial redraws and shows the blocks collected so far once, if any: the final
     * answer after the engine (or its fallback) has finished. A superseded run draws nothing.
     */
    fun finishAndShow() {
        App.ui {
            finished = true
            if (current() && shown.any()) show(shown.snapshot())
        }
    }
}
