package org.quesel.history

import android.graphics.Bitmap
import android.graphics.Rect
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.history.HistoryEntry
import org.quesel.core.history.HistoryLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

/**
 * The recorded searches, in app-private storage: `history.jsonl` (one JSON entry per line) and
 * `thumbs/<id>.jpg` for the optional selection thumbnails. Lives in `noBackupFilesDir`, so it is
 * never backed up or transferred, and it is not part of the settings export.
 *
 * Every file operation runs in order on one background thread. Removals rewrite the file through
 * a temporary copy that replaces it atomically, and the in-memory list changes only after the
 * file did, so a failed or interrupted write never loses or resurrects entries.
 */
object HistoryStore {
    private const val MAX_TEXT = 2000
    private const val THUMB_SIDE = 320
    private const val THUMB_QUALITY = 70

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "quesel-history").apply { isDaemon = true } }
    /** Oldest first. Loaded on first use; touched only on [io]. */
    private var cache: List<HistoryEntry>? = null
    private var lastId = 0L

    private fun dir() = File(App.instance.noBackupFilesDir, "history")
    private fun file() = File(dir(), "history.jsonl")
    private fun thumbs() = File(dir(), "thumbs")

    /**
     * Records one search from an overlay whose screenshot shows [source] (empty when unknown),
     * unless history is off, the app is excluded from the triggers, or exclusions are in use and
     * the app is unknown. [frame] and [rect] are used only when thumbnails are on; the crop is
     * taken now (the overlay may recycle the frame), everything else happens in the background.
     */
    fun record(source: String, kind: String, provider: String, text: String, url: String = "", from: String = "",
               to: String = "", frame: Bitmap? = null, rect: Rect? = null) {
        if (!Prefs.historyOn) return
        val excluded = Prefs.excludedApps
        if (source in excluded || (source.isEmpty() && excluded.isNotEmpty())) return
        val crop = if (Prefs.historyThumbs) frame?.let { thumbnail(it, rect) } else null
        io.execute {
            val entries = load()
            val now = System.currentTimeMillis()
            val id = maxOf(now, lastId + 1).also { lastId = it }
            val name = crop?.let { b ->
                runCatching {
                    val out = ByteArrayOutputStream()
                    b.compress(Bitmap.CompressFormat.JPEG, THUMB_QUALITY, out)
                    thumbs().mkdirs(); File(thumbs(), "$id.jpg").writeBytes(out.toByteArray()); "$id.jpg"
                }.getOrNull().also { b.recycle() }
            }.orEmpty()
            val entry = HistoryEntry(id, now, kind, provider, text.take(MAX_TEXT), source, url, from, to, name)
            if (runCatching { dir().mkdirs(); file().appendText(HistoryLog.encode(entry) + "\n") }.isSuccess) cache = entries + entry
            pruneNow(now)
        }
    }

    /** Newest first, delivered on the UI thread. */
    fun entries(done: (List<HistoryEntry>) -> Unit) = io.execute { val e = load().asReversed(); App.ui { done(e) } }

    fun count(done: (Int) -> Unit) = io.execute { val n = load().size; App.ui { done(n) } }

    /** Removes one entry; [done] gets false when the file could not be rewritten (nothing changed). */
    fun delete(id: Long, done: (Boolean) -> Unit = {}) = io.execute {
        val entries = load()
        val gone = entries.filter { it.id == id }
        val ok = gone.isEmpty() || publish(entries - gone.toSet())
        if (ok) gone.forEach(::deleteThumbnail)
        App.ui { done(ok) }
    }

    /** Deletes every entry and thumbnail; [done] gets false when the history file survived. */
    fun clear(done: (Boolean) -> Unit = {}) = io.execute {
        val ok = (!file().exists() || file().delete() || write(emptyList()))
        if (ok) cache = emptyList()
        val thumbsGone = thumbs().listFiles()?.all { it.delete() } ?: true
        // Recent results kept in memory are part of what the user asked to forget.
        org.quesel.net.Net.clearCache(); org.quesel.ml.LocalMt.clearCache(); org.quesel.ml.LangId.clearCache()
        App.ui { done(ok && thumbsGone) }
    }

    /** Applies the age and entry limits now (also done after every recorded entry). */
    fun prune() = io.execute { pruneNow(System.currentTimeMillis()) }

    /** Drops the parsed entries; the next use reads them from disk again (called when History closes). */
    fun release() = io.execute { cache = null }

    /** The JPEG for [entry], if thumbnails were on when it was recorded and the file still exists. */
    fun thumbnailFile(entry: HistoryEntry): File? =
        entry.thumbnail.takeIf { it.isNotEmpty() }?.let { File(thumbs(), it).takeIf(File::isFile) }

    private fun load(): List<HistoryEntry> = cache ?: run {
        val entries = ArrayList<HistoryEntry>()
        runCatching { file().forEachLine { line -> if (line.isNotBlank()) HistoryLog.decode(line)?.let { entries += it } } }
        entries.sortWith(compareBy({ it.time }, { it.id }))
        lastId = entries.maxOfOrNull { it.id } ?: 0L
        entries.also { cache = it }
    }

    private fun pruneNow(now: Long) {
        val entries = load()
        val result = HistoryLog.prune(entries, now, Prefs.historyKeepDays, HistoryLog.CAP)
        if (result.removed.isNotEmpty() && publish(result.kept)) result.removed.forEach(::deleteThumbnail)
        // Thumbnails whose deletion failed earlier, or whose entry never got written.
        val referenced = load().mapTo(HashSet()) { it.thumbnail }
        thumbs().listFiles()?.filter { it.name !in referenced }?.forEach { it.delete() }
    }

    /** Writes [entries] to disk, then makes them the in-memory list. */
    private fun publish(entries: List<HistoryEntry>): Boolean = write(entries).also { if (it) cache = entries }

    private fun write(entries: List<HistoryEntry>): Boolean = runCatching {
        dir().mkdirs()
        val tmp = File(dir(), "history.jsonl.tmp")
        tmp.writeText(entries.joinToString("") { HistoryLog.encode(it) + "\n" })
        check(tmp.renameTo(file()))
    }.isSuccess

    private fun deleteThumbnail(entry: HistoryEntry) {
        if (entry.thumbnail.isNotEmpty()) File(thumbs(), entry.thumbnail).delete()
    }

    /** A software copy of [rect] of [frame], longest side at most [THUMB_SIDE] px. */
    private fun thumbnail(frame: Bitmap, rect: Rect?): Bitmap? = runCatching {
        if (frame.isRecycled) return@runCatching null
        val r = Rect(rect ?: Rect(0, 0, frame.width, frame.height))
        if (!r.intersect(0, 0, frame.width, frame.height)) return@runCatching null
        val scale = minOf(1f, THUMB_SIDE / maxOf(r.width(), r.height()).toFloat())
        val m = android.graphics.Matrix().apply { setScale(scale, scale) }
        // From a hardware frame this is a hardware bitmap: copy it to one the encoder can read.
        val cut = Bitmap.createBitmap(frame, r.left, r.top, r.width(), r.height(), m, true)
        if (cut.config == Bitmap.Config.HARDWARE) cut.copy(Bitmap.Config.ARGB_8888, false).also { cut.recycle() } else cut
    }.getOrNull()
}
