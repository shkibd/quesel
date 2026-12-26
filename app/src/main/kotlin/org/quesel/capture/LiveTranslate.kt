package org.quesel.capture

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.live.LiveScreen
import org.quesel.core.live.ScreenChange
import org.quesel.core.live.Sight
import org.quesel.core.ocr.Ncnn
import org.quesel.ml.NeedsModelException
import org.quesel.ml.QueselOcr
import org.quesel.runSafely

/**
 * Live screen translation: screenshots, then on device reads and translates what is new and draws
 * it over the original places in a transparent, non-touchable accessibility overlay. Texts move
 * along with the content they belong to ([LiveScreen] from picture to picture, [LiveScroll] in
 * between), so a scroll or a zoom costs only the reading of what came in.
 * It stops when the user closes it, the screen turns off, the phone locks, an excluded app is
 * visible, the service is rebound, or after ten minutes. Frames live in RAM only; nothing leaves.
 * Android 14+ captures only the app's window, a few times a second while something moves; older
 * versions can capture the whole display only, for which Quesel's own windows have to leave the
 * screen for a moment, so they shoot once a reported change has settled.
 */
class LiveTranslate(private val svc: EdgeService, private var origin: LiveControl.Origin? = null) {
    private val handler = App.main
    private val wait = OverlayWait(handler)
    private val wm = svc.getSystemService(WindowManager::class.java)
    /** Read from the pools; written on the main thread. */
    @Volatile private var run = false
    private var overlay: LiveLayer? = null
    private var control: LiveControl? = null
    private val windowShots = android.os.Build.VERSION.SDK_INT >= 34
    /** The screen may have changed since the last shot (older Android: shots only then). */
    private var dirty = true
    /** The language picker is open: no shots, which would contain it. */
    private var paused = false
    /** A fixed source language chosen in the picker; null identifies each block. */
    private var source: String? = null
    /** The change was a scroll or a new window, worth a quick shot; plain content changes wait. */
    private var quick = false
    private var processing = false
    private var lastShotAt = 0L
    /** Shots in a row that found nothing new: the timer, or the answer to small changes, slows down. */
    private var unchanged = 0
    private var next: Runnable? = null
    /** Counts what makes every frame and reading under way worthless; read from the pools. */
    @Volatile private var gen = 0
    /** Counts readings: one that is given up must not go on. */
    @Volatile private var reading = 0

    private val frames = LiveFrames()
    private val reader = LiveReader(svc)
    private val scroll = LiveScroll()
    /** Everything known about the screen, and the frame it was last compared with; main thread only. */
    private val screen = LiveScreen<LiveText>()
    private var last: LiveFrame? = null
    private val loc = IntArray(2)

    private val timeout = Runnable { if (run) stop(svc.getString(R.string.ov_live_stopped_timeout)) }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF) stop(reason = null)
        }
    }
    /** Registered in [start] only after the call succeeded; unregistered in [stop]. */
    private var screenOffOn = false

    /** Starts the mode; false when its overlay or control could not be shown, so it must not run unseen. */
    fun start(): Boolean {
        if (run) return true
        val view = LiveLayer(svc)
        val lp = OverlayWindow.params(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            touchable = false, gravity = Gravity.TOP or Gravity.START,
        )
        if (logged("live translation overlay") { wm.addView(view, lp) }.isFailure) {
            releaseOrigin()
            return false
        }
        overlay = view
        val c = LiveControl(svc, onLanguage = { pickLanguage() }, onClose = { stop(svc.getString(R.string.ov_live_stopped)) },
            onOutside = ::onTouched)
        control = c
        val from = origin
        origin = null
        if (!c.show(label(), from)) {
            logged("live translation overlay") { wm.removeViewImmediate(view) }
            overlay = null
            c.destroy(); control = null
            return false
        }
        run = true
        // A receiver that cannot be registered costs the screen-off stop, so it is logged.
        screenOffOn = logged("live translation screen-off receiver") {
            // The system still delivers its own protected broadcasts to a receiver that is not
            // exported; nothing else needs to reach it (the same as LockWatch).
            ContextCompat.registerReceiver(svc, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        handler.postDelayed(timeout, TIMEOUT_MS)
        wait.start { if (run) tick() }
        return true
    }

    /** The island picture belongs to a mode that will not start; the overlay keeps its UI. */
    private fun releaseOrigin() = origin?.let { o ->
        o.shown = null; o.picture?.recycle()
    }.also { origin = null }

    /** The open language picker, dismissed with the mode. */
    private var picker: android.app.Dialog? = null

    private fun label() = org.quesel.core.mt.MtLanguages.pairLabel(source, Prefs.targetLang)

    /** The floating bar's language picker, over the running app; shots wait while it is open. */
    private fun pickLanguage() {
        val c = control ?: return
        paused = true
        picker = org.quesel.ui.LanguagePicker.show(c.context, "local", source, overlay = true, dismissed = {
            picker = null
            paused = false
            if (run) schedule(0)
        }) { src, target ->
            if (!run) return@show
            if (target != null) { if (target != Prefs.targetLang) warnedMissing = false; Prefs.put("target_lang", target) } else source = src
            control?.setLabel(label())
            // Everything on screen is translated again into the new pair.
            forget(); dirty = true
        }
    }

    private fun tick() {
        if (!run || processing || paused) return
        if (!windowShots && !dirty) return
        if (EdgeService.instance !== svc) { stop(svc.getString(R.string.ov_live_stopped_restarted)) ; return }
        // A lock with the screen still on sends no ACTION_SCREEN_OFF.
        if (svc.keyguardLocked()) { stop(svc.getString(R.string.ov_live_stopped_locked)) ; return }
        if (svc.excludedOnScreen()) { barred(); return }
        processing = true
        dirty = false; quick = false
        val my = gen
        if (windowShots) svc.takeAppWindowShot(Shots.QUICK_MS) { bmp, bounds, code -> onShot(bmp, bounds, code, my) }
        else svc.takeShot(gap = Shots.QUICK_MS) { bmp, code -> onShot(bmp, null, code, my) }
    }

    /**
     * An excluded app is on screen, or a window that is just being drawn and cannot be told yet,
     * which counts as one. Nothing is captured and the translations leave; the mode ends unless
     * the screen turns out to be fine a moment later.
     */
    private fun barred() {
        val now = SystemClock.elapsedRealtime()
        if (barredAt == 0L) barredAt = now
        if (now - barredAt > (if (last == null) BARRED_START_MS else BARRED_MS)) { stop(svc.getString(R.string.ov_live_stopped_excluded)); return }
        overlay?.away = true
        dirty = true
        schedule(BARRED_MS / 6)
    }
    /** Since when [barred], or 0. */
    private var barredAt = 0L

    /** [window]: the captured window on screen; null for a whole-display shot. */
    private fun onShot(bmp: Bitmap?, window: Rect?, code: Int, my: Int) {
        if (!run) { bmp?.recycle(); ended(); return }
        if (bmp == null) {
            processing = false
            if (code == Shots.LOCKED) stop(svc.getString(R.string.ov_live_stopped_locked))
            else if (code == Shots.EXCLUDED) barred()
            else if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) stop(svc.getString(R.string.ov_live_stopped_secure))
            else { dirty = true; schedule(500) }
            return
        }
        // Check before the pixel copy: the screen can change while the shot is taken.
        if (svc.excludedOnScreen()) { bmp.recycle(); processing = false; barred(); return }
        barredAt = 0L
        lastShotAt = SystemClock.elapsedRealtime()
        val at = SystemClock.uptimeMillis() - SHOT_MS
        // Window geometry is read here, on the main thread: the worker gets plain numbers.
        loc[0] = 0; loc[1] = 0; overlay?.getLocationOnScreen(loc)
        val bounds = window ?: wm.maximumWindowMetrics.bounds
        val dx = -loc[0].toFloat(); val dy = -loc[1].toFloat()
        // The status bar's clock and carrier are no news and are not translated.
        val skip = (TOP_DP * svc.resources.displayMetrics.density - bounds.top).toInt()
        val before = last?.sight
        App.work.execute {
            val t0 = SystemClock.elapsedRealtime()
            val frame = if (run && my == gen) frames.of(bmp, bounds, window != null, dx, dy, skip, at) else { bmp.recycle(); null }
            val change = frame?.let { f -> before?.let { ScreenChange.between(it, f.sight) } ?: ScreenChange.first(f.sight) }
            if (BuildConfig.DEBUG && change != null) Log.d("Quesel", "live: compared in ${SystemClock.elapsedRealtime() - t0} ms, ${(change.share * 100).toInt()} % new, " +
                change.motions.joinToString { "x%.2f %+.0f %+.0f".format(it.scale, it.dx, it.dy) })
            App.ui {
                if (frame != null && change != null && run && my == gen) seen(frame, change) else if (frame != null) frames.done(frame)
                ended()
            }
        }
    }

    private fun ended() { processing = false; if (run) schedule() else frames.release() }

    /** The screen as it was when [frame] was taken: move what is known, then read what is new. */
    private fun seen(frame: LiveFrame, change: ScreenChange) {
        unchanged = if (change.news.isEmpty() && change.motions.all { it.still }) unchanged + 1 else 0
        if (screen.outdated(change)) { reading++; screen.failed(retry = true) }
        screen.changed(change)
        scroll.seen(frame, change)
        last = frame
        draw()
        val now = SystemClock.uptimeMillis()
        // Moving under a finger without a word from the app: look until it rests.
        if (now - touchedAt < TOUCH_MS && now - scroll.lastAt > TOUCH_MS && (change.share > MUCH || change.motions.any { !it.still })) dirty = true
        val job = if (now - scroll.lastAt < LiveScroll.SETTLE_MS && now - readAt < LONGEST_MS) null else screen.next(now)
        if (job == null) { frames.done(frame); return }
        readAt = now
        read(LiveReader.Page(frame, change, job, screen.blocks.map { it.value.source }, source))
    }
    @Volatile private var readAt = 0L

    private fun read(page: LiveReader.Page) {
        val my = gen; val mine = ++reading
        val stale = { !run || my != gen || mine != reading }
        App.bg.execute {
            val result = runSafely {
                reader.read(page, moved = { scroll.lastAt > page.frame.at }, cancelled = stale) { if (!stale()) { screen.add(it); draw() } }
            }
            if (BuildConfig.DEBUG) Log.d("Quesel", "live: read ${page.job.areas.size} areas in ${SystemClock.uptimeMillis() - readAt} ms: ${result.getOrElse { it.javaClass.simpleName }}")
            App.ui {
                frames.done(page.frame)
                if (!run) frames.release()
                if (stale()) return@ui
                result.onSuccess { read -> if (read) screen.done() else { screen.failed(retry = true); dirty = true } }.onFailure { e ->
                    // A language without an installed model must not end the mode: leave these
                    // texts untranslated, say so once, and wait for the screen to change.
                    if (e is NeedsModelException) {
                        if (e.message != null && screen.reading) screen.done()
                        if (!warnedMissing) { warnedMissing = true; Toast.makeText(svc, e.message ?: svc.getString(R.string.ov_no_offline_mt), Toast.LENGTH_LONG).show() }
                    } else { screen.failed(retry = false); warn("live translation", e) }
                }
                draw()
                // What came in meanwhile was not read yet.
                if (screen.waiting) { unchanged = 0; dirty = true; schedule() }
            }
        }
    }

    /** Puts every translated text where its content was in the last frame, plus what was scrolled since. */
    private fun draw() {
        val f = last ?: return
        overlay?.show(screen.blocks.filter { it.readable }.mapNotNull { b ->
            b.value.text?.let { LiveLayer.Item(f.place(b.value.look, it, b.motion), b.shown?.let(f::place)) }
        }, scroll.area?.let(::here), scroll.x, scroll.y)
        if (SystemClock.uptimeMillis() - scroll.lastAt > REST_MS) overlay?.away = scroll.lost
    }

    /** A place on the screen in the overlay view's coordinates. */
    private fun here(r: Rect): RectF { loc[0] = 0; loc[1] = 0; overlay?.getLocationOnScreen(loc); return RectF(r).apply { offset(-loc[0].toFloat(), -loc[1].toFloat()) } }

    /** The scroll stopped: the texts are back at once, before the next frame. */
    private val rest = Runnable { overlay?.away = scroll.lost }

    /** Nothing of the screen is known any more. */
    private fun forget() { gen++; screen.clear(); last = null; scroll.clear(); overlay?.show(emptyList(), null, 0f, 0f) }

    /**
     * The next shot: on Android 14+ as soon as the platform allows while something moves, slowing
     * down to [IDLE_MS] while the screen stays the same (any reported change brings it back); on
     * older versions only once the screen changed ([dirty]), after [delay] or the interval.
     */
    private fun schedule(delay: Long? = null) {
        if (!run || (!windowShots && !dirty && delay == null)) return
        next?.let { handler.removeCallbacks(it) }
        val gap = when {
            windowShots && unchanged == 0 -> Shots.QUICK_MS
            windowShots -> minOf(IDLE_MS, INTERVAL_MS * unchanged)
            quick -> Shots.QUICK_MS
            else -> contentGap()
        }
        val wait = delay ?: (gap - (SystemClock.elapsedRealtime() - lastShotAt)).coerceAtLeast(50)
        next = Runnable { next = null; tick() }.also { handler.postDelayed(it, wait) }
    }

    /** A change that may be a new page or only a blinking cursor: soon at first, then ever later while nothing was new. */
    private fun contentGap() = minOf(CONTENT_GAP_MS, FIRST_GAP_MS shl minOf(unchanged, 3))

    /**
     * The app reported a change (older Android only matters: newer ones capture on a timer).
     * [settled] waits for a burst of events (a scroll, a page load) to end before the shot;
     * plain content changes (a blinking cursor, an animation) are taken at the pace of [contentGap].
     */
    fun onChanged(settled: Boolean) {
        if (!run) return
        if (windowShots) {
            // The timer had slowed down on a still screen: back to the normal pace.
            if (unchanged == 0) return
            unchanged = 0
            if (!processing && !paused) schedule()
            return
        }
        dirty = true
        if (settled) quick = true
        if (processing) return // the end of the running frame schedules the next one
        val since = SystemClock.elapsedRealtime() - lastShotAt
        when {
            // Each event of a burst moves the shot back, so it is taken once the burst ends.
            settled -> schedule(maxOf(SETTLE_MS, Shots.QUICK_MS - since))
            next != null -> Unit // a shot is already planned; steady changes must not delay it
            else -> schedule(maxOf(SETTLE_MS, contentGap() - since))
        }
    }

    /** An excluded app became visible (called from the accessibility service on a window change, maybe of Quesel's [own]). */
    fun checkExcluded(own: Boolean) {
        if (!run) return
        // Lockdown shows the lock screen with the screen on: no SCREEN_OFF arrives.
        if (svc.keyguardLocked()) stop(svc.getString(R.string.ov_live_stopped_locked))
        else if (svc.excludedOnScreen()) barred()
        // Quesel's own windows leave and come back for every shot.
        else if (!own) onChanged(settled = true)
    }

    /**
     * The app scrolled. What is drawn over it follows a slow movement; it leaves during a quick
     * one, which nobody reads and it would only lag behind, and is back where it belongs after it.
     */
    fun onScroll(e: AccessibilityEvent) {
        if (!run || !scroll.add(e)) return
        val view = overlay ?: return
        if (scroll.fast) view.away = true
        scroll.area?.let { view.move(here(it), scroll.x, scroll.y) }
        handler.removeCallbacks(rest); handler.postDelayed(rest, REST_MS)
        onChanged(settled = true)
    }

    /** The app was touched. Games, maps and picture viewers move their content without reporting it. */
    private fun onTouched() { touchedAt = SystemClock.uptimeMillis(); if (!windowShots) unchanged = 0; onChanged(settled = false) }
    private var touchedAt = 0L

    /** Another size or orientation: nothing is where it was. */
    fun onRotated() { if (run) { forget(); onChanged(settled = true) } }

    fun hideForShot() { overlay?.visibility = View.INVISIBLE; control?.hide() }

    fun showAfterShot() { if (!run) return; overlay?.visibility = View.VISIBLE; control?.showAgain() }

    private var warnedMissing = false

    fun stop(reason: String? = null) {
        if (!run) return
        run = false
        // One purge for the whole session: a purge per frame would refault every live frame.
        App.bg.execute { Ncnn.purge(); QueselOcr.trimNow() }
        // Drop the cached translations with the windows: nothing of the old screen may show again.
        forget()
        wait.cancel()
        handler.removeCallbacks(timeout); handler.removeCallbacks(rest)
        next?.let { handler.removeCallbacks(it) }
        next = null
        overlay?.let { runSafely { wm.removeViewImmediate(it) } } // already gone: harmless
        overlay = null
        control?.destroy()
        control = null
        picker?.let { runSafely { it.dismiss() } } // a window of its own; already dismissed: harmless
        picker = null
        if (screenOffOn) { runSafely { svc.unregisterReceiver(screenOff) } ; screenOffOn = false }
        if (!processing) frames.release() // a frame in flight frees the buffers when it ends
        if (reason != null) Toast.makeText(svc, reason, Toast.LENGTH_SHORT).show()
        EdgeModes.liveFinished(svc, this)
    }

    companion object {
        /** The pace of window shots on a screen that stays the same, slower each time up to [IDLE_MS]. */
        private const val INTERVAL_MS = 700L
        // Still screens: any change the app reports brings the normal pace back at once.
        private const val IDLE_MS = 15000L
        private const val SETTLE_MS = 200L
        /** No report of a scroll for this long: it stopped. A little more than the time between two. */
        private const val REST_MS = 140L
        private const val CONTENT_GAP_MS = 3000L
        private const val FIRST_GAP_MS = 600L
        /** A window that is being drawn is known again well within this. */
        private const val BARRED_MS = 1200L
        /** Quesel's own overlay takes longer to leave the screen, above all in a process that just started. */
        private const val BARRED_START_MS = 4000L
        /** A screen that never stops scrolling is read at least this often. */
        private const val LONGEST_MS = 1200L
        /** For so long after a touch the screen may still move because of it. */
        private const val TOUCH_MS = 4000L
        private const val MUCH = 0.1f
        /** From the picture to its callback. */
        private const val SHOT_MS = 30L
        private const val TIMEOUT_MS = 10 * 60 * 1000L
        private const val TOP_DP = 24
    }
}
