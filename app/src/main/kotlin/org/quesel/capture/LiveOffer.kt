package org.quesel.capture

import android.content.Context
import android.text.format.Formatter
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.live.LiveScreen
import org.quesel.ml.Models
import org.quesel.ml.NeedsModelException
import org.quesel.ui.DownloadBlock
import org.quesel.ui.downloadSize
import java.util.Locale

/**
 * The model of a language that is on the screen and cannot be translated yet, offered in live
 * translation's bar: one tap downloads it, and [ready] has the screen translated again. Until
 * then the texts stay as they are, so somebody who reads several languages sees why. Main thread,
 * except for [found].
 */
class LiveOffer(private val svc: Context, private val control: () -> LiveControl?, private val say: (String) -> Unit, private val ready: () -> Unit) : Models.Listener {
    private class Wanted(val language: String, val packs: List<String>)

    private var wanted: Wanted? = null
    /** The language that is offered now. */
    internal val language get() = wanted?.language
    /** The language has left the screen; the offer follows unless it comes back in time. */
    private var leaving = false
    private val gone = Runnable { leaving = false; if (open.isEmpty()) { wanted = null; draw() } }
    /** What is being downloaded, with the bytes there are; [open] is what is not finished. */
    private val under = HashMap<String, Long>()
    private val open = HashSet<String>()

    /** From the pools: [e] tells what is missing for a text on the screen. */
    fun found(e: NeedsModelException) {
        val language = e.language ?: return
        val packs = e.packIds.filterNot(Models::installed) // reads the disk
        if (packs.isNotEmpty()) App.ui { if (control() != null) show(Wanted(language, packs)) }
    }

    /** What is on the screen now. A line that scrolls by, or was misread, does not ask for its model for long. */
    internal fun seen(blocks: List<LiveScreen.Block<LiveText>>) {
        val language = language ?: return
        if (blocks.any { it.value.lacks == language }) stay()
        else if (!leaving) { leaving = true; App.main.postDelayed(gone, Prefs.offerSeconds * 1000L) }
    }

    private fun stay() { leaving = false; App.main.removeCallbacks(gone) }

    private fun show(w: Wanted) {
        if (open.isNotEmpty()) return // the bar tells how far that is
        // Two languages on one screen take turns otherwise.
        if (wanted != null && !leaving && wanted?.language != w.language) return
        stay()
        wanted = w
        draw()
    }

    private fun draw() {
        val w = wanted ?: run { control()?.offer(null); return }
        val name = Locale.forLanguageTag(w.language).displayLanguage
        val size = downloadSize(w.packs)
        if (open.isEmpty()) {
            val mb = Formatter.formatShortFileSize(svc, size)
            control()?.offer(svc.getString(R.string.ov_live_get, name, mb), svc.getString(R.string.ov_live_get_desc, name, mb), ::download)
        } else {
            val text = svc.getString(R.string.ov_live_getting, name, if (size > 0) (under.values.sum() * 100 / size).toInt().coerceIn(0, 99) else 0)
            control()?.offer(text, text, null)
        }
    }

    internal fun download() {
        val w = wanted ?: return
        DownloadBlock.now()?.let { say(svc.getString(it.text)); return }
        open += w.packs
        Models.listeners += this
        draw()
        w.packs.forEach(Models::download)
    }

    override fun onChange(id: String, done: Long, total: Long, error: String?) {
        if (id !in open) return
        if (error != null) {
            // Another one may go on; the next tap asks only for what is missing then.
            val left = wanted?.let { w -> Wanted(w.language, w.packs.filter { it in open }) }
            stop(); wanted = left
            say(error)
            draw()
        } else if (total > 0) { under[id] = done; draw() }
        else if (!Models.running(id)) { // the same event also tells that a download starts
            open -= id; under[id] = downloadSize(listOf(id))
            if (open.isNotEmpty()) { draw(); return }
            close(); draw()
            ready()
        }
    }

    private fun stop() { under.clear(); open.clear(); Models.listeners -= this }

    /** A download that was started goes on without the bar. */
    fun close() { stop(); stay(); wanted = null }
}
