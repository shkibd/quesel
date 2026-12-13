package org.quesel.history

import android.graphics.Bitmap
import org.quesel.App
import org.quesel.Prefs
import org.quesel.SerialQueue
import org.quesel.core.history.HistoryEntry
import org.quesel.core.history.HistoryKind
import org.quesel.core.history.HistoryFit
import org.quesel.core.history.HistoryLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Recorded searches in app-private storage, encrypted at rest ([SealedHistory]), never backed up
 * and not part of the settings export. Every history operation and file write goes through one
 * [SerialQueue], so append, delete and clear run one at a time in submission order; the cache
 * changes only after the file did.
 */
object HistoryStore {
    private const val MAX_TEXT = 2000
    private const val MAX_URL = 8192
    /** The long side, in px, of the thumbnail copy callers make for [record]. */
    const val THUMB_SIDE = 320
    private const val THUMB_QUALITY = 70

    /** File names are the ids this object wrote, never a path from the history file. */
    private val THUMB_NAME = Regex("""^\d+\.jpg$""")

    /** The one queue every operation is submitted to; it runs on [App.io] without a thread of its own. */
    private val queue = SerialQueue()
    /** Oldest first. Loaded on first use; touched only by a task of [queue]. */
    private var cache: List<HistoryEntry>? = null
    private var lastId = 0L

    private val files by lazy { SealedHistory(File(App.instance.noBackupFilesDir, "history")) }
    /**
     * Counts [clear]s, bumped when the clear is asked for (not when its task runs): a result whose
     * recording started before a clear must not be written after it, however late it arrives.
     */
    private val clears = AtomicInteger()

    /**
     * Whether a search from [source] may be kept: not from an excluded app, and not from an
     * unknown app while any app is excluded. Checked when the entry is asked for and again when it
     * is written, so an app excluded in between keeps nothing.
     */
    private fun eligible(source: String): Boolean {
        val excluded = Prefs.excludedApps
        return source !in excluded && !(source.isEmpty() && excluded.isNotEmpty())
    }

    /** The clear count to pass to [record] when the recording starts on a later thread. */
    fun clearCount(): Int = clears.get()
    /**
     * Records one search from an overlay whose screenshot shows [source] (empty when unknown).
     * [thumb] is a software copy made for this entry (see [THUMB_SIDE]); the store owns it from
     * here and recycles it. [clearsSeen] is the clear count when the action started: a clear
     * since then drops the entry, however late the result arrives.
     */
    fun record(source: String, kind: HistoryKind, provider: String, text: String, url: String = "", from: String = "",
               to: String = "", thumb: Bitmap? = null, clearsSeen: Int = clears.get()) {
        if (!Prefs.historyOn || clears.get() != clearsSeen || !eligible(source)) {
            thumb?.recycle(); return
        }
        queue.submit {
            try {
                // Checked again when the write runs: a clear, or history or pictures turned off
                // since, stops what was queued before.
                if (clears.get() != clearsSeen || !Prefs.historyOn || !eligible(source)) return@submit
                // Locked (the key works only unlocked): nothing is encoded or saved, never in plain.
                val entries = loadOrNull() ?: return@submit
                val now = System.currentTimeMillis()
                val id = maxOf(now, lastId + 1).also { lastId = it }
                val name = thumb?.takeIf { Prefs.historyThumbs }?.let { b ->
                    // A thumbnail that cannot be encoded or sealed is lost; the entry stays.
                    val out = ByteArrayOutputStream()
                    if (b.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, out) && files.writeThumb("$id.jpg", out.toByteArray())) "$id.jpg" else null
                }.orEmpty()
                val fit = HistoryFit.fit(text, url, HistoryFit.rebuildable(kind, provider), MAX_TEXT, MAX_URL)
                val entry = HistoryEntry(id, now, kind, provider, fit.text, source, fit.url, from, to, name, fit.shortened)
                // Full volume: the entry is not saved, nor is its thumbnail kept.
                if (files.append(entry)) cache = entries + entry
                else {
                    // A failed append may have left part of a line: read from disk next time.
                    cache = null
                    if (name.isNotEmpty()) File(files.thumbs, name).delete()
                }
                pruneNow(now, sweep = false)
            } finally {
                thumb?.recycle()
            }
        }
    }

    /** Newest first, delivered on the UI thread. */
    fun entries(done: (List<HistoryEntry>) -> Unit) = queue.submit {
        val entries = load().asReversed(); App.ui { done(entries) }
    }

    fun count(done: (Int) -> Unit) = queue.submit { val n = load().size; App.ui { done(n) } }
    /** Removes one entry; [done] gets false when the file could not be rewritten (nothing changed). */
    fun delete(id: Long, done: (Boolean) -> Unit = {}) = queue.submit {
        val entries = loadOrNull() ?: run { App.ui { done(false) }; return@submit }
        val gone = entries.filter { it.id == id }
        val rewritten = gone.isEmpty() || publish(entries - gone.toSet())
        if (rewritten) gone.forEach(::deleteThumbnail)
        App.ui { done(rewritten) }
    }

    /** Deletes every entry, thumbnail and the key; [done] gets false when any of them survived. */
    fun clear(done: (Boolean) -> Unit = {}) {
        clears.incrementAndGet()
        queue.submit { clearNow(done) }
    }

    private fun clearNow(done: (Boolean) -> Unit) {
        // The key goes first, so a copy of the deleted files left on the flash cannot be opened.
        val wiped = files.wipe()
        // Whatever survived is read from disk again: with the key gone, sealed leftovers open nothing.
        cache = null
        // The query caches go whatever the files did. These own their state and take their own
        // locks; this queue holds none during a task.
        org.quesel.net.Net.clearCache(); org.quesel.net.CloudOcr.clearCache()
        org.quesel.ml.LocalMt.clearCache(); org.quesel.ml.LangId.clearCache()
        App.ui { done(wiped) }
    }

    /** Applies the age and entry limits now (also done after every recorded entry). */
    fun prune() = queue.submit { pruneNow(System.currentTimeMillis(), sweep = true) }

    /** Drops the parsed entries; the next use reads them from disk again (called when History closes). */
    fun release() = queue.submit { cache = null }
    /** The JPEG bytes for [entry]'s thumbnail, decrypted; null when there is none. Off the UI thread (Keystore). */
    fun thumbnailBytes(entry: HistoryEntry): ByteArray? =
        entry.thumbnail.takeIf { THUMB_NAME.matches(it) }?.let(files::readThumb)

    /** Empty while the device is locked: nothing is cached then, the next use reads again. */
    private fun load(): List<HistoryEntry> = loadOrNull().orEmpty()

    private fun loadOrNull(): List<HistoryEntry>? = cache ?: files.read()?.let { read ->
        val entries = read.sortedWith(compareBy({ it.time }, { it.id }))
        lastId = entries.maxOfOrNull { it.id } ?: 0L
        entries.also { cache = it }
    }

    /**
     * Applies the limits. [sweep] also deletes thumbnails no entry refers to (a failed delete, an
     * entry that was never written): a directory walk, so not after every recorded search.
     */
    private fun pruneNow(now: Long, sweep: Boolean) {
        // Locked: the entries and their thumbnails are unknown, so nothing is deleted.
        val result = HistoryLog.prune(loadOrNull() ?: return, now, Prefs.historyKeepDays, HistoryLog.CAP)
        if (result.removed.isNotEmpty() && publish(result.kept)) result.removed.forEach(::deleteThumbnail)
        if (!sweep) return
        val referenced = load().mapTo(HashSet()) { it.thumbnail }
        files.thumbs.listFiles()?.filter { it.name !in referenced }?.forEach { it.delete() }
    }

    /**
     * Writes [entries] to disk, then makes them the in-memory list. A failed write may have
     * replaced some segments already, so the old list is dropped too: the next use reads what is
     * on disk instead of writing back entries that are no longer there.
     */
    private fun publish(entries: List<HistoryEntry>): Boolean = write(entries).also { cache = if (it) entries else null }
    private fun write(entries: List<HistoryEntry>): Boolean = files.write(entries)

    private fun deleteThumbnail(entry: HistoryEntry) {
        if (THUMB_NAME.matches(entry.thumbnail)) File(files.thumbs, entry.thumbnail).delete()
    }
}
