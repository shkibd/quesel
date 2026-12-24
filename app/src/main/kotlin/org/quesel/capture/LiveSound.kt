package org.quesel.capture

import android.content.Intent
import android.os.SystemClock
import org.quesel.Generation
import org.quesel.R
import org.quesel.Work
import org.quesel.audio.SongFinder
import org.quesel.audio.SoundOutcome
import org.quesel.core.capture.CaptureMode
import org.quesel.core.history.HistoryKind
import org.quesel.core.settings.AudioSourceKind
import org.quesel.history.HistoryStore

/**
 * Sound search over a live app. Most players stop when the overlay covers them, so what the phone
 * plays is recorded from a small bar ([LiveSoundBar]) while the app underneath stays usable:
 * Record, the microphone, close. The microphone and the full result need the overlay, which opens
 * again over the current screen and takes what the bar left for it ([Handoff]).
 *
 * It ends when the user closes it, a capture or another mode starts, the phone locks, an excluded
 * app comes up, or nobody used it for [IDLE_MS]. Main thread only.
 */
internal class LiveSound private constructor(private val svc: EdgeService) {
    /** What the overlay continues with: an outcome to show, or null to listen to the microphone. */
    class Handoff(val outcome: SoundOutcome?)

    private val root = Work()
    private val gen = Generation(root)
    private val bar = LiveSoundBar(svc, onRecord = ::record, onStop = ::ready, onMic = { toOverlay(null) },
        onMore = { toOverlay(outcome) }, onClose = ::stop)
    private var outcome: SoundOutcome? = null
    /** The system's prompts must not be covered. */
    private var hiddenForPrompt = false
    private var hiddenForShot = false
    private var idle: Runnable? = null

    private fun record() {
        outcome = null
        val work = gen.next()
        prompt(true)
        // An unanswered prompt must not leave a bar nobody can see.
        work.postDelayed(PROMPT_MS) { prompt(false) }
        bar.recording(svc.getString(R.string.ov_sound_allow), null)
        SongFinder(svc, AudioSourceKind.PLAYBACK, work, SongFinder.PATIENCE_LIVE_MS, onListening = { heard ->
            prompt(false)
            if (heard) bar.recording(svc.getString(R.string.ov_sound_listening), null)
            else bar.recording(svc.getString(R.string.ov_sound_play), svc.getString(R.string.ov_sound_play_detail))
        }, onEnd = ::show).start(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or
            Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        touched()
    }

    private fun ready() { gen.next(); outcome = null; prompt(false); bar.ready(); touched() }

    private fun show(o: SoundOutcome) {
        prompt(false)
        outcome = o
        when (o) {
            is SoundOutcome.Found -> {
                bar.answer(o.song.title, o.song.artist, LiveSoundBar.Next.MORE)
                HistoryStore.record(svc.appOnScreen(), HistoryKind.SOUND, "shazam", o.song.label, url = o.song.url)
            }
            is SoundOutcome.Unknown -> bar.answer(svc.getString(R.string.ov_sound_no_match), null, LiveSoundBar.Next.MORE)
            SoundOutcome.Silent -> bar.answer(svc.getString(R.string.ov_sound_silent_playback), null, LiveSoundBar.Next.MIC)
            is SoundOutcome.Problem -> bar.answer(o.message, null, if (o.heard != null) LiveSoundBar.Next.MORE else LiveSoundBar.Next.MIC)
            is SoundOutcome.Blocked -> bar.answer(o.error.message ?: svc.getString(R.string.ov_sound_disabled), null, LiveSoundBar.Next.MORE)
            SoundOutcome.Stopped -> bar.ready()
        }
        touched()
    }

    private fun toOverlay(o: SoundOutcome?) {
        handoff = Handoff(o); handoffAt = SystemClock.elapsedRealtime()
        svc.capture(CaptureMode.SELECT) // ends this bar first, like any other mode
    }

    private fun touched() {
        idle?.let(root::remove)
        idle = root.postDelayed(IDLE_MS, ::stop)
    }

    private fun prompt(on: Boolean) { hiddenForPrompt = on; sync() }
    private fun sync() = bar.setVisible(!hiddenForPrompt && !hiddenForShot)

    private fun stop() {
        if (current === this) current = null
        root.cancel()
        bar.destroy()
    }

    companion object {
        private const val PROMPT_MS = 20_000L
        private const val IDLE_MS = 10 * 60_000L
        /** A capture that failed must not leave its hand-over for one the user starts later. */
        private const val HANDOFF_MS = 6_000L

        private var current: LiveSound? = null
        private var handoff: Handoff? = null
        private var handoffAt = 0L

        val active: Boolean get() = current != null

        /** Shows the bar; false without the accessibility service or when its window was refused. */
        fun open(): Boolean {
            val svc = EdgeService.instance ?: return false
            close()
            val mode = LiveSound(svc)
            if (!mode.bar.show()) { mode.stop(); return false }
            current = mode
            mode.touched()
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
