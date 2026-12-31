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
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import androidx.core.content.ContextCompat
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.live.Areas
import org.quesel.core.live.LiveScreen
import org.quesel.core.live.ScreenChange
import org.quesel.core.ocr.Ncnn
import org.quesel.ml.LocalMt
import org.quesel.ml.NeedsModelException
import org.quesel.ml.QueselOcr
import org.quesel.runSafely
import kotlin.math.abs

/**
 * Live screen translation: screenshots, then on device reads and translates what is new and draws
 * it over the original places in a transparent, non-touchable accessibility overlay. Texts belong
 * to the content under them: while an app scrolls they follow it from frame to frame where the app
 * says where it is ([LiveAnchor]), and leave where it does not (web pages, maps), to come back in
 * the right place once the next picture tells where that is ([LiveScreen]). Only what came in is read.
 * It stops when the user closes it, the screen turns off, the phone locks, an excluded app is
 * visible, the service is rebound, or after ten minutes. Frames live in RAM only; nothing leaves.
 * Android 14+ captures only the app's window, now and then also without a reported change; older
 * versions capture the whole display, with the translations on it, whose places are then filled
 * in from what is known to be under them ([LiveVeils]).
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
    /** The language picker is open: no shots, which would contain it. */
    private var paused = false
    /** A fixed source language chosen in the picker; null identifies each block. */
    private var source: String? = null
    /** The app is scrolling, or was a moment ago: a picture would be of something that is gone when it is read. */
    @Volatile private var moving = false
    private var processing = false
    private val pace = LivePace(handler, windowShots, waits = { !run || processing || paused || moving }, shoot = ::tick)
    /** Counts what makes every frame and reading under way worthless; read from the pools. */
    @Volatile private var gen = 0
    /** Counts readings: one that is given up must not go on. */
    @Volatile private var reading = 0

    private val frames = LiveFrames()
    private val offer = LiveOffer(svc, { control }, ::say, { paused = it; if (!it && run) pace.next(CLOSED_MS) }) { if (run) { forget(); pace.dirty = true; pace.next(0) } }
    private val reader = LiveReader(svc, offer::found)
    private val scroll = LiveScroll()
    private val anchor = LiveAnchor(svc, moved = ::followed, rested = ::atRest, lost = ::goesOn)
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
        LocalMt.warm(source, Prefs.targetLang)
        // A receiver that cannot be registered costs the screen-off stop, so it is logged.
        screenOffOn = logged("live translation screen-off receiver") {
            // The system still delivers its own protected broadcasts to a receiver that is not
            // exported; nothing else needs to reach it (the same as LockWatch).
            ContextCompat.registerReceiver(svc, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        handler.postDelayed(timeout, TIMEOUT_MS)
        wait.start { if (run) { anchor.find(); tick() } }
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
        // A list that cannot be shown must not leave the mode paused.
        picker = logged("live translation languages") { org.quesel.ui.LanguagePicker.show(c.context, "local", source, overlay = true, dismissed = {
            picker = null
            paused = false
            if (run) pace.next(CLOSED_MS)
        }) { src, target ->
            if (!run) return@show
            if (target != null) { if (target != Prefs.targetLang) warnedMissing = false; Prefs.put("target_lang", target) } else source = src
            control?.setLabel(label())
            // Everything on screen is translated again into the new pair.
            forget(); pace.dirty = true
        } }.onFailure { paused = false }.getOrNull()
    }

    private fun tick() {
        if (!run || processing || paused || moving) return
        // The whole display is captured: what is on it has to be known.
        val veils = if (windowShots) null else {
            val busy = (overlay?.settledAt ?: 0L) - SystemClock.uptimeMillis()
            if (busy > 0 || control?.morphing == true) { pace.next(busy.coerceIn(20, 100)); return }
            LiveVeils(overlay?.drawn().orEmpty(), svc.ownWindows())
        }
        if (EdgeService.instance !== svc) { stop(svc.getString(R.string.ov_live_stopped_restarted)) ; return }
        // A lock with the screen still on sends no ACTION_SCREEN_OFF.
        if (svc.keyguardLocked()) { stop(svc.getString(R.string.ov_live_stopped_locked)) ; return }
        if (svc.excludedOnScreen()) { barred(); return }
        processing = true
        pace.taken()
        val my = gen
        val asked = SystemClock.uptimeMillis()
        if (windowShots) svc.takeAppWindowShot(Shots.QUICK_MS) { bmp, bounds, code -> onShot(bmp, bounds, code, my, null, asked) }
        else svc.takeShot(gap = Shots.QUICK_MS, hide = false) { bmp, code -> onShot(bmp, null, code, my, veils, asked) }
    }

    /**
     * An excluded app is on screen, or a window that is just being drawn and cannot be told yet,
     * which counts as one. Nothing is captured and the translations leave; the mode ends unless
     * the screen turns out to be fine a moment later.
     */
    private fun barred() {
        if (pace.barred(starting = last == null)) overlay?.leave(null) else stop(svc.getString(R.string.ov_live_stopped_excluded))
    }

    /** [window]: the captured window on screen; null for a whole-display shot, on which [veils] were when it was [asked] for. */
    private fun onShot(bmp: Bitmap?, window: Rect?, code: Int, my: Int, veils: LiveVeils?, asked: Long) {
        if (!run) { bmp?.recycle(); ended(); return }
        if (bmp == null) {
            processing = false
            if (code == Shots.LOCKED) stop(svc.getString(R.string.ov_live_stopped_locked))
            else if (code == Shots.EXCLUDED) barred()
            else if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) stop(svc.getString(R.string.ov_live_stopped_secure))
            else { pace.dirty = true; pace.next(500) }
            return
        }
        // Check before the pixel copy: the screen can change while the shot is taken.
        if (svc.excludedOnScreen()) { bmp.recycle(); processing = false; barred(); return }
        pace.shot()
        // It scrolled meanwhile, or the picture may show translations that were drawn since: the next one tells.
        if (scrolledSince(asked) || veils != null && (overlay?.settledAt ?: 0L) > asked) { bmp.recycle(); pace.dirty = true; ended(); return }
        // Where the texts belong is known already when a row of theirs was followed all the way.
        if (anchor.active && overlay?.leftAll == false) overlay?.back()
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
            val frame = if (run && my == gen) frames.of(bmp, bounds, window != null, dx, dy, skip, at, veils) else { bmp.recycle(); null }
            val change = frame?.let { f -> before?.let { ScreenChange.between(it, f.sight) } ?: ScreenChange.first(f.sight) }
            if (BuildConfig.DEBUG && change != null) Log.d("Quesel", "live: compared in ${SystemClock.elapsedRealtime() - t0} ms, ${(change.share * 100).toInt()} % new, ${frame?.veils?.size} veils, " +
                change.motions.joinToString { "x%.2f %+.0f %+.0f".format(it.scale, it.dx, it.dy) })
            App.ui {
                if (frame != null && change != null && run && my == gen) seen(frame, change) else if (frame != null) frames.done(frame)
                ended()
            }
        }
    }

    private fun ended() { processing = false; if (run) pace.next() else frames.release() }

    /** Whether the content may be somewhere else than at [time]. The app's reports are late: a row that is followed knows better. */
    private fun scrolledSince(time: Long) = moving || !anchor.active && scroll.lastAt > time

    /** The screen as it was when [frame] was taken: move what is known, then read what is new. */
    private fun seen(frame: LiveFrame, change: ScreenChange) {
        // Another page than the one that was translated: nobody knows what is under the translations.
        if (frame.veils.any { it.under != null } && change.shareBeside(frame.veils, frame.step) > ANOTHER) { again(frame); return }
        // Another page opens, and is read afresh. The picture may still show the one before, whose
        // translations must not come back, or (of the whole display) the new one on its way in.
        if (pace.early(frame.at) && (last != null || !windowShots)) {
            val other = change.turned >= ANOTHER
            if (other) { forget(); anchor.find() }
            if (other && windowShots) seen(frame, ScreenChange.first(frame.sight)) else { pace.soon(); frames.done(frame) }
            return
        }
        if (screen.outdated(change)) { reading++; screen.failed(retry = true) }
        val before = screen.blocks.associate { it.value to it.box }
        screen.changed(change)
        // A ticker or a video moves too, but not what is written on the rest of the page.
        val moved = screen.blocks.count { b -> before[b.value]?.let { abs(it.top - b.box.top) > FAR || abs(it.left - b.box.left) > FAR } == true } * 3 > before.size
        pace.found(news = change.news.isNotEmpty() || moved)
        val told = scroll.lastAt > (last?.at ?: 0L)
        last = frame
        anchor.reset(frame.at)
        // Content that moves without a word from the app (a map, a game, a picture that is zoomed):
        // its texts wait until two pictures in a row show the same.
        if (moved && !told) { draw(); again(frame); return }
        val now = SystemClock.uptimeMillis()
        // What is to be read again must not have a translation on it in the picture.
        val veiled = frame.veils.isNotEmpty() && screen.blocks.any { b -> b.state != LiveScreen.State.KNOWN && frame.veils.any { it.under === b.value.page && Areas.covered(b.box, it.box) > 0.5f } }
        val job = if (veiled) null else screen.next(now)
        if (veiled) pace.soon()
        draw()
        overlay?.back()
        if (job == null) {
            // Places that did not rest get their turn, also when the app reports nothing more.
            if (!screen.reading && screen.waiting) pace.dirty = true
            frames.done(frame); return
        }
        readAt = now
        read(LiveReader.Page(frame, change, job, screen.blocks.map { it.value.source }, source))
    }

    /** This picture does not say where the texts belong: they leave, and the next one is taken at once. */
    private fun again(frame: LiveFrame) {
        overlay?.leave(null)
        pace.soon()
        frames.done(frame)
    }
    @Volatile private var readAt = 0L

    private fun read(page: LiveReader.Page) {
        val my = gen; val mine = ++reading
        val stale = { !run || my != gen || mine != reading }
        App.bg.execute {
            val result = runSafely {
                reader.read(page, moved = { scrolledSince(page.frame.at) }, cancelled = stale) { if (!stale()) { screen.add(it); draw() } }
            }
            if (BuildConfig.DEBUG) Log.d("Quesel", "live: read ${page.job.areas.size} areas in ${SystemClock.uptimeMillis() - readAt} ms: ${result.getOrElse { it.javaClass.simpleName }}")
            App.ui {
                frames.done(page.frame)
                if (!run) frames.release()
                if (stale()) return@ui
                result.onSuccess { read -> if (read) screen.done() else { screen.failed(retry = true); pace.dirty = true } }.onFailure { e ->
                    // A language without an installed model must not end the mode: leave these
                    // texts untranslated, say so once, and wait for the screen to change.
                    if (e is NeedsModelException) {
                        if (e.message != null && screen.reading) screen.done()
                        if (!warnedMissing) { warnedMissing = true; say(e.message ?: svc.getString(R.string.ov_no_offline_mt)) }
                    } else { screen.failed(retry = false); warn("live translation", e) }
                }
                draw()
                // What came in meanwhile was not read yet.
                if (screen.waiting) { pace.soon(); pace.next() }
            }
        }
    }

    /** Puts every translated text where its content was in the last frame, and on by what it went since. */
    private fun draw() {
        offer.seen(screen.blocks); val f = last ?: return
        // In a picture of the whole display a text to be read again has to be uncovered first.
        overlay?.show(screen.blocks.filter { it.readable && (windowShots || it.state != LiveScreen.State.WANTED) }.mapNotNull { b ->
            b.value.text?.let { f.item(b.value, it, b.motion, b.shown?.let(f::place)) }
        }, anchor.area?.let(::here), anchor.wentX, anchor.wentY)
    }

    /** A place on the screen in the overlay view's coordinates. */
    private fun here(r: Rect): RectF { loc[0] = 0; loc[1] = 0; overlay?.getLocationOnScreen(loc); return RectF(r).apply { offset(-loc[0].toFloat(), -loc[1].toFloat()) } }

    /** The content of [area] is ([x], [y]) away from where the texts were placed. */
    private fun followed(area: Rect, x: Float, y: Float) {
        if (!run) return
        if (anchor.moving) { moving = true; handler.removeCallbacks(rest) }
        overlay?.move(here(area), x, y)
    }

    private val rest = Runnable { atRest() }

    /** Something moves, and nobody can say where to: its texts leave at once, beside their place they would only be in the way. */
    private fun goesOn() {
        if (!run) return
        moving = true
        overlay?.leave((anchor.area ?: scroll.area)?.let(::here))
        handler.removeCallbacks(rest)
        // A row that is still followed tells better when it rests.
        if (!anchor.moving) handler.postDelayed(rest, REST_MS)
    }

    /** The scroll stopped: the next picture tells where the texts belong, and shows what came in. */
    private fun atRest() {
        if (!run) return
        moving = false
        pace.soon(); pace.next(0)
        if (!anchor.active) anchor.find()
    }

    /** Nothing of the screen is known any more. */
    private fun forget() { gen++; screen.clear(); last = null; scroll.clear(); anchor.clear(); offer.seen(emptyList()); overlay?.show(emptyList()) }

    /** The app's content changed. */
    fun onChanged() { if (run) pace.changed(settled = false) }

    /** An excluded app became visible (called from the accessibility service on a window change, maybe of Quesel's [own]). */
    fun checkExcluded(own: Boolean) {
        if (!run) return
        // Lockdown shows the lock screen with the screen on: no SCREEN_OFF arrives.
        if (svc.keyguardLocked()) stop(svc.getString(R.string.ov_live_stopped_locked))
        else if (svc.excludedOnScreen()) barred()
        else if (!own) {
            // Another page, a dialog, the keyboard: what was read may be covered or gone.
            overlay?.leave(null)
            anchor.find()
            pace.changed(settled = true)
        }
    }

    /**
     * The app scrolled. Its texts follow when a row of it can be followed; else they leave, and are
     * back where they belong once it rests.
     */
    fun onScroll(e: AccessibilityEvent) {
        if (!run || !scroll.add(e) { if (anchor.area == scroll.area) recycle(it) else anchor.find(it) }) return
        if (anchor.active && anchor.area == scroll.area) anchor.watch() else goesOn()
    }

    /** The app was touched. Games, maps and picture viewers move their content without reporting it. */
    private fun onTouched() { anchor.watch(); pace.touched() }

    /** Another size or orientation: nothing is where it was. */
    fun onRotated() { if (run) { forget(); anchor.find(); pace.changed(settled = true) } }

    private var warnedMissing = false
    private fun say(text: String) = Toast.makeText(svc, text, Toast.LENGTH_LONG).show()

    fun stop(reason: String? = null) {
        if (!run) return
        run = false
        // One purge for the whole session: a purge per frame would refault every live frame.
        App.bg.execute { Ncnn.purge(); QueselOcr.trimNow() }
        // Drop the cached translations with the windows: nothing of the old screen may show again.
        forget()
        anchor.close(); wait.cancel()
        handler.removeCallbacks(timeout); handler.removeCallbacks(rest)
        pace.cancel()
        overlay?.let { runSafely { wm.removeViewImmediate(it) } } // already gone: harmless
        overlay = null
        offer.close(); control?.destroy(); control = null
        picker?.let { runSafely { it.dismiss() } } // a window of its own; already dismissed: harmless
        picker = null
        if (screenOffOn) { runSafely { svc.unregisterReceiver(screenOff) } ; screenOffOn = false }
        if (!processing) frames.release() // a frame in flight frees the buffers when it ends
        if (reason != null) say(reason)
        EdgeModes.liveFinished(svc, this)
    }

    companion object {
        /** No report of a scroll for this long: it stopped. A little more than the time between two. */
        private const val REST_MS = 200L
        /** A text further from its place than this has moved, in [org.quesel.core.live.Luma]'s pixels. */
        private const val FAR = 2f
        /** A dialog of Quesel's has left the screen by then. */
        private const val CLOSED_MS = 300L
        /** So much of what is beside the translations is new: the page is another one. */
        private const val ANOTHER = 0.35f
        /** From the picture to its callback. */
        private const val SHOT_MS = 30L
        private const val TIMEOUT_MS = 10 * 60 * 1000L
        private const val TOP_DP = 24
    }
}
