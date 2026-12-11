package org.quesel.history

import org.quesel.core.history.HistoryEntry
import org.quesel.core.history.HistoryLog
import org.quesel.core.history.HistorySeal
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * The history files, encrypted at rest ([HistorySeal] under [HistoryKey]): `history.jsonl` holds
 * one sealed entry per line, `thumbs/<id>.jpg` one sealed JPEG each. Plain files from before
 * encryption are rewritten sealed on the first read that can do so. Nothing is written in plain:
 * while the key is unavailable (the device is locked) writes fail and [read] answers null, so the
 * caller keeps its state and tries again later. Called only from [HistoryStore]'s queue, except
 * [readThumb].
 */
internal class SealedHistory(private val dir: File) {
    private val file = File(dir, "history.jsonl")
    val thumbs = File(dir, "thumbs")
    /** Present once no plain thumbnail from before encryption is left; new ones are always sealed. */
    private val thumbsSealed = File(dir, "thumbs.sealed")

    /**
     * The entries, unsorted as stored; null while the key cannot be used, while plain entries
     * from before encryption cannot be sealed yet (they are not handed out to be cached in plain),
     * and when the file exists but could not be read.
     */
    fun read(): List<HistoryEntry>? {
        // A read error must not look like an empty history: a later rewrite from that empty list
        // (prune, delete) would replace the real file. Null keeps the caller's state, as when locked.
        var lines = try { if (file.exists()) file.readLines() else emptyList() } catch (_: IOException) { return null }
        // Plain lines need no key: the key is asked for only when something sealed is stored.
        var seal: HistorySeal? = null
        if (lines.any(HistorySeal::isSealedLine)) when (val s = HistoryKey.get(create = false)) {
            is HistoryKey.State.Ready -> seal = s.seal
            HistoryKey.State.Unavailable -> return null
            HistoryKey.State.Lost -> { dropSealed(); lines = lines.filterNot(HistorySeal::isSealedLine) }
        }
        // A line that does not open or parse (cut off by a crash, changed on disk) is skipped.
        val entries = lines.mapNotNull { line ->
            if (HistorySeal.isSealedLine(line)) seal?.openLine(line)?.let(HistoryLog::decode)
            else if (line.isNotBlank()) HistoryLog.decode(line) else null
        }
        if (lines.any { it.isNotBlank() && !HistorySeal.isSealedLine(it) } && !write(entries)) return null
        // A plain-only history, or the migration that just made the key: sealed thumbnails need it.
        // Once every thumbnail was sealed, the marker saves opening each of them on every cold read.
        if (!thumbsSealed.exists()) (seal ?: (HistoryKey.get(create = false) as? HistoryKey.State.Ready)?.seal)?.let(::sealThumbs)
        return entries
    }

    /** Appends one entry; false when it could not be sealed or written (nothing changed). */
    fun append(entry: HistoryEntry): Boolean {
        val seal = seal() ?: return false
        return try {
            dir.mkdirs()
            // A line cut off by a crash would swallow this one: start a new line after it.
            val lead = if (endsMidLine()) "\n" else ""
            file.appendText(lead + seal.sealLine(HistoryLog.encode(entry)) + "\n"); true
        } catch (_: IOException) { false }
    }

    /**
     * Replaces the file with [entries] through a temporary copy; false leaves it as it was. Lines
     * of a later format (written by a newer build before a downgrade) are kept as they are.
     */
    fun write(entries: List<HistoryEntry>): Boolean {
        val seal = seal() ?: return false
        return try {
            dir.mkdirs()
            val foreign = if (file.exists()) file.readLines().filter(HistorySeal::isForeignLine) else emptyList()
            val tmp = File(dir, "history.jsonl.tmp")
            tmp.writeText(foreign.joinToString("") { it + "\n" } + entries.joinToString("") { seal.sealLine(HistoryLog.encode(it)) + "\n" })
            tmp.renameTo(file).also { if (!it) tmp.delete() }
        } catch (_: IOException) { false }
    }

    /** Through a temporary file, so a crash cannot leave half a picture under the entry's name. */
    fun writeThumb(name: String, jpeg: ByteArray): Boolean {
        val seal = seal() ?: return false
        val tmp = File(thumbs, "$name.tmp")
        return try {
            thumbs.mkdirs(); tmp.writeBytes(seal.sealFile(name, jpeg))
            tmp.renameTo(File(thumbs, name)).also { if (!it) tmp.delete() }
        } catch (_: IOException) { tmp.delete(); false }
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

    /**
     * Deletes the history and its key, the key first: once it is gone, copies of the history left
     * on the flash cannot be opened even if deleting the files fails. True when all of it is gone.
     */
    fun wipe(): Boolean {
        val keyGone = HistoryKey.destroy()
        val fileGone = !file.exists() || file.delete()
        val thumbsGone = thumbs.listFiles()?.map { it.delete() }?.all { it } ?: true
        return keyGone && fileGone && thumbsGone
    }

    /**
     * The key is gone for good: the sealed lines and thumbnails can never be opened, so they are
     * deleted with the key. Plain lines from before encryption are kept for the next read to seal.
     */
    private fun dropSealed() {
        HistoryKey.destroy()
        // A failed rewrite keeps the file: the plain lines stay readable, a new key skips the
        // sealed ones, and the next rewrite of the file (migration, delete, prune) leaves them out.
        val tmp = File(dir, "history.jsonl.tmp")
        try {
            if (file.exists()) {
                tmp.writeText(file.readLines().filter { it.isNotBlank() && !HistorySeal.isSealedLine(it) }.joinToString("") { it + "\n" })
                if (!tmp.renameTo(file)) tmp.delete()
            }
        } catch (_: IOException) {
            tmp.delete()
        }
        // A thumbnail that cannot even be read is of no use either.
        thumbs.listFiles()?.forEach { f -> if (try { isSealedThumb(f) } catch (_: IOException) { true }) f.delete() }
    }

    /**
     * Seals plain thumbnails from before encryption, through a temporary file so a crash cannot
     * leave half of one. Only each file's first bytes are read to tell, so this is cheap when
     * everything is sealed already; a failure leaves the file plain for the next read.
     */
    private fun sealThumbs(seal: HistorySeal) {
        var allSealed = true
        thumbs.listFiles()?.forEach { f ->
            try {
                if (isSealedThumb(f)) return@forEach
                val tmp = File(thumbs, f.name + ".tmp")
                tmp.writeBytes(seal.sealFile(f.name, f.readBytes()))
                if (!tmp.renameTo(f)) { tmp.delete(); allSealed = false }
            } catch (_: IOException) { allSealed = false /* stays plain until the next read retries it */ }
        }
        if (allSealed) try { dir.mkdirs(); thumbsSealed.createNewFile() } catch (_: IOException) { /* scanned again next time */ }
    }

    private fun isSealedThumb(f: File): Boolean {
        val head = ByteArray(HistorySeal.FILE_MAGIC_SIZE)
        val n = f.inputStream().use { it.read(head) }
        return n == head.size && HistorySeal.isSealedFile(head)
    }

    private fun endsMidLine(): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        return RandomAccessFile(file, "r").use { it.seek(it.length() - 1); it.read() != '\n'.code }
    }

    /** The key for a write, made when there is none yet. */
    private fun seal(): HistorySeal? = when (val s = HistoryKey.get(create = true)) {
        is HistoryKey.State.Ready -> s.seal
        HistoryKey.State.Unavailable -> null
        // The Keystore lost the key (reset, restored phone): what it sealed is gone, a new key starts.
        HistoryKey.State.Lost -> { dropSealed(); (HistoryKey.get(create = true) as? HistoryKey.State.Ready)?.seal }
    }
}
