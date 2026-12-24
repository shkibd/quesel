package org.quesel.ui.lens

import android.content.Intent
import android.os.SystemClock
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Work
import org.quesel.audio.AudioCapture
import org.quesel.audio.AudioCaptureHolder
import org.quesel.audio.AudioCaptureService
import org.quesel.audio.AudioConsentActivity
import org.quesel.audio.messageRes
import org.quesel.core.audio.Level
import org.quesel.core.audio.Song
import org.quesel.core.audio.Wav
import org.quesel.core.history.HistoryKind
import org.quesel.core.net.Feature
import org.quesel.core.settings.AudioSourceKind
import org.quesel.net.BlockedException
import org.quesel.net.Cancellation
import org.quesel.net.Net
import org.quesel.net.SongLookup
import org.quesel.runSafely
import org.quesel.ui.ChatHandoff
import org.quesel.ui.ChatSites
import org.quesel.ui.LensActivity
import org.quesel.ui.Opt
import org.quesel.ui.SoundPage

/**
 * "What song is this?": records what is playing or the microphone, looks the fingerprint up after
 * [LOOKUPS]' first time and once more with a longer recording when nothing matched, and shows the
 * song. The recording stops as soon as there is an answer, and with everything that replaces this
 * search (a selection, another mode, closing the overlay). It is kept in memory only, for the
 * "Try AHA Music" button.
 */
internal class SoundSearch(private val activity: LensActivity) {
    private val panel get() = activity.panel
    private val renderer get() = activity.renderer
    /** The last finished recording, until the next search or the end of the overlay. */
    private var heard: ShortArray? = null

    /** One search: [id] names it to the consent screen and the capture service. */
    private class Run(val id: Long, val source: AudioSourceKind, val work: Work) {
        var recording = false
        var lookups = 0
    }

    fun start(source: AudioSourceKind = Prefs.audioSource) {
        if (!Net.allowed(Feature.SOUND)) { activity.fail(BlockedException(activity.getString(R.string.ov_sound_disabled))) {}; return }
        activity.selection.enterSelect(stay = true)
        heard = null
        val run = Run(SystemClock.elapsedRealtimeNanos(), source, activity.gen.next())
        run.work.scope.onCancel { App.ui { end(run) } }
        AudioCaptureHolder.beginSearch(run.id)
        activity.busy(true, activity.getString(R.string.ov_sound_allow))
        options(source, Opt.Action(activity.getString(R.string.ov_stop), R.drawable.ic_close) { stopped() })
        panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
        activity.startActivity(Intent(activity, AudioConsentActivity::class.java)
            .putExtra(AudioCaptureService.EXTRA_SOURCE, source.wire).putExtra(AudioCaptureService.EXTRA_SEARCH, run.id))
        watch(run)
    }

    /** Follows the capture until it is time for a lookup, or it failed or was stopped elsewhere. */
    private fun watch(run: Run) {
        run.work.postDelayed(POLL_MS) {
            val capture = AudioCaptureHolder.captureFor(run.id)
            val failure = AudioCaptureHolder.deniedRes.takeIf { it != 0 } ?: AudioCaptureHolder.failure?.messageRes()
            when {
                failure != null -> finish(run) { problem(activity.getString(failure), run.source) }
                capture == null && run.recording -> stopped() // from its notification
                capture == null -> watch(run)
                else -> {
                    if (!run.recording) { run.recording = true; listening(run.source) }
                    if (capture.seconds >= LOOKUPS[run.lookups]) lookup(run, capture) else watch(run)
                }
            }
        }
    }

    private fun lookup(run: Run, capture: AudioCapture) {
        val pcm = capture.ring.latest(MAX_SECONDS)
        run.lookups++
        val last = run.lookups == LOOKUPS.size
        // Silence is never sent: more of it may follow before the song starts, then the user is told.
        if (Level.isSilent(pcm, if (run.source == AudioSourceKind.PLAYBACK) PLAYBACK_SILENCE else MIC_SILENCE)) {
            if (last) finish(run) { silent(run.source) } else watch(run)
            return
        }
        App.io.execute {
            val answer = runSafely { SongLookup.find(pcm, Cancellation { run.work.isCancelled }) }
            App.ui {
                if (run.work.isCancelled || activity.isDestroyed) return@ui
                answer.onSuccess { song ->
                    if (song == null && !last) { watch(run); return@ui }
                    finish(run) { heard = pcm; if (song != null) found(song, run.source) else unknown(run.source) }
                }.onFailure { e ->
                    finish(run) {
                        heard = pcm
                        if (e is BlockedException) activity.fail(e) {} else problem(e.message ?: e.javaClass.simpleName, run.source)
                    }
                }
            }
        }
    }

    /** Stops recording before [show] puts the outcome in the panel. */
    private fun finish(run: Run, show: () -> Unit) {
        end(run)
        activity.busy(false, null)
        activity.results.removeAllViews()
        show()
        panel.raise()
    }

    /** Ends [run]'s recording; a newer search's is left alone. */
    private fun end(run: Run) {
        if (!AudioCaptureHolder.endSearch(run.id)) return
        // Without a capture the service either is not running or has yet to start: stopping it before
        // it reached the foreground would crash the app, and it ends by itself for a finished search.
        if (AudioCaptureHolder.capture != null) activity.stopService(Intent(activity, AudioCaptureService::class.java))
    }

    private fun stopped() = activity.selection.showIdle(keepPanel = true)

    private fun listening(source: AudioSourceKind) {
        activity.results.removeAllViews()
        renderer.section(activity.getString(R.string.ov_sound_listening))
        renderer.note(activity.getString(
            if (source == AudioSourceKind.PLAYBACK) R.string.ov_sound_listening_playback else R.string.ov_sound_listening_mic))
    }

    private fun found(song: Song, source: AudioSourceKind) {
        renderer.songCard(song)
        renderer.status(activity.getString(R.string.ov_sound_sent))
        val open = ArrayList<Opt>()
        if (song.url.isNotEmpty()) open += Opt.Action(activity.getString(R.string.ov_shazam), R.drawable.ic_open) { activity.open(song.url) }
        open += Opt.Action(activity.getString(R.string.ov_youtube), R.drawable.ic_open) { activity.open(YOUTUBE + android.net.Uri.encode(song.query)) }
        open += Opt.Action(activity.getString(R.string.ov_web_search), R.drawable.ic_search) { activity.textSearch(song.query) }
        renderer.setOptions(*open.toTypedArray(), again(source), *page())
        activity.recordHistory(HistoryKind.SOUND, "shazam", listOf(song.artist, song.title).filter { it.isNotEmpty() }.joinToString(" – "), url = song.url)
    }

    private fun unknown(source: AudioSourceKind) {
        renderer.card(activity.getString(R.string.ov_sound_no_match), null, null)
        options(source, again(source), *page())
    }

    private fun silent(source: AudioSourceKind) {
        renderer.card(activity.getString(
            if (source == AudioSourceKind.PLAYBACK) R.string.ov_sound_silent_playback else R.string.ov_sound_silent_mic), null, null)
        options(source, again(source))
    }

    private fun problem(message: String, source: AudioSourceKind) {
        activity.reject()
        renderer.card(message, null, null)
        options(source, again(source), *page())
    }

    /** The two sources, the current one marked, and [more]. Picking the other one starts over with it. */
    private fun options(source: AudioSourceKind, vararg more: Opt) = renderer.setOptions(
        Opt.Toggle(activity.getString(R.string.ov_sound_playback), R.drawable.ic_sound, source == AudioSourceKind.PLAYBACK) { switch(source, AudioSourceKind.PLAYBACK) },
        Opt.Toggle(activity.getString(R.string.ov_sound_mic), R.drawable.ic_mic, source == AudioSourceKind.MICROPHONE) { switch(source, AudioSourceKind.MICROPHONE) },
        *more)

    private fun switch(from: AudioSourceKind, to: AudioSourceKind) { if (from != to) start(to) }

    private fun again(source: AudioSourceKind) = Opt.Action(activity.getString(R.string.ov_sound_again), R.drawable.ic_refresh) { start(source) }

    private fun page(): Array<Opt> =
        if (heard == null) emptyArray() else arrayOf(Opt.Action(activity.getString(R.string.ov_try_aha), R.drawable.ic_open, ::openPage))

    /** Gives the recording to AHA Music's page: the user's own tap, and the button says who gets it. */
    private fun openPage() {
        val pcm = heard ?: return
        val providers = listOf(SoundPage.ID to SoundPage.name)
        panel.cancelChatFill()
        panel.showWeb(ResultKind.SOUND, providers, SoundPage.ID) {}
        panel.show(BottomSheetBehavior.STATE_EXPANDED)
        activity.workCtl.guarded(activity.getString(R.string.ov_opening_site, SoundPage.name),
            { SoundPage.script(Wav.encode(Level.raised(pcm), AudioCapture.TARGET_RATE)) }, dropped = { ChatHandoff.release(it.token) }) { r ->
            r.onSuccess { prepared ->
                val web = panel.web ?: run { ChatHandoff.release(prepared.token); return@onSuccess }
                panel.setChatFill(ChatSites.Fill(web, SoundPage.HOST, prepared) { state ->
                    if (state != "sent") activity.notify(SoundPage.problem(state))
                })
                panel.loadWeb(SoundPage.URL)
            }.onFailure { e -> panel.webError(e, ::openPage) }
        }
    }

    private companion object {
        const val POLL_MS = 250L
        /** Seconds recorded before each lookup: most songs are named by the first. */
        val LOOKUPS = doubleArrayOf(5.0, 11.0)
        /** A longer fingerprint does not match better. */
        const val MAX_SECONDS = 12.0
        /** Peaks in dBFS. Playback is exact, so even very quiet music counts; a microphone always hears its own noise. */
        const val PLAYBACK_SILENCE = -80.0
        const val MIC_SILENCE = -60.0
        const val YOUTUBE = "https://www.youtube.com/results?search_query="
    }
}
