package org.quesel.audio

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import org.quesel.App
import org.quesel.Work
import org.quesel.core.audio.Level
import org.quesel.core.audio.ListenPlan
import org.quesel.core.audio.Song
import org.quesel.core.settings.AudioSourceKind
import org.quesel.net.BlockedException
import org.quesel.net.Cancellation
import org.quesel.net.SongLookup
import org.quesel.runSafely

/** How a sound search ended. `heard` is the recording that was looked up, for a try elsewhere. */
internal sealed interface SoundOutcome {
    class Found(val song: Song, val heard: ShortArray) : SoundOutcome
    class Unknown(val heard: ShortArray) : SoundOutcome
    data object Silent : SoundOutcome
    class Problem(val message: String, val heard: ShortArray? = null) : SoundOutcome
    /** Settings do not allow the lookup on this network. */
    class Blocked(val error: BlockedException, val heard: ShortArray) : SoundOutcome
    /** Stopped from the recording's notification. */
    data object Stopped : SoundOutcome
}

/**
 * One sound search, for the overlay's panel and the bar over a live app: asks for permission,
 * records [source], and looks the fingerprint up when [ListenPlan] says so. [onListening] runs when
 * the recording starts (false) and when the first sound arrives (true), [onEnd] once with the
 * outcome, after the recording has stopped. Cancelling [work] ends the recording and calls
 * nothing. Main thread only.
 */
internal class SongFinder(
    private val context: Context,
    private val source: AudioSourceKind,
    private val work: Work,
    private val patienceMs: Long,
    private val onListening: (heard: Boolean) -> Unit,
    private val onEnd: (SoundOutcome) -> Unit,
) {
    /** Names this search to the consent screen and the capture service. */
    private val id = SystemClock.elapsedRealtimeNanos()
    private var plan: ListenPlan? = null

    /** [flags] for the consent screen's intent: a service has no task of its own to start it in. */
    fun start(flags: Int = 0) {
        work.scope.onCancel { App.ui { stop() } }
        AudioCaptureHolder.beginSearch(id)
        context.startActivity(Intent(context, AudioConsentActivity::class.java).addFlags(flags)
            .putExtra(AudioCaptureService.EXTRA_SOURCE, source.wire).putExtra(AudioCaptureService.EXTRA_SEARCH, id))
        watch()
    }

    private fun watch() {
        work.postDelayed(POLL_MS) {
            val capture = AudioCaptureHolder.captureFor(id)
            val failure = AudioCaptureHolder.deniedRes.takeIf { it != 0 } ?: AudioCaptureHolder.failure?.messageRes()
            when {
                failure != null -> end(SoundOutcome.Problem(context.getString(failure)))
                capture != null -> listen(capture)
                plan != null -> end(SoundOutcome.Stopped)
                else -> watch()
            }
        }
    }

    private fun listen(capture: AudioCapture) {
        val now = SystemClock.elapsedRealtime()
        val plan = plan ?: ListenPlan(now, patienceMs).also { plan = it; onListening(false) }
        val before = plan.heard
        // Silence is never looked up: the plan starts with the first sound.
        val step = plan.next(now, !Level.isSilent(capture.ring.latest(POLL_MS / 1_000.0), silence))
        if (plan.heard && !before) onListening(true)
        when (step) {
            ListenPlan.Step.Wait -> watch()
            ListenPlan.Step.Silent -> end(SoundOutcome.Silent)
            is ListenPlan.Step.Lookup -> lookup(capture.ring.latest(step.seconds), step.last)
        }
    }

    private fun lookup(pcm: ShortArray, last: Boolean) {
        App.io.execute {
            val answer = runSafely { SongLookup.find(pcm, Cancellation { work.isCancelled }) }
            App.ui {
                if (work.isCancelled) return@ui
                answer.onSuccess { song ->
                    if (song != null) end(SoundOutcome.Found(song, pcm)) else if (last) end(SoundOutcome.Unknown(pcm)) else watch()
                }.onFailure { e ->
                    end(if (e is BlockedException) SoundOutcome.Blocked(e, pcm)
                        else SoundOutcome.Problem(e.message ?: e.javaClass.simpleName, pcm))
                }
            }
        }
    }

    private fun end(outcome: SoundOutcome) {
        stop()
        onEnd(outcome)
    }

    /** Ends this search's recording; a newer search's is left alone. */
    private fun stop() {
        if (!AudioCaptureHolder.endSearch(id)) return
        // Without a capture the service either is not running or has yet to start: stopping it before
        // it reached the foreground would crash the app, and it ends by itself for a finished search.
        if (AudioCaptureHolder.capture != null) context.stopService(Intent(context, AudioCaptureService::class.java))
    }

    private val silence get() = if (source == AudioSourceKind.PLAYBACK) PLAYBACK_SILENCE else MIC_SILENCE

    companion object {
        /** Long enough to find the player again and press play. */
        const val PATIENCE_LIVE_MS = 60_000L
        /** Nothing more can start playing behind the frozen screen. */
        const val PATIENCE_MS = 11_000L
        private const val POLL_MS = 250L
        /** Peaks in dBFS. Playback is exact, so even very quiet music counts; a microphone always hears its own noise. */
        private const val PLAYBACK_SILENCE = -80.0
        private const val MIC_SILENCE = -60.0
    }
}
