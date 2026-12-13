package org.quesel.history

import org.quesel.core.history.HistoryEntry
import org.quesel.core.history.HistoryLog
import org.quesel.core.history.HistorySeal
import org.quesel.core.history.HistorySegments
import org.quesel.runSafely
import java.io.File
import java.io.IOException
import org.quesel.core.io.replaceDurably

/**
 * The history files, encrypted at rest ([HistorySeal] under [HistoryKey]): `log/<n>.jsonl`
 * segments ([HistorySegments]) hold one sealed entry per line, `thumbs/<id>.jpg` one sealed JPEG
 * each. The single `history.jsonl` of older versions, plain ones from before encryption included,
 * is moved into segments (sealed) on the first read that can do so. Nothing is written in plain:
 * while the key is unavailable (the device is locked) writes fail and [read] answers null, so the
 * caller keeps its state and tries again later. Called only from [HistoryStore]'s queue, except
 * [readThumb].
 */
internal class SealedHistory(private val dir: File) {
    private val legacy = File(dir, "history.jsonl")
    private val log = HistorySegments(File(dir, "log"))
    private val pics = SealedThumbs(dir)
    val thumbs get() = pics.dir

    /** A segment's entry ids, and its lines of a later format (kept as they are on a rewrite). */
    private class Seg(val ids: MutableList<Long>, val foreign: List<String>)
    /** Which entries each segment holds, from the last [read]; null when unknown (read again). */
    private var layout: MutableMap<Long, Seg>? = null

    /**
     * The entries, unsorted as stored; null while the key cannot be used, while plain entries
     * from before encryption cannot be sealed yet (they are not handed out to be cached in plain),
     * and when a file exists but could not be read.
     */
    fun read(): List<HistoryEntry>? = read(normalize = true)

    private fun read(normalize: Boolean): List<HistoryEntry>? {
        layout = null
        // A read error must not look like an empty history: a later rewrite from that empty list
        // (prune, delete) would replace the real files. Null keeps the caller's state, as when locked.
        var old = try { if (legacy.exists()) legacy.readLines() else emptyList() } catch (_: IOException) { return null }
        var segments = try { log.read() } catch (_: IOException) { return null }
        // Plain lines need no key: the key is asked for only when something sealed is stored.
        var seal: HistorySeal? = null
        if (old.any(HistorySeal::isSealedLine) || segments.isNotEmpty()) when (val s = HistoryKey.get(create = false)) {
            is HistoryKey.State.Ready -> seal = s.seal
            HistoryKey.State.Unavailable -> return null
            HistoryKey.State.Lost -> { dropSealed(); old = old.filterNot(HistorySeal::isSealedLine); segments = emptyList() }
        }
        // A line that does not open or parse (cut off by a crash, changed on disk) is skipped.
        fun open(line: String) = if (HistorySeal.isSealedLine(line)) seal?.openLine(line)?.let(HistoryLog::decode)
            else if (line.isNotBlank()) HistoryLog.decode(line) else null
        val byId = LinkedHashMap<Long, HistoryEntry>()
        old.forEach { line -> open(line)?.let { byId[it.id] = it } }
        val lay = sortedMapOf<Long, Seg>()
        var duplicate = false
        for (seg in segments) {
            val ids = ArrayList<Long>()
            for (line in seg.lines) if (!HistorySeal.isForeignLine(line)) open(line)?.let { e ->
                if (byId.put(e.id, e) != null) duplicate = true
                ids += e.id
            }
            lay[seg.seq] = Seg(ids, seg.lines.filter(HistorySeal::isForeignLine))
        }
        val entries = byId.values.toList()
        // The old single file, or the copies a crash during a full rewrite left: one sealed set.
        if (normalize && (legacy.exists() || duplicate)) {
            val foreign = old.filter(HistorySeal::isForeignLine) + lay.values.flatMap { it.foreign }
            if (!replaceAll(entries, foreign)) return if (old.any { it.isNotBlank() && !HistorySeal.isSealedLine(it) }) null else entries
            return read(normalize = false)
        }
        layout = lay
        // A plain-only history, or the migration that just made the key: sealed thumbnails need it.
        if (pics.needsSealing()) (seal ?: (HistoryKey.get(create = false) as? HistoryKey.State.Ready)?.seal)?.let(pics::sealAll)
        return entries
    }

    /** Every entry (and [foreign] lines) into fresh segments, then the old file goes; false on failure. */
    private fun replaceAll(entries: List<HistoryEntry>, foreign: List<String>): Boolean {
        val seal = seal() ?: return false
        return try {
            log.replaceAll(foreign + entries.map { seal.sealLine(HistoryLog.encode(it)) })
            if (legacy.exists() && !legacy.delete()) throw IOException("cannot delete the old history file")
            true
        } catch (_: IOException) { false }
    }

    /** Appends one entry; false when it could not be sealed or written (nothing changed). */
    fun append(entry: HistoryEntry): Boolean {
        val seal = seal() ?: return false
        return try {
            val seq = log.append(seal.sealLine(HistoryLog.encode(entry)))
            layout?.getOrPut(seq) { Seg(ArrayList(), emptyList()) }?.ids?.add(entry.id)
            true
        } catch (_: IOException) { layout = null; false }
    }

    /**
     * Makes the stored entries [entries], rewriting only the segments that lose an entry (pruning
     * at the cap rewrites the oldest one, ~50 lines, not the whole history); false on a failure,
     * after which the next read finds out what was written. Lines of a later format (written by a
     * newer build before a downgrade) are kept as they are.
     */
    fun write(entries: List<HistoryEntry>): Boolean {
        val seal = seal() ?: return false
        val lay = layout ?: run { read() ?: return false; layout } ?: return false
        val keep = entries.associateBy { it.id }
        return try {
            for ((seq, ids) in HistorySegments.rewrites(lay.mapValues { it.value.ids }, keep.keys)) {
                val foreign = lay[seq]?.foreign.orEmpty()
                log.replace(seq, foreign + ids.mapNotNull { id -> keep[id]?.let { seal.sealLine(HistoryLog.encode(it)) } })
                if (ids.isEmpty() && foreign.isEmpty()) lay.remove(seq) else lay[seq] = Seg(ids.toMutableList(), foreign)
            }
            val placed = lay.values.flatMapTo(HashSet()) { it.ids }
            entries.filter { it.id !in placed }.all(::append)
        } catch (_: IOException) { layout = null; false }
    }

    /** Thumbnail [name], sealed; false when it could not be (locked, disk). */
    fun writeThumb(name: String, jpeg: ByteArray): Boolean = seal()?.let { pics.write(name, jpeg, it) } ?: false

    /** See [SealedThumbs.read]: the one method called from outside the queue. */
    fun readThumb(name: String): ByteArray? = pics.read(name)

    /**
     * Deletes the history and its key, the key first: once it is gone, copies of the history left
     * on the flash cannot be opened even if deleting the files fails. True when all of it is gone.
     */
    fun wipe(): Boolean {
        val keyGone = HistoryKey.destroy()
        val fileGone = !legacy.exists() || legacy.delete()
        val logGone = log.wipe()
        val thumbsGone = pics.wipe()
        File(dir, "history.jsonl.tmp").delete() // a temporary copy left by a crash
        layout = HashMap()
        return keyGone && fileGone && logGone && thumbsGone
    }

    /**
     * The key is gone for good: the sealed lines and thumbnails can never be opened, so they are
     * deleted with the key. Plain lines from before encryption are kept for the next read to seal.
     */
    private fun dropSealed() {
        HistoryKey.destroy()
        // Segments hold only sealed lines. A failed delete leaves lines a new key skips.
        runSafely { log.wipe() }
        layout = null
        // A failed rewrite keeps the old file: the plain lines stay readable, a new key skips the
        // sealed ones, and the next rewrite of the file (migration) leaves them out.
        try {
            if (legacy.exists()) legacy.replaceDurably(legacy.readLines().filter { it.isNotBlank() && !HistorySeal.isSealedLine(it) }.joinToString("") { it + "\n" }.toByteArray())
        } catch (_: IOException) {
            // Kept as it was: see above.
        }
        pics.dropSealed()
    }

    /** The key for a write, made when there is none yet. */
    private fun seal(): HistorySeal? = when (val s = HistoryKey.get(create = true)) {
        is HistoryKey.State.Ready -> s.seal
        HistoryKey.State.Unavailable -> null
        // The Keystore lost the key (reset, restored phone): what it sealed is gone, a new key starts.
        HistoryKey.State.Lost -> { dropSealed(); (HistoryKey.get(create = true) as? HistoryKey.State.Ready)?.seal }
    }
}
