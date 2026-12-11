package org.quesel.history

import android.graphics.Bitmap
import android.graphics.Rect
import org.quesel.App
import org.quesel.Prefs
import org.quesel.SerialQueue
import org.quesel.core.history.HistoryEntry
import org.quesel.core.history.HistoryKind
import org.quesel.core.history.HistoryLog
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Recorded searches in app-private storage, encrypted at rest ([SealedHistory]), never backed up
 * and not part of the settings export. Every history operation and file write goes through one
 * [SerialQueue], so append, delete and clear run one at a time in submission order; the cache
 * changes only after the file did.
 */
object HistoryStore {
    private const val MAX_TEXT = 2000
    private const val MAX_URL = 8192
    private const val THUMB_SIDE = 320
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
     * Records one search from an overlay whose screenshot shows [source] (empty when unknown).
     * The thumbnail crop is taken now (the overlay may recycle the frame), the rest is background.
     */
    fun record(source: String, kind: HistoryKind, provider: String, text: String, url: String = "", from: String = "",
               to: String = "", frame: Bitmap? = null, rect: Rect? = null) {
        if (!Prefs.historyOn) return
        val excluded = Prefs.excludedApps
        if (source in excluded || (source.isEmpty() && excluded.isNotEmpty())) return
        // The caller keeps drawing the frame, so the crop cannot wait for the background:
        // createBitmap of a region is cheap, encoding and the file write are not.
        val crop = if (Prefs.historyThumbs) frame?.let { thumbnail(it, rect) } else null
        queue.submit {
            try {
                // Locked (the key works only unlocked): nothing is encoded or saved, never in plain.
                val entries = loadOrNull() ?: return@submit
                val now = System.currentTimeMillis()
                val id = maxOf(now, lastId + 1).also { lastId = it }
                val name = crop?.let { b ->
                    // A thumbnail that cannot be encoded or sealed is lost; the entry stays.
                    val out = ByteArrayOutputStream()
                    if (b.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, out) && files.writeThumb("$id.jpg", out.toByteArray())) "$id.jpg" else null
                }.orEmpty()
                val entry = HistoryEntry(id, now, kind, provider, text.take(MAX_TEXT), source, url.take(MAX_URL), from, to, name)
                // Full volume: the entry is not saved, nor is its thumbnail kept.
                if (files.append(entry)) cache = entries + entry
                else if (name.isNotEmpty()) File(files.thumbs, name).delete()
                pruneNow(now, sweep = false)
            } finally {
                crop?.recycle()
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
    fun clear(done: (Boolean) -> Unit = {}) = queue.submit {
        // The key goes first, so a copy of the deleted files left on the flash cannot be opened.
        val wiped = files.wipe()
        // Whatever survived is read from disk again: with the key gone, sealed leftovers open nothing.
        cache = null
        // The query caches go whatever the files did. These own their state and take their own
        // locks; this queue holds none during a task.
        org.quesel.net.Net.clearCache(); org.quesel.ml.LocalMt.clearCache(); org.quesel.ml.LangId.clearCache()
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

    /** Writes [entries] to disk, then makes them the in-memory list. */
    private fun publish(entries: List<HistoryEntry>): Boolean = write(entries).also { if (it) cache = entries }
    // False on a failed write: the caller keeps the old in-memory list, so nothing is lost.
    private fun write(entries: List<HistoryEntry>): Boolean = files.write(entries)

    private fun deleteThumbnail(entry: HistoryEntry) {
        if (THUMB_NAME.matches(entry.thumbnail)) File(files.thumbs, entry.thumbnail).delete()
    }
    // Null for a recycled, already gone frame or an encode-side failure: no thumbnail, no entry loss.
    private fun thumbnail(frame: Bitmap, rect: Rect?): Bitmap? = runCatching {
        if (frame.isRecycled) return@runCatching null
        val r = Rect(rect ?: Rect(0, 0, frame.width, frame.height))
        if (!r.intersect(0, 0, frame.width, frame.height)) return@runCatching null
        val scale = minOf(1f, THUMB_SIDE / maxOf(r.width(), r.height()).toFloat())
        val m = android.graphics.Matrix().apply { setScale(scale, scale) }
        // From a hardware frame this is a hardware bitmap: copy it to one the encoder can read.
        val cut = Bitmap.createBitmap(frame, r.left, r.top, r.width(), r.height(), m, true)
        when {
            cut === frame -> cut.copy(Bitmap.Config.ARGB_8888, false)
            cut.config == Bitmap.Config.HARDWARE -> cut.copy(Bitmap.Config.ARGB_8888, false).also { cut.recycle() }
            else -> cut
        }
    }.getOrNull()
}
