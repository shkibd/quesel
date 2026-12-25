package org.quesel.ui.lens

import android.os.SystemClock
import android.view.View
import com.google.android.material.bottomsheet.BottomSheetBehavior
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Work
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
 * "What song is this?" in the panel, with its own buttons: the source, Start or Stop, and closing.
 * The microphone is recorded from here. What the phone plays is recorded over the live app
 * ([LiveSound]), since most players stop behind the overlay: only its Start leaves the panel, and
 * the bar's full answer comes back here ([resume]). Without the accessibility service that bar
 * has no window, and this recording runs from here, too.
 *
 * The recording stops as soon as there is an answer, and with everything that replaces this
 * search (a selection, another mode, closing the overlay). It is kept in memory only, for the
 * "Send clip to AHA" button.
 */
internal class SoundSearch(private val activity: LensActivity) {
    private val panel get() = activity.panel
    private val renderer get() = activity.renderer
    private var source = Prefs.audioSource
    /** The last finished recording, until the next search or the end of the overlay. */
    private var heard: ShortArray? = null
    /** Cancelled by whatever takes the panel over. */
    private var shown: Work? = null

    /** The panel is on the sound search. */
    val showing: Boolean get() = shown?.isCancelled == false

    /** The search bar's button: the bar over the app when there can be one, else the panel. */
    fun overApp() { if (allowed()) { if (LiveSound.open(Prefs.audioSource)) activity.dismiss() else open() } }

    /** The panel's Audio: its buttons, with nothing recording yet. */
    fun open() { if (allowed()) { source = Prefs.audioSource; ready() } }

    /** Back to the screen's actions, in the panel. */
    fun close() = activity.selection.enterSelect(stay = true)

    private fun allowed(): Boolean {
        if (Net.allowed(Feature.SOUND)) return true
        activity.fail(BlockedException(activity.getString(R.string.ov_sound_disabled))) {}
        return false
    }

    private fun ready() {
        begin()
        renderer.note(activity.getString(when {
            source == AudioSourceKind.MICROPHONE -> R.string.ov_sound_ready_mic
            LiveSound.available -> R.string.ov_sound_ready_playback
            else -> R.string.ov_sound_listening_playback
        }))
        buttons(startButton())
        panel.raise()
    }

    /** Ends what the panel showed or recorded; the new state's work. */
    private fun begin(): Work {
        if (!showing) close() // whatever else was there ends first
        heard = null
        return activity.gen.next().also { shown = it; activity.busy(false, null); activity.results.removeAllViews() }
    }

    private fun start() {
        if (!allowed()) return
        if (source == AudioSourceKind.PLAYBACK && LiveSound.open(source, record = true)) { activity.dismiss(); return }
        val from = source
        val work = begin()
        activity.busy(true, activity.getString(R.string.ov_sound_allow))
        // Music in the room can still start; behind the frozen screen nothing can.
        val patience = if (from == AudioSourceKind.MICROPHONE) SongFinder.PATIENCE_LIVE_MS else SongFinder.PATIENCE_MS
        val finder = SongFinder(activity, from, work, patience, onPhase = ::phase, onEnd = { finish(it) })
        buttons(Opt.Action(activity.getString(R.string.ov_stop), R.drawable.ic_stop) { if (!finder.finish()) ready() })
        panel.raise()
        finder.start()
    }

    /** Shows the answer of the bar over the live app. */
    fun resume(from: LiveSound.Handoff) {
        source = from.source
        begin()
        panel.show(BottomSheetBehavior.STATE_HALF_EXPANDED)
        finish(from.outcome, recorded = true)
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
    private fun finish(outcome: SoundOutcome, recorded: Boolean = false) {
        if (outcome == SoundOutcome.Stopped) { ready(); return }
        activity.busy(false, null)
        activity.results.removeAllViews()
        when (outcome) {
            is SoundOutcome.Found -> { heard = outcome.heard; found(outcome.song, recorded) }
            is SoundOutcome.Unknown -> { heard = outcome.heard; say(activity.getString(R.string.ov_sound_no_match)) }
            SoundOutcome.Silent, SoundOutcome.Stopped -> say(activity.getString(
                if (source == AudioSourceKind.PLAYBACK) R.string.ov_sound_silent_playback else R.string.ov_sound_silent_mic))
            is SoundOutcome.Problem -> { heard = outcome.heard; activity.reject(); say(outcome.message) }
            is SoundOutcome.Blocked -> { heard = outcome.heard; activity.fail(outcome.error) {}; buttons(startButton(), *page()) }
        }
        panel.raise()
    }

    private fun phase(phase: SoundPhase) {
        if (phase == SoundPhase.LISTENING) return // the panel says so from the start
        activity.results.removeAllViews()
        if (phase == SoundPhase.SEARCHING) { renderer.section(activity.getString(R.string.ov_sound_searching)); return }
        renderer.section(activity.getString(R.string.ov_sound_listening))
        renderer.note(activity.getString(
            if (source == AudioSourceKind.PLAYBACK) R.string.ov_sound_listening_playback else R.string.ov_sound_listening_mic))
    }

    private fun found(song: Song, recorded: Boolean) {
        renderer.songCard(song)
        renderer.answered(activity.getString(R.string.ov_sound_sent))
        val open = ArrayList<Opt>()
        if (song.url.isNotEmpty()) open += Opt.Action(activity.getString(R.string.ov_shazam), R.drawable.ic_music) { if (Prefs.songInPanel) songPage(song) else activity.open(song.url) }
        open += Opt.Action(activity.getString(R.string.ov_youtube), R.drawable.ic_play) { activity.open(song.videoSearch) }
        open += Opt.Action(activity.getString(R.string.ov_web_search), R.drawable.ic_search) { activity.textSearch(song.query) }
        open += Opt.Action(activity.getString(R.string.ov_sound_again), R.drawable.ic_refresh, ::ready)
        renderer.setOptions(*open.toTypedArray(), *page(), closeButton())
        if (!recorded) activity.recordHistory(HistoryKind.SOUND, SHAZAM, song.label, url = song.url)
    }

    /** An answer without a song, with everything there to try again. */
    private fun say(message: String) {
        renderer.card(message, null, null)
        buttons(startButton(), *page())
    }

    /** The two sources, the current one marked, then [more] and closing. Picking a source only marks it. */
    private fun buttons(vararg more: Opt) = renderer.setOptions(
        Opt.Toggle(activity.getString(R.string.ov_sound_playback), R.drawable.ic_device, source == AudioSourceKind.PLAYBACK) { pick(AudioSourceKind.PLAYBACK) },
        Opt.Toggle(activity.getString(R.string.ov_sound_mic), R.drawable.ic_mic, source == AudioSourceKind.MICROPHONE) { pick(AudioSourceKind.MICROPHONE) },
        *more, closeButton())

    private fun pick(to: AudioSourceKind) { if (source != to) { source = to; ready() } }

    private fun startButton() = Opt.Action(activity.getString(R.string.ov_sound_start), R.drawable.ic_record, ::start)

    private fun closeButton() = Opt.Action(activity.getString(R.string.ov_close), R.drawable.ic_close, ::close)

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
