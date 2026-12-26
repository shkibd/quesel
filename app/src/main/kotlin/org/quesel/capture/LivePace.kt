package org.quesel.capture

import android.os.Handler
import android.os.SystemClock

/**
 * When live translation takes its next picture. On Android 14+ ([window] shots, which show no
 * overlay of Quesel's) as soon as the platform allows while something changes, slowing down while
 * the screen stays the same; any reported change brings the pace back. Older versions shoot only
 * once the screen changed ([dirty]). Main thread only; nothing is taken while it [waits].
 */
internal class LivePace(private val handler: Handler, private val window: Boolean, private val waits: () -> Boolean, private val shoot: () -> Unit) {
    /** The screen may have changed since the last picture. */
    var dirty = true
    /** The change was a scroll or a new page, worth a quick picture; plain content changes wait. */
    private var quick = false
    private var lastAt = 0L
    /** When the app last opened another page or window. */
    private var turnedAt = -TURN_MS
    /** Pictures in a row that showed nothing new. */
    private var unchanged = 0
    private var planned: Runnable? = null

    /** A picture is being taken now. */
    fun taken() { dirty = false; quick = false }

    fun shot() { lastAt = SystemClock.elapsedRealtime(); barredAt = 0L }

    /** Since when no picture may be taken, or 0. */
    private var barredAt = 0L

    /** Something is on the screen that must not be captured: looks again soon; false when that lasts too long. */
    fun barred(starting: Boolean): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (barredAt == 0L) barredAt = now
        if (now - barredAt > (if (starting) BARRED_START_MS else BARRED_MS)) return false
        dirty = true
        next(BARRED_MS / 6)
        return true
    }

    fun found(news: Boolean) { unchanged = if (news) 0 else unchanged + 1 }

    /** What is known of the screen is not enough: the next picture as soon as it can be. */
    fun soon() { dirty = true; quick = true; unchanged = 0 }

    /** Whether a picture taken at [time] may still show the page that is leaving. */
    fun early(time: Long) = time - turnedAt < TURN_MS

    /** Plans the next picture, after [delay] or what the pace asks for. */
    fun next(delay: Long? = null) {
        if (waits() || (!window && !dirty)) return
        cancel()
        val gap = when {
            quick || window && unchanged == 0 -> Shots.QUICK_MS
            window -> minOf(IDLE_MS, INTERVAL_MS * unchanged)
            else -> contentGap()
        }
        val wait = delay ?: (gap - (SystemClock.elapsedRealtime() - lastAt)).coerceAtLeast(LEAST_MS)
        planned = Runnable { planned = null; shoot() }.also { handler.postDelayed(it, wait) }
    }

    /** A change that may be a new page or only a blinking cursor: soon at first, then ever later while nothing was new. */
    private fun contentGap() = minOf(CONTENT_GAP_MS, FIRST_GAP_MS shl minOf(unchanged, 3))

    /** The app reported a change; [settled] waits for a burst of them (a page that loads) to end. */
    fun changed(settled: Boolean) {
        dirty = true
        if (settled) { quick = true; unchanged = 0; turnedAt = SystemClock.uptimeMillis() }
        if (waits()) return // what is being waited for plans the next one
        if (window && !settled) {
            // The timer had slowed down on a still screen: back to the normal pace.
            if (unchanged > 0) { unchanged = 0; next() }
            return
        }
        val since = SystemClock.elapsedRealtime() - lastAt
        when {
            // Each event of a burst moves it back, so it is taken once the burst ends.
            settled -> next(maxOf(SETTLE_MS, Shots.QUICK_MS - since))
            planned != null -> Unit // steady changes must not delay it
            else -> next(maxOf(SETTLE_MS, contentGap() - since))
        }
    }

    /** The app was touched, which may move its content without a report. */
    fun touched() { if (!window) unchanged = 0; changed(settled = false) }

    fun cancel() { planned?.let(handler::removeCallbacks); planned = null }

    private companion object {
        /** The pace of window shots on a screen that stays the same, slower each time up to [IDLE_MS]. */
        const val INTERVAL_MS = 700L
        /** Still screens: any change the app reports brings the normal pace back at once. */
        const val IDLE_MS = 15000L
        const val SETTLE_MS = 200L
        const val CONTENT_GAP_MS = 3000L
        const val FIRST_GAP_MS = 600L
        const val LEAST_MS = 50L
        /** A window that is being drawn is known again well within this. */
        const val BARRED_MS = 1200L
        /** Quesel's own overlay takes longer to leave the screen, above all in a process that just started. */
        const val BARRED_START_MS = 4000L
        /** Another page is on the screen this long after the app reported it, whatever its animation. */
        const val TURN_MS = 600L
    }
}
