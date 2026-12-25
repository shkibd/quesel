package org.quesel.ui.lens

import android.os.SystemClock
import android.view.View
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.Prefs
import org.quesel.R
import org.quesel.audio.AudioCapture
import org.quesel.audio.SongFinder
import org.quesel.audio.SoundOutcome
import org.quesel.audio.SoundPhase
import org.quesel.capture.LiveSound
import org.quesel.core.audio.Level
import org.quesel.core.audio.Song
import org.quesel.core.audio.Wav
import org.quesel.core.history.HistoryKind
import org.quesel.core.net.Feature
import org.quesel.core.settings.AudioSourceKind
import org.quesel.net.BlockedException
import org.quesel.net.Net
import org.quesel.ui.ChatHandoff
import org.quesel.ui.ChatSites
import org.quesel.ui.LensActivity
import org.quesel.ui.Motion
import org.quesel.ui.Opt
import org.quesel.ui.SoundPage
import org.quesel.ui.motionDuration

/**
 * "What song is this?" in the panel. The recording runs over the live app ([LiveSound]), since
 * most players stop behind the overlay; its full answer comes back here ([resume]). Without the
 * accessibility service that bar has no window, and the recording runs from here.
 *
 * The recording stops as soon as there is an answer, and with everything that replaces this
 * search (a selection, another mode, closing the overlay). It is kept in memory only, for the
 * "Send clip to AHA" button.
 */
internal class SoundSearch(private val activity: LensActivity) {
    private val panel get() = activity.panel
    private val renderer get() = activity.renderer
    /** The last finished recording, until the next search or the end of the overlay. */
    private var heard: ShortArray? = null

    fun start(source: AudioSourceKind = Prefs.audioSource) {
        if (!Net.allowed(Feature.SOUND)) { activity.fail(BlockedException(activity.getString(R.string.ov_sound_disabled))) {}; return }
        if (LiveSound.open(source)) { activity.dismiss(); return }
        activity.selection.enterSelect(stay = true)
        heard = null
        val work = activity.gen.next()
        activity.busy(true, activity.getString(R.string.ov_sound_allow))
        val finder = SongFinder(activity, source, work, SongFinder.PATIENCE_MS, onPhase = { phase(it, source) },
            onEnd = { finish(it, source) })
        options(source, Opt.Action(activity.getString(R.string.ov_stop), R.drawable.ic_stop) { if (!finder.finish()) stopped() })
        panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
        finder.start()
    }

    /** Shows the answer of the bar over the live app. */
    fun resume(from: LiveSound.Handoff) {
        activity.selection.enterSelect(stay = true)
        panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
        finish(from.outcome, from.source, recorded = true)
        val song = (from.outcome as? SoundOutcome.Found)?.song?.takeIf { Prefs.songInPanel && it.url.isNotEmpty() } ?: return
        // Starting a web page stalls the screen for a moment: the panel opens first, with the song in it.
        activity.gen.current().postDelayed(activity.motionDuration(com.google.android.material.R.attr.motionDurationLong4, 600) + SETTLE_MS) { songPage(song) }
    }

    /** Shazam's page about [song], over its card. */
    private fun songPage(song: Song) {
        panel.cancelChatFill()
        panel.showWeb(ResultKind.SOUND, listOf(SHAZAM to activity.getString(R.string.ov_shazam)), SHAZAM) {}
        panel.loadWeb(song.url)
        reveal(SystemClock.elapsedRealtime())
    }

    /** Fades the page in once there is something to see, instead of the empty page a site starts with. */
    private fun reveal(since: Long) {
        val web = panel.web ?: return
        web.alpha = 0f
        activity.progress.visibility = View.VISIBLE
        fun done() { if (!activity.busyNow) activity.progress.visibility = View.INVISIBLE }
        fun look() {
            // Another page took over: it must not find the view transparent.
            if (panel.webKind != ResultKind.SOUND) { web.alpha = 1f; done(); return }
            val there = web.url.orEmpty().startsWith("https") && web.progress >= PAGE_SHOWS
            if (!there && SystemClock.elapsedRealtime() - since < PAGE_PATIENCE_MS) { activity.workRoot.postDelayed(PAGE_POLL_MS, ::look); return }
            done()
            if (Prefs.animations) web.animate().alpha(1f).setDuration(Motion.medium2(activity).toLong()).start() else web.alpha = 1f
        }
        look()
    }

    /** Puts the outcome in the panel; [recorded]: the history has it already. */
    private fun finish(outcome: SoundOutcome, source: AudioSourceKind, recorded: Boolean = false) {
        if (outcome == SoundOutcome.Stopped) { stopped(); return }
        activity.busy(false, null)
        activity.results.removeAllViews()
        when (outcome) {
            is SoundOutcome.Found -> { heard = outcome.heard; found(outcome.song, source, recorded) }
            is SoundOutcome.Unknown -> { heard = outcome.heard; unknown(source) }
            SoundOutcome.Silent, SoundOutcome.Stopped -> silent(source)
            is SoundOutcome.Problem -> { heard = outcome.heard; problem(outcome.message, source) }
            is SoundOutcome.Blocked -> { heard = outcome.heard; activity.fail(outcome.error) {} }
        }
        panel.raise()
    }

    private fun stopped() = activity.selection.showIdle(keepPanel = true)

    private fun phase(phase: SoundPhase, source: AudioSourceKind) {
        if (phase == SoundPhase.LISTENING) return // the panel says so from the start
        activity.results.removeAllViews()
        if (phase == SoundPhase.SEARCHING) { renderer.section(activity.getString(R.string.ov_sound_searching)); return }
        renderer.section(activity.getString(R.string.ov_sound_listening))
        renderer.note(activity.getString(
            if (source == AudioSourceKind.PLAYBACK) R.string.ov_sound_listening_playback else R.string.ov_sound_listening_mic))
    }

    private fun found(song: Song, source: AudioSourceKind, recorded: Boolean) {
        renderer.songCard(song)
        renderer.answered(activity.getString(R.string.ov_sound_sent))
        val open = ArrayList<Opt>()
        if (song.url.isNotEmpty()) open += Opt.Action(activity.getString(R.string.ov_shazam), R.drawable.ic_music) { if (Prefs.songInPanel) songPage(song) else activity.open(song.url) }
        open += Opt.Action(activity.getString(R.string.ov_youtube), R.drawable.ic_play) { activity.open(song.videoSearch) }
        open += Opt.Action(activity.getString(R.string.ov_web_search), R.drawable.ic_search) { activity.textSearch(song.query) }
        renderer.setOptions(*open.toTypedArray(), again(source), *page())
        if (!recorded) activity.recordHistory(HistoryKind.SOUND, SHAZAM, song.label, url = song.url)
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
        const val SHAZAM = "shazam"
        /** After the panel's opening animation, a frame or two of rest. */
        const val SETTLE_MS = 50L
        const val PAGE_POLL_MS = 100L
        /** Loading progress in percent at which a site usually has drawn its first screen. */
        const val PAGE_SHOWS = 70
        const val PAGE_PATIENCE_MS = 4_000L
    }
}
