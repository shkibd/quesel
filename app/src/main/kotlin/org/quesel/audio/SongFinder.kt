package org.quesel.audio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
    /** Stopped from the recording's notification before anything was heard. */
    data object Stopped : SoundOutcome
}

/** What a sound search is doing. */
internal enum class SoundPhase {
    /** The recording runs, and nothing was heard yet. */
    WAITING,
    LISTENING,
    /** The user ended the recording; what it heard is being looked up. */
    SEARCHING,
}

/**
 * One sound search, for the overlay's panel and the bar over a live app: asks for permission,
 * records [source], and looks the fingerprint up when [ListenPlan] says so, or when the user ends
 * the recording ([finish]). [onPhase] tells how far it is, [onEnd] once the outcome, after the
 * recording has stopped. Cancelling [work] ends the recording and calls nothing. Main thread only.
 */
internal class SongFinder(
    private val context: Context,
    private val source: AudioSourceKind,
    private val work: Work,
    private val patienceMs: Long,
    private val onPhase: (SoundPhase) -> Unit,
    private val onEnd: (SoundOutcome) -> Unit,
) {
    /** Names this search to the consent screen and the capture service. */
    private val id = SystemClock.elapsedRealtimeNanos()
    private var plan: ListenPlan? = null
    /** The running recording; its sound stays readable after it stopped. */
    private var recording: AudioCapture? = null
    private var looking = false
    /** What was heard when the user ended the recording. */
    private var rest: ShortArray? = null

    /** [flags] for the consent screen's intent: a service has no task of its own to start it in. */
    fun start(flags: Int = 0) {
        work.scope.onCancel { App.ui { stop() } }
        AudioCaptureHolder.beginSearch(id)
        if (!startMicrophone()) context.startActivity(Intent(context, AudioConsentActivity::class.java).addFlags(flags)
            .putExtra(AudioCaptureService.EXTRA_SOURCE, source.wire).putExtra(AudioCaptureService.EXTRA_SEARCH, id))
        watch()
    }

    /**
     * A microphone the user already allowed needs no consent screen, which would pause a video in
     * the app below. False when it has to ask, or when the system wants a visible screen first.
     */
    private fun startMicrophone(): Boolean {
        if (source != AudioSourceKind.MICROPHONE ||
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        return runSafely { context.startForegroundService(AudioCaptureService.startIntent(context, source, id)) }.isSuccess
    }

    /**
     * Ends the recording and looks up what it heard. False when it heard nothing yet: there is
     * nothing to look up, and the search goes on until its [work] is cancelled.
     */
    fun finish(): Boolean {
        if (rest != null) return true
        val seconds = plan?.stop(SystemClock.elapsedRealtime()) ?: return false
        val pcm = recording?.ring?.latest(seconds) ?: return false
        rest = pcm
        stop()
        onPhase(SoundPhase.SEARCHING)
        if (!looking) lookup(pcm, last = true) // else the running lookup goes on with it
        return true
    }

    private fun watch() {
        work.postDelayed(POLL_MS) {
            if (rest != null) return@postDelayed
            val capture = AudioCaptureHolder.captureFor(id)
            val failure = AudioCaptureHolder.deniedRes.takeIf { it != 0 } ?: AudioCaptureHolder.failure?.messageRes()
            when {
                failure != null -> end(SoundOutcome.Problem(context.getString(failure)))
                capture != null -> listen(capture)
                plan != null -> if (!finish()) end(SoundOutcome.Stopped) // its notification's Stop
                else -> watch()
            }
        }
    }

    private fun listen(capture: AudioCapture) {
        recording = capture
        val now = SystemClock.elapsedRealtime()
        val plan = plan ?: ListenPlan(now, patienceMs).also { plan = it; onPhase(SoundPhase.WAITING) }
        val before = plan.heard
        // Silence is never looked up: the plan starts with the first sound.
        val step = plan.next(now, !Level.isSilent(capture.ring.latest(POLL_MS / 1_000.0), silence))
        if (plan.heard && !before) onPhase(SoundPhase.LISTENING)
        when (step) {
            ListenPlan.Step.Wait -> watch()
            ListenPlan.Step.Silent -> end(SoundOutcome.Silent)
            is ListenPlan.Step.Lookup -> lookup(capture.ring.latest(step.seconds), step.last)
        }
    }

    private fun lookup(pcm: ShortArray, last: Boolean) {
        looking = true
        App.io.execute {
            val answer = runSafely { SongLookup.find(pcm, Cancellation { work.isCancelled }) }
            App.ui {
                if (work.isCancelled) return@ui
                looking = false
                val more = rest?.takeIf { !last && it.size - pcm.size >= WORTH_ANOTHER }
                answer.onSuccess { song -> when {
                    song != null -> end(SoundOutcome.Found(song, pcm))
                    more != null -> lookup(more, last = true)
                    last || rest != null -> end(SoundOutcome.Unknown(pcm))
                    else -> watch()
                } }.onFailure { e ->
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
        /** Samples more than the lookup before had: with less, the answer would be the same. */
        private const val WORTH_ANOTHER = AudioCapture.TARGET_RATE
        /** Peaks in dBFS. Playback is exact, so even very quiet music counts; a microphone always hears its own noise. */
        private const val PLAYBACK_SILENCE = -80.0
        private const val MIC_SILENCE = -60.0
    }
}
