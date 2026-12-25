package org.quesel.capture

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import org.quesel.Generation
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Work
import org.quesel.audio.SongFinder
import org.quesel.audio.SoundOutcome
import org.quesel.audio.SoundPhase
import org.quesel.core.capture.CaptureMode
import org.quesel.core.history.HistoryKind
import org.quesel.core.settings.AudioSourceKind
import org.quesel.history.HistoryStore
import org.quesel.runSafely
import org.quesel.ui.LensActivity
import org.quesel.ui.lens.page
import org.quesel.ui.lens.songInPanel
import org.quesel.ui.lens.webBrowserIntent

/**
 * Sound search over a live app. Most players stop when the overlay covers them, so the phone's
 * own sound and the microphone are recorded from a small bar ([LiveSoundBar]) while the app
 * underneath stays usable. Start records the picked source, Stop looks up what was heard so far. The full result needs the
 * overlay, which opens again over the current screen and takes the answer over ([Handoff]).
 *
 * It ends when the user closes it, a capture or another mode starts, the phone locks, an excluded
 * app comes up, or nobody used it for [IDLE_MS]. Main thread only.
 */
internal class LiveSound private constructor(private val svc: EdgeService, private var source: AudioSourceKind) {
    /** What the overlay shows: the [outcome] of recording [source]. */
    class Handoff(val outcome: SoundOutcome, val source: AudioSourceKind)

    private val root = Work()
    private val gen = Generation(root)
    private val bar = LiveSoundBar(svc, onSource = { source = it; touched() }, onStart = ::record, onStop = ::finish,
        onSwitch = { source = it; ready(); touched() }, onMore = ::more, onClose = { leave() })
    private var finder: SongFinder? = null
    private var outcome: SoundOutcome? = null
    /** The system's prompts must not be covered. */
    private var hiddenForPrompt = false
    private var hiddenForShot = false
    private var idle: Runnable? = null

    private fun record() {
        val from = source
        outcome = null
        val work = gen.next()
        val asks = from == AudioSourceKind.PLAYBACK || !micAllowed()
        prompt(asks)
        // An unanswered prompt must not leave a bar nobody can see.
        work.postDelayed(PROMPT_MS) { prompt(false) }
        bar.recording(svc.getString(if (asks) R.string.ov_sound_allow else R.string.ov_sound_listening), null)
        finder = SongFinder(svc, from, work, SongFinder.PATIENCE_LIVE_MS, ::phase, ::show)
        finder?.start(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or
            Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        touched()
    }

    /** Records as soon as the overlay is gone: a consent screen or a player must not meet it. */
    private fun recordUncovered(tries: Int = UNCOVER_TRIES) {
        bar.recording(svc.getString(R.string.ov_sound_starting), null)
        gen.next().postDelayed(UNCOVER_MS) { if (LensActivity.resumedNow && tries > 0) recordUncovered(tries - 1) else record() }
    }

    private fun micAllowed() = svc.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun phase(p: SoundPhase) {
        prompt(false)
        val mic = source == AudioSourceKind.MICROPHONE
        when (p) {
            SoundPhase.WAITING ->
                if (mic) bar.recording(svc.getString(R.string.ov_sound_listening), svc.getString(R.string.ov_sound_mic_detail))
                else bar.recording(svc.getString(R.string.ov_sound_play), svc.getString(R.string.ov_sound_play_detail))
            SoundPhase.LISTENING -> bar.recording(svc.getString(R.string.ov_sound_listening), svc.getString(R.string.ov_sound_stop_detail))
            SoundPhase.SEARCHING -> bar.searching()
        }
    }

    /** Stop: looks up what was heard, or goes back to the start when that was nothing. */
    private fun finish() {
        if (finder?.finish() != true) ready()
        touched()
    }

    private fun ready() { gen.next(); outcome = null; prompt(false); bar.ready(source) }

    private fun show(o: SoundOutcome) {
        prompt(false)
        outcome = o
        val other = if (source == AudioSourceKind.PLAYBACK) AudioSourceKind.MICROPHONE else AudioSourceKind.PLAYBACK
        when (o) {
            is SoundOutcome.Found -> {
                bar.answer(o.song.title, o.song.artist)
                HistoryStore.record(svc.appOnScreen(), HistoryKind.SOUND, "shazam", o.song.label, url = o.song.url)
            }
            is SoundOutcome.Unknown -> bar.answer(svc.getString(R.string.ov_sound_no_match), null)
            SoundOutcome.Silent -> bar.answer(svc.getString(
                if (source == AudioSourceKind.PLAYBACK) R.string.ov_sound_silent_playback else R.string.ov_sound_silent_mic), null, other)
            is SoundOutcome.Problem -> bar.answer(o.message, null, other.takeIf { o.heard == null })
            is SoundOutcome.Blocked -> bar.answer(o.error.message ?: svc.getString(R.string.ov_sound_disabled), null)
            SoundOutcome.Stopped -> bar.ready(source)
        }
        touched()
    }

    /** A found song's page in the browser, unless the user wants it in the panel; other answers are shown there. */
    private fun more() {
        val song = (outcome as? SoundOutcome.Found)?.song
        if (song == null || Prefs.songInPanel) { toOverlay(); return }
        val browser = webBrowserIntent(song.page)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (browser != null && runSafely { svc.startActivity(browser) }.isSuccess) leave() else toOverlay()
    }

    private fun toOverlay() {
        val left = Handoff(outcome ?: return, source)
        handoff = left; handoffAt = SystemClock.elapsedRealtime()
        leave { if (handoff === left) svc.capture(CaptureMode.SELECT) } // gone when the phone was locked meanwhile
    }

    private fun touched() {
        idle?.let(root::remove)
        idle = root.postDelayed(IDLE_MS) { leave() }
    }

    private fun prompt(on: Boolean) { hiddenForPrompt = on; sync() }
    private fun sync() = bar.setVisible(!hiddenForPrompt && !hiddenForShot)

    /** The end the user sees: the bar fades out, then [then] runs. */
    private fun leave(then: () -> Unit = {}) {
        if (current === this) current = null
        root.cancel()
        bar.leave(then)
    }

    /** Ends at once, for a screenshot or another mode that is about to start. */
    private fun stop() {
        if (current === this) current = null
        root.cancel()
        bar.destroy()
    }

    companion object {
        private const val PROMPT_MS = 20_000L
        /** How often, and for how long, a start from the panel looks whether the overlay has gone. */
        private const val UNCOVER_MS = 100L
        private const val UNCOVER_TRIES = 15
        private const val IDLE_MS = 10 * 60_000L
        /** A capture that failed must not leave its hand-over for one the user starts later. */
        private const val HANDOFF_MS = 6_000L

        private var current: LiveSound? = null
        private var handoff: Handoff? = null
        private var handoffAt = 0L

        val active: Boolean get() = current != null
        /** Whether there can be a bar at all. */
        val available: Boolean get() = EdgeService.instance != null

        /**
         * Shows the bar with [source] picked; false without the accessibility service or when its
         * window was refused. It waits for Start, unless the user tapped that already: [record].
         */
        fun open(source: AudioSourceKind, record: Boolean = false): Boolean {
            val svc = EdgeService.instance ?: return false
            close()
            val mode = LiveSound(svc, source)
            if (!mode.bar.show(source)) { mode.stop(); return false }
            current = mode
            mode.touched()
            if (record) mode.recordUncovered()
            return true
        }

        fun close() { current?.stop() }

        fun takeHandoff(): Handoff? = handoff
            .also { handoff = null }
            ?.takeIf { SystemClock.elapsedRealtime() - handoffAt < HANDOFF_MS }

        /** The screen went off or locked: the bar and a recording left for the overlay go with it. */
        fun onLocked() { handoff = null; close() }

        fun onForeground() {
            val mode = current ?: return
            if (mode.svc.excludedOnScreen()) close()
        }

        fun onRotated() { current?.bar?.rotated() }

        fun hideForShot(on: Boolean) { current?.run { hiddenForShot = on; sync() } }
    }
}
