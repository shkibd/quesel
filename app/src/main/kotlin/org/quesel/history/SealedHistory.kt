package org.quesel.history

import org.quesel.core.history.HistoryEntry
import org.quesel.core.history.HistoryLog
import org.quesel.core.history.HistorySeal
import java.io.File
import java.io.IOException

/**
 * The history files, encrypted at rest ([HistorySeal] under [HistoryKey]): `history.jsonl` holds
 * one sealed entry per line, `thumbs/<id>.jpg` one sealed JPEG each. Plain files from before
 * encryption are read once and rewritten sealed. Nothing is written in plain: while the key is
 * unavailable (the device is locked) writes fail and [read] answers null, so the caller keeps
 * its state and tries again later. Called only from [HistoryStore]'s queue, except [readThumb].
 */
internal class SealedHistory(private val dir: File) {
    private val file = File(dir, "history.jsonl")
    val thumbs = File(dir, "thumbs")

    /** The entries, oldest first unsorted as stored; null while the key cannot be used. */
    fun read(): List<HistoryEntry>? {
        val seal = seal(create = false)
        val lines = try { if (file.exists()) file.readLines() else emptyList() } catch (_: IOException) {
            emptyList() // unreadable file: an empty history, the next write replaces it
        }
        val plain = lines.any { it.isNotBlank() && !HistorySeal.isSealedLine(it) }
        if (seal == null && lines.any(HistorySeal::isSealedLine)) return null
        // A line that does not open or parse (cut off by a crash, changed on disk) is skipped.
        val entries = lines.mapNotNull { line ->
            if (HistorySeal.isSealedLine(line)) seal?.openLine(line)?.let(HistoryLog::decode)
            else if (line.isNotBlank()) HistoryLog.decode(line) else null
        }
        if (plain) migrate(entries)
        // The migration may have just made the key, so it is asked for again.
        (seal ?: seal(create = false))?.let(::sealThumbs)
        return entries
    }

    /** Appends one entry; false when it could not be sealed or written (nothing changed). */
    fun append(entry: HistoryEntry): Boolean {
        val seal = seal(create = true) ?: return false
        return try { dir.mkdirs(); file.appendText(seal.sealLine(HistoryLog.encode(entry)) + "\n"); true } catch (_: IOException) { false }
    }

    /** Replaces the file with [entries] through a temporary copy; false leaves it as it was. */
    fun write(entries: List<HistoryEntry>): Boolean {
        val seal = seal(create = true) ?: return false
        return try {
            dir.mkdirs()
            val tmp = File(dir, "history.jsonl.tmp")
            tmp.writeText(entries.joinToString("") { seal.sealLine(HistoryLog.encode(it)) + "\n" })
            tmp.renameTo(file).also { if (!it) tmp.delete() }
        } catch (_: IOException) { false }
    }

    fun writeThumb(name: String, jpeg: ByteArray): Boolean {
        val seal = seal(create = true) ?: return false
        return try { thumbs.mkdirs(); File(thumbs, name).writeBytes(seal.sealFile(name, jpeg)); true } catch (_: IOException) { false }
    }

    /**
     * The JPEG bytes of thumbnail [name], or null (missing, locked, changed on disk). The one
     * method called from outside the queue (the list's decoder): it only reads, and leaves a
     * lost key to the queue's next [read].
     */
    fun readThumb(name: String): ByteArray? {
        val bytes = try { File(thumbs, name).takeIf(File::isFile)?.readBytes() } catch (_: IOException) { null } ?: return null
        if (!HistorySeal.isSealedFile(bytes)) return bytes // from before encryption, sealed at the next read
        return (HistoryKey.get(create = false) as? HistoryKey.State.Ready)?.seal?.openFile(name, bytes)
    }

    /** Deletes the history and its key: copies of it left on the flash cannot be opened either. */
    fun wipe(): Boolean {
        val gone = !file.exists() || file.delete()
        thumbs.listFiles()?.forEach { it.delete() }
        HistoryKey.destroy()
        return gone
    }

    /** Seals plain entries from before encryption; a failure leaves them for the next read. */
    private fun migrate(entries: List<HistoryEntry>) { write(entries) }

    /**
     * Seals plain thumbnails from before encryption, through a temporary file so a crash cannot
     * leave half of one. Only each file's first bytes are read to tell, so this is cheap when
     * everything is sealed already; a failure leaves the file plain for the next read.
     */
    private fun sealThumbs(seal: HistorySeal) = thumbs.listFiles()?.forEach { f ->
        try {
            val head = ByteArray(HistorySeal.FILE_MAGIC.size)
            val n = f.inputStream().use { it.read(head) }
            if (n == head.size && HistorySeal.isSealedFile(head)) return@forEach
            val tmp = File(thumbs, f.name + ".tmp")
            tmp.writeBytes(seal.sealFile(f.name, f.readBytes()))
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (_: IOException) { /* stays plain until the next read retries it */ }
    }

    private fun seal(create: Boolean): HistorySeal? = when (val s = HistoryKey.get(create)) {
        is HistoryKey.State.Ready -> s.seal
        HistoryKey.State.Unavailable -> null
        // The Keystore lost the key (reset, restored phone): the sealed history can never be read.
        HistoryKey.State.Lost -> {
            file.delete(); thumbs.listFiles()?.forEach { it.delete() }; HistoryKey.destroy()
            (HistoryKey.get(create) as? HistoryKey.State.Ready)?.seal
        }
    }
}
