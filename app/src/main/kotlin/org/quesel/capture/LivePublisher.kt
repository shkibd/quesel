package org.quesel.capture

import org.quesel.App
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
    private val shown = arrayOfNulls<LensView.Overlay>(count)
    private var posted = false
    private var finished = false

    /** Adds block [i]; a partial set is drawn at the next frame, the finished set by the caller. */
    fun publish(i: Int, block: LensView.Overlay) {
        App.ui {
            if (finished || !current()) return@ui
            shown[i] = block
            if (posted) return@ui
            posted = true
            postFrame {
                posted = false
                if (!finished && current()) show(shown.filterNotNull())
            }
        }
    }

    /** Drops a pending partial redraw: the caller now applies the frame's final answer (or none). */
    fun finish() { App.ui { finished = true } }
}
